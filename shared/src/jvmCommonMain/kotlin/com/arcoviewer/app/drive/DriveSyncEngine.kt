package com.arcoviewer.app.drive

import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.pdf.EmbeddedAnnotations
import com.arcoviewer.app.pdf.PdfAnnotationBackend
import com.arcoviewer.app.pdf.ProtectedPdfException
import com.arcoviewer.app.storage.AnnotationWriter
import com.arcoviewer.app.storage.ArcoStrokeStore
import com.arcoviewer.app.storage.AtomicFileIO
import com.arcoviewer.app.storage.DocumentAnnotations
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

sealed interface SyncItemResult {
    data class Synced(
        /** Something this device had was sent to Drive. */
        val uploaded: Boolean = false,
        /** Strokes or symbols arrived from Drive; a viewer showing this score must reload them. */
        val annotationsChanged: Boolean = false,
        /** The cached PDF was replaced; a viewer showing this score must reopen it. */
        val baseChanged: Boolean = false,
        /** The PDF itself cannot be changed, so the annotations went to the user's private backup. */
        val isPrivateBackup: Boolean = false,
    ) : SyncItemResult {
        val message: String
            get() = when {
                isPrivateBackup -> "Copia privada guardada en Drive (este PDF no se puede modificar)"
                annotationsChanged -> "Fusionado con cambios recientes"
                else -> "Sincronizado en Google Drive"
            }
    }

    data object Skipped : SyncItemResult

    data class Failed(
        val message: String,
        val isTransientNetwork: Boolean,
        val isAuthError: Boolean = false,
    ) : SyncItemResult
}

/**
 * Keeps the annotations of a score equal on this device and in Google Drive, on Android and Desktop.
 *
 * It never picks a winner between two copies: whatever Drive has is merged into the local annotations
 * ([DocumentAnnotations]) before anything is uploaded.
 * - Editable PDFs carry the annotations drawn on their pages, plus the exact state for merging.
 * - PDFs that cannot be changed are backed up to the user's private Drive appDataFolder.
 *
 * Create only one per app: it is what keeps two syncs of the same score from running at once.
 */
class DriveSyncEngine(
    filesDir: File,
    cacheRootDir: File,
    private val dao: DriveDao,
    private val strokeStore: ArcoStrokeStore,
    private val pdfBackend: PdfAnnotationBackend,
    private val api: DriveApiClient = DriveApiClient(),
) {
    private val cacheDir = File(filesDir, "drive_cache").apply { mkdirs() }
    private val tempDir = File(cacheRootDir, "drive_sync_tmp").apply { mkdirs() }

    private val fileMutexes = ConcurrentHashMap<String, Mutex>()
    private val _results = MutableSharedFlow<Pair<String, SyncItemResult>>(extraBufferCapacity = 64)

    /** Outcome of every [syncItem], whoever asked for it, so that an open viewer can follow background uploads. */
    val results: SharedFlow<Pair<String, SyncItemResult>> get() = _results

    fun localCacheFile(fileId: String): File = File(cacheDir, "$fileId.pdf")

    private suspend fun <T> locked(fileId: String, block: suspend () -> T): T =
        fileMutexes.computeIfAbsent(fileId) { Mutex() }.withLock { block() }

    /** Brings what Drive has and then sends what this device has. The score must already have a row in [dao]. */
    suspend fun syncItem(accessToken: String, fileId: String): SyncItemResult {
        var pulled: SyncItemResult.Synced? = null
        val result = locked(fileId) { trySync(accessToken, fileId, onPulled = { pulled = it }) }
        // What came down stays here even if the upload failed afterwards, so the viewer has to show it.
        if (result is SyncItemResult.Failed) pulled?.let { _results.emit(fileId to it) }
        _results.emit(fileId to result)
        return result
    }

    private suspend fun trySync(
        accessToken: String,
        fileId: String,
        onPulled: (SyncItemResult.Synced) -> Unit,
    ): SyncItemResult =
        try {
            syncItemLocked(accessToken, fileId, onPulled)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: DriveApiException) {
            ArcoLog.e("ArcoSync", "Drive API sync error for $fileId (HTTP ${err.httpCode}): ${err.message}", err)
            fail(fileId, err.message, transient = err.httpCode >= 500 || err.httpCode in TRANSIENT_HTTP_CODES, auth = err.httpCode == 401)
        } catch (err: UnusablePdfException) {
            ArcoLog.e("ArcoSync", "Cannot process the PDF of $fileId", err.cause)
            fail(fileId, err.message.orEmpty())
        } catch (err: IOException) {
            ArcoLog.w("ArcoSync", "Transient error syncing $fileId: ${err.message}")
            fail(fileId, "Sin conexión · se subirá automáticamente al reconectar", transient = true)
        } catch (err: Exception) {
            ArcoLog.e("ArcoSync", "Unexpected sync error for $fileId", err)
            fail(fileId, err.message ?: "Error al sincronizar con Google Drive")
        }

    private suspend fun fail(fileId: String, message: String, transient: Boolean = false, auth: Boolean = false): SyncItemResult {
        dao.setSyncError(fileId, message)
        return SyncItemResult.Failed(message, isTransientNetwork = transient, isAuthError = auth)
    }

    /** Downloads a score for viewing, merging the annotations it carries into the local ones. */
    suspend fun download(accessToken: String, fileId: String, resourceKey: String? = null): File = locked(fileId) {
        val meta = api.getFileMetadata(accessToken, fileId, resourceKey)
        pull(accessToken, fileId, meta.canEdit, resourceKey)
        localCacheFile(fileId)
    }

    private suspend fun syncItemLocked(
        accessToken: String,
        fileId: String,
        onPulled: (SyncItemResult.Synced) -> Unit,
    ): SyncItemResult {
        var result = SyncItemResult.Synced()
        repeat(MAX_ATTEMPTS) {
            val item = dao.getItem(fileId) ?: return SyncItemResult.Skipped
            val meta = api.getFileMetadata(accessToken, fileId)
            val base = localCacheFile(fileId)

            if (base.length() == 0L || (meta.md5Checksum != null && meta.md5Checksum != item.localMd5)) {
                val pulled = pull(accessToken, fileId, meta.canEdit)
                result = result.copy(
                    annotationsChanged = result.annotationsChanged || pulled.annotationsChanged,
                    baseChanged = true,
                )
                onPulled(result)
                if (pulled.unreadable != null) {
                    if (item.hasPendingSync) throw pulled.unreadable
                    return result
                }
                if (pulled.isProtected) return syncPrivateBackup(accessToken, fileId, result)
            }
            if (!meta.canEdit) return syncPrivateBackup(accessToken, fileId, result)

            // The sequence number is read before the pages: anything drawn later leaves the score pending.
            val current = dao.getItem(fileId) ?: return SyncItemResult.Skipped
            if (!current.hasPendingSync) return result
            val document = strokeStore.loadDocument(AnnotationWriter.DRIVE_PREFIX + fileId)

            val upload = File(tempDir, "${fileId}_upload.pdf")
            try {
                try {
                    usingPdf {
                        pdfBackend.exportWithStrokes(
                            basePdf = base,
                            destPdf = upload,
                            strokesByPage = document.strokes,
                            symbolsByPage = document.symbols,
                            state = strokeStore.encodeBundle(document),
                        )
                    }
                } catch (_: ProtectedPdfException) {
                    return syncPrivateBackup(accessToken, fileId, result)
                }
                // Drive has no conditional upload, so check again right before replacing the file. If somebody
                // still slips in between, their device finds its strokes missing on its next sync and resends them.
                val latestMd5 = api.getFileMetadata(accessToken, fileId).md5Checksum
                if (latestMd5 != null && latestMd5 != current.localMd5) return@repeat

                val uploadedMd5 = md5Of(upload)
                val updated = api.uploadPdfContent(accessToken, fileId, upload)
                if (updated.md5Checksum != null && updated.md5Checksum != uploadedMd5) {
                    throw IOException("Drive stored something different from what was sent")
                }
                val now = System.currentTimeMillis()
                dao.updateLocalCache(fileId, base.absolutePath, uploadedMd5, now)
                dao.markUploaded(fileId, current.localEditSeq, now)
                ArcoLog.d("ArcoSync", "Uploaded $fileId (${document.strokes.values.sumOf { it.size }} strokes)")
                return result.copy(uploaded = true)
            } finally {
                upload.delete()
            }
        }
        return fail(fileId, "La partitura está cambiando en Drive · se reintentará", transient = true)
    }

    private class PullOutcome(
        val annotationsChanged: Boolean = false,
        val isProtected: Boolean = false,
        val unreadable: UnusablePdfException? = null,
    )

    private suspend fun pull(
        accessToken: String,
        fileId: String,
        canEdit: Boolean,
        resourceKey: String? = null,
    ): PullOutcome {
        val base = localCacheFile(fileId)
        val downloaded = File(tempDir, "${fileId}_remote.pdf")
        try {
            api.downloadFile(accessToken, fileId, downloaded, resourceKey)
            val now = System.currentTimeMillis()

            val embedded: EmbeddedAnnotations
            val state: DocumentAnnotations?
            try {
                embedded = usingPdf { pdfBackend.readArcoAnnotations(downloaded) }
                state = usingPdf { embedded.state?.let(strokeStore::decodeBundle) }
            } catch (err: UnusablePdfException) {
                // Still good for playing. The unknown md5 forces a new merge before anything is uploaded.
                AtomicFileIO.replaceTarget(downloaded, base)
                dao.updateLocalCache(fileId, base.absolutePath, md5 = "", syncedAtMs = now)
                return PullOutcome(unreadable = err)
            }

            val documentId = AnnotationWriter.DRIVE_PREFIX + fileId
            val remote = identifyLooseAnnotations(
                embedded = embedded,
                state = state,
                local = strokeStore.loadDocument(documentId),
                loadBackup = { downloadBackup(accessToken, fileId)?.second },
            )
            val merge = strokeStore.mergeDocument(documentId, remote.annotations)
            usingPdf { pdfBackend.stripArcoViewerAnnotations(downloaded, base, keepNames = remote.unknownStamps) }
            // Rewritten even if nothing is missing, because the Google Drive app does not show /Ink annotations.
            val hasOldFormat = embedded.inks.isNotEmpty() || embedded.stamps.any { it.name !in remote.unknownStamps }
            if (canEdit && !embedded.isProtected && (merge.remoteBehind || hasOldFormat)) {
                dao.markLocalEdit(fileId)
            }
            // Last, so that an interruption anywhere above just repeats the merge.
            dao.updateLocalCache(fileId, base.absolutePath, md5Of(downloaded), now)
            return PullOutcome(annotationsChanged = merge.localChanged, isProtected = embedded.isProtected)
        } finally {
            downloaded.delete()
        }
    }

    // shortcut: a protected PDF only fetches the backup made on another device when it is downloaded or
    // annotated here; check it on every sync if somebody uses protected PDFs on several devices at once.
    private suspend fun syncPrivateBackup(
        accessToken: String,
        fileId: String,
        soFar: SyncItemResult.Synced,
    ): SyncItemResult {
        val documentId = AnnotationWriter.DRIVE_PREFIX + fileId
        val existing = downloadBackup(accessToken, fileId)
        // An unreadable backup is never replaced: it may be the only copy.
        val backup = if (existing == null) DocumentAnnotations() else checkNotNull(existing.second) {
            "La copia privada de anotaciones en Drive no se puede leer."
        }
        val editSeq = dao.getItem(fileId)?.localEditSeq ?: return SyncItemResult.Skipped
        val merge = strokeStore.mergeDocument(documentId, backup)
        if (merge.remoteBehind) {
            val bundle = strokeStore.encodeBundle(strokeStore.loadDocument(documentId))
            api.uploadAppDataBytes(accessToken, appDataFileName(fileId), existing?.first, bundle)
        }
        dao.markUploaded(fileId, editSeq, System.currentTimeMillis())
        return soFar.copy(
            uploaded = merge.remoteBehind,
            annotationsChanged = soFar.annotationsChanged || merge.localChanged,
            isPrivateBackup = true,
        )
    }

    /** Drive id and content (null if unreadable) of the user's private backup, or null if there is none. */
    private suspend fun downloadBackup(accessToken: String, fileId: String): Pair<String, DocumentAnnotations?>? {
        val appDataId = api.findAppDataFileId(accessToken, appDataFileName(fileId)) ?: return null
        return appDataId to strokeStore.decodeBundle(api.downloadAppDataBytes(accessToken, appDataId))
    }

    /** Runs PDF or bundle processing, turning whatever a damaged or huge file causes into one exception. */
    private suspend fun <T> usingPdf(block: suspend () -> T): T = try {
        block()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (protectedPdf: ProtectedPdfException) {
        throw protectedPdf
    } catch (err: Exception) {
        throw UnusablePdfException(err.message ?: "No se pudo procesar el PDF", err)
    } catch (err: OutOfMemoryError) {
        throw UnusablePdfException("El PDF es demasiado grande para la memoria de este dispositivo", err)
    }

    private class UnusablePdfException(message: String, cause: Throwable) : Exception(message, cause)

    companion object {
        private const val MAX_ATTEMPTS = 3
        private val TRANSIENT_HTTP_CODES = setOf(408, 429)
        private fun appDataFileName(fileId: String): String = "arcoviewer_strokes_${fileId}.arcb"

        private fun md5Of(file: File): String {
            val digest = MessageDigest.getInstance("MD5")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

internal class IdentifiedAnnotations(
    val annotations: DocumentAnnotations,
    /** Symbols nobody knows how to edit; they stay in the PDF as they are. */
    val unknownStamps: Set<String>,
)

/**
 * App versions before the embedded state wrote plain annotations, slightly simplified. Each one is matched
 * with the exact stroke it came from, or imported as drawn if no copy of the original is left.
 */
internal suspend fun identifyLooseAnnotations(
    embedded: EmbeddedAnnotations,
    state: DocumentAnnotations?,
    local: DocumentAnnotations,
    loadBackup: suspend () -> DocumentAnnotations?,
): IdentifiedAnnotations {
    val looseInks = embedded.inks.filter { state == null || !it.hasState }
    // Those versions could also write the same symbol twice, one exactly on top of the other.
    val looseStamps = embedded.stamps.filter { state == null || !it.hasState }
        .distinctBy { listOf(it.pageIndex, it.left, it.top, it.right, it.bottom) }
    val known = state ?: DocumentAnnotations()
    if (looseInks.isEmpty() && looseStamps.isEmpty()) return IdentifiedAnnotations(known, emptySet())

    val sources = listOfNotNull(known, local, loadBackup())
    val strokes = known.strokes.mapValuesTo(HashMap()) { it.value.toMutableList() }
    val symbols = known.symbols.mapValuesTo(HashMap()) { it.value.toMutableList() }
    fun erased(id: String) = (known.counters[id] ?: 1) % 2 == 0

    for (ink in looseInks) {
        val page = ink.pageIndex
        val stroke = sources.firstNotNullOfOrNull { source -> source.strokes[page]?.firstOrNull { sameInk(it, ink.stroke) } }
            ?: ink.stroke
        if (!erased(DocumentAnnotations.strokeId(page, stroke))) strokes.getOrPut(page) { mutableListOf() } += stroke
    }
    val unknownStamps = HashSet<String>()
    val identified = HashSet<String>()
    for (stamp in looseStamps) {
        val page = stamp.pageIndex
        val symbol = sources.firstNotNullOfOrNull { source ->
            source.symbols[page]?.firstOrNull {
                it.id !in identified && it.centerX in stamp.left..stamp.right && it.centerY in stamp.top..stamp.bottom
            }
        }
        if (symbol == null) {
            unknownStamps += stamp.name
        } else {
            identified += symbol.id
            if (!erased(DocumentAnnotations.symbolId(page, symbol))) symbols.getOrPut(page) { mutableListOf() } += symbol
        }
    }
    val annotations = DocumentAnnotations(
        strokes = strokes.mapValues { (page, list) -> list.distinctBy { DocumentAnnotations.strokeId(page, it) } },
        symbols = symbols.mapValues { (_, list) -> list.distinctBy(MusicSymbolAnnotation::id) },
        counters = known.counters,
    )
    return IdentifiedAnnotations(annotations, unknownStamps)
}

/** Same colour, ends and extent, within what older versions lost when writing the PDF. */
private fun sameInk(a: ArcoStroke, b: ArcoStroke): Boolean {
    if ((a.colorArgb xor b.colorArgb) and 0xFFFFFF != 0 || a.points.isEmpty() || b.points.isEmpty()) return false
    fun shape(stroke: ArcoStroke): List<Float> {
        val first = stroke.points.first()
        val last = stroke.points.last()
        return listOf(
            first.x, first.y, last.x, last.y,
            stroke.points.minOf { it.x }, stroke.points.minOf { it.y },
            stroke.points.maxOf { it.x }, stroke.points.maxOf { it.y },
        )
    }
    return shape(a).zip(shape(b)).all { (p, q) -> abs(p - q) <= 2f }
}
