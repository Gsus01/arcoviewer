package com.arcoviewer.app.drive

import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.pdf.PdfAnnotationBackend
import com.arcoviewer.app.storage.ArcoStrokeStore
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

sealed interface SyncItemResult {
    data object SyncedPdf : SyncItemResult
    data object ConflictMergedPdf : SyncItemResult
    data object SyncedReadOnlyBackup : SyncItemResult
    data object Skipped : SyncItemResult
    data class Failed(val message: String, val isTransientNetwork: Boolean, val isAuthError: Boolean = false) : SyncItemResult
}

/**
 * Synchronizes local annotations back to Google Drive across Android and Desktop:
 * - Editable PDFs: conflict-checks remote md5, preserves other musicians' annotations, embeds
 *   standard PDF /Ink annotations with /AP appearance streams, and uploads via Drive PATCH.
 * - Read-only PDFs: backs up & restores the user's private portable v2 bundle in Drive appDataFolder.
 */
class DriveSyncEngine(
    filesDir: File,
    cacheRootDir: File,
    private val dao: DriveDao,
    private val strokeStore: ArcoStrokeStore,
    private val pdfExporter: PdfAnnotationBackend,
    private val api: DriveApiClient = DriveApiClient(),
) {
    private val cacheDir = File(filesDir, "drive_cache").apply { mkdirs() }
    private val tempDir = File(cacheRootDir, "drive_sync_tmp").apply { mkdirs() }

    private fun localCacheFile(fileId: String): File = File(cacheDir, "$fileId.pdf")

    suspend fun syncItem(accessToken: String, fileId: String): SyncItemResult {
        val lock = fileMutexes.computeIfAbsent(fileId) { Mutex() }
        return lock.withLock {
            syncItemLocked(accessToken, fileId)
        }
    }

    private suspend fun syncItemLocked(accessToken: String, fileId: String): SyncItemResult {
        val item = dao.getItem(fileId) ?: return SyncItemResult.Skipped
        val documentId = "drive_$fileId"
        val startVersion = currentEditVersion(fileId)

        return try {
            val remoteMeta = api.getFileMetadata(accessToken, fileId)
            if (remoteMeta.canEdit) {
                syncEditablePdf(accessToken, fileId, documentId, item.localMd5, remoteMeta, startVersion)
            } else {
                syncReadOnlyBackup(accessToken, fileId, documentId, startVersion)
            }
        } catch (err: DriveApiException) {
            ArcoLog.e("ArcoSync", "Drive API sync error for $fileId (HTTP ${err.httpCode}): ${err.message}", err)
            val isAuth = err.httpCode == 401
            dao.markPendingSync(fileId, pending = true, error = err.message)
            SyncItemResult.Failed(
                message = err.message,
                isTransientNetwork = err.httpCode >= 500 || err.httpCode == 429,
                isAuthError = isAuth,
            )
        } catch (err: IOException) {
            ArcoLog.w("ArcoSync", "Transient network error syncing $fileId: ${err.message}")
            dao.markPendingSync(fileId, pending = true, error = "Sin conexión")
            SyncItemResult.Failed(
                message = "Sin conexión · se subirá automáticamente al reconectar",
                isTransientNetwork = true,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            ArcoLog.e("ArcoSync", "Unexpected sync error for $fileId", err)
            val msg = err.message ?: "Error al sincronizar con Google Drive"
            dao.markPendingSync(fileId, pending = true, error = msg)
            SyncItemResult.Failed(message = msg, isTransientNetwork = false)
        }
    }

    private suspend fun syncEditablePdf(
        accessToken: String,
        fileId: String,
        documentId: String,
        localMd5: String?,
        remoteMeta: DriveFileDto,
        startVersion: Long,
    ): SyncItemResult {
        val basePdf = localCacheFile(fileId)
        val hasRemoteChange = !remoteMeta.md5Checksum.isNullOrBlank() && remoteMeta.md5Checksum != localMd5

        if (!basePdf.exists() || basePdf.length() == 0L || hasRemoteChange) {
            val remoteTmp = File(tempDir, "${fileId}_remote.pdf")
            try {
                api.downloadFile(accessToken, fileId, remoteTmp)
                pdfExporter.stripArcoViewerAnnotations(remoteTmp, basePdf)
            } finally {
                if (remoteTmp.exists()) remoteTmp.delete()
            }
        }

        val strokesByPage = strokeStore.loadAllPages(documentId)
        val symbolsByPage = strokeStore.loadAllPageSymbols(documentId)
        val uploadTmp = File(tempDir, "${fileId}_upload.pdf")
        try {
            pdfExporter.exportWithStrokes(
                basePdf = basePdf,
                destPdf = uploadTmp,
                strokesByPage = strokesByPage,
                symbolsByPage = symbolsByPage,
            )
            val updated = api.uploadPdfContent(accessToken, fileId, uploadTmp)
            // Also mirror portable v2 bundle to appDataFolder so Android & Desktop stay in sync
            // on editable Drive PDFs without stripping another device's live strokes.
            runCatching {
                val bundle = strokeStore.exportDocumentBundle(documentId)
                val fileName = appDataFileName(fileId)
                val existingId = api.findAppDataFileId(accessToken, fileName)
                api.uploadAppDataBytes(accessToken, fileName, existingId, bundle)
            }.onFailure { err ->
                ArcoLog.w("ArcoSync", "Non-fatal: failed mirroring editable bundle to appDataFolder for $fileId: ${err.message}")
            }
            val editedMidFlight = currentEditVersion(fileId) != startVersion
            dao.updateAfterUpload(
                fileId = fileId,
                md5Checksum = updated.md5Checksum,
                headRevisionId = updated.headRevisionId,
                modifiedTime = updated.modifiedTime,
                sizeBytes = updated.sizeBytes,
                syncedAtMs = System.currentTimeMillis(),
                hasPendingSync = editedMidFlight,
            )
            ArcoLog.d(
                "ArcoSync",
                "Uploaded PDF $fileId (${strokesByPage.values.sumOf { it.size }} strokes, conflictMerged=$hasRemoteChange, editedMidFlight=$editedMidFlight)",
            )
            return if (hasRemoteChange) SyncItemResult.ConflictMergedPdf else SyncItemResult.SyncedPdf
        } finally {
            if (uploadTmp.exists()) uploadTmp.delete()
        }
    }

    private suspend fun syncReadOnlyBackup(
        accessToken: String,
        fileId: String,
        documentId: String,
        startVersion: Long,
    ): SyncItemResult {
        val fileName = appDataFileName(fileId)
        val bundle = strokeStore.exportDocumentBundle(documentId)
        val existingId = api.findAppDataFileId(accessToken, fileName)
        api.uploadAppDataBytes(accessToken, fileName, existingId, bundle)

        val editedMidFlight = currentEditVersion(fileId) != startVersion
        dao.markPendingSync(fileId, pending = editedMidFlight, error = null)
        ArcoLog.d("ArcoSync", "Backed up read-only annotations for $fileId (${bundle.size} bytes, editedMidFlight=$editedMidFlight)")
        return SyncItemResult.SyncedReadOnlyBackup
    }

    /**
     * Restores the user's portable v2 annotation bundle from Drive `appDataFolder` when this device
     * has no local strokes yet (used for both read-only backups and cross-device editable PDF sync).
     * Strips `arcoviewer_*` annotations from the cached base PDF after import so strokes are never double-rendered.
     */
    suspend fun restoreAnnotationBackupIfNeeded(accessToken: String, fileId: String): Boolean {
        val lock = fileMutexes.computeIfAbsent(fileId) { Mutex() }
        return lock.withLock {
            val documentId = "drive_$fileId"
            if (strokeStore.hasAnyLocalStrokes(documentId)) return@withLock false
            try {
                val appDataId = api.findAppDataFileId(accessToken, appDataFileName(fileId)) ?: return@withLock false
                val bytes = api.downloadAppDataBytes(accessToken, appDataId)
                val imported = strokeStore.importDocumentBundle(documentId, bytes)
                if (imported) {
                    val basePdf = localCacheFile(fileId)
                    if (basePdf.exists() && basePdf.length() > 0L) {
                        pdfExporter.stripArcoViewerAnnotations(basePdf, basePdf)
                    }
                }
                imported
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                ArcoLog.w("ArcoSync", "Could not restore annotation backup for $fileId: ${err.message}")
                false
            }
        }
    }

    suspend fun restoreReadOnlyBackupIfNeeded(accessToken: String, fileId: String): Boolean =
        restoreAnnotationBackupIfNeeded(accessToken, fileId)

    companion object {
        private val fileMutexes = ConcurrentHashMap<String, Mutex>()
        private val editVersions = ConcurrentHashMap<String, AtomicLong>()

        fun notifyLocalEdit(fileId: String) {
            editVersions.computeIfAbsent(fileId) { AtomicLong(0L) }.incrementAndGet()
        }

        fun currentEditVersion(fileId: String): Long =
            editVersions[fileId]?.get() ?: 0L

        private fun appDataFileName(fileId: String): String = "arcoviewer_strokes_${fileId}.arcb"
    }
}
