package com.arcoviewer.app.drive

import android.content.Context
import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import com.arcoviewer.app.pdf.PdfInkExporter
import com.arcoviewer.app.storage.StrokeStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

data class SyncProgress(
    val currentName: String,
    val completed: Int,
    val total: Int,
)

sealed interface PinLinkResult {
    data class PinnedFolder(val folder: PinnedFolderEntity) : PinLinkResult
    data class DirectPdf(val item: DriveItemEntity, val localFile: File) : PinLinkResult
}

/**
 * Coordinates Google Drive API v3 metadata/downloads with local Room cache for offline rehearsal use.
 */
class DriveRepository(
    context: Context,
    private val dao: DriveDao,
    private val api: DriveApiClient = DriveApiClient(),
    private val strokeStore: StrokeStore = StrokeStore(context),
) {
    private val cacheDir = File(context.filesDir, "drive_cache").apply { mkdirs() }

    fun observePinnedFolders(): Flow<List<PinnedFolderEntity>> = dao.observePinnedFolders()

    fun observeFolderItems(parentId: String): Flow<List<DriveItemEntity>> = dao.observeItemsInFolder(parentId)

    suspend fun getItem(fileId: String): DriveItemEntity? = dao.getItem(fileId)

    fun localCacheFile(fileId: String): File = File(cacheDir, "$fileId.pdf")

    suspend fun pinFromUrl(accessToken: String, rawUrl: String): PinLinkResult {
        val parsed = DriveUrlParser.parse(rawUrl)
            ?: throw IllegalArgumentException("URL o ID de Google Drive no válido.")

        val meta = api.getFileMetadata(accessToken, parsed.id, parsed.resourceKey)
        val now = System.currentTimeMillis()

        if (meta.mimeType == DriveSyncPlanner.MIME_FOLDER) {
            val folder = PinnedFolderEntity(
                folderId = meta.id,
                name = meta.name,
                resourceKey = parsed.resourceKey,
                addedAtMs = now,
                lastSyncedAtMs = now,
            )
            dao.upsertPinnedFolder(folder)
            refreshFolder(accessToken, meta.id, meta.id, parsed.resourceKey)
            return PinLinkResult.PinnedFolder(folder)
        }

        if (meta.mimeType == DriveSyncPlanner.MIME_PDF) {
            val dest = localCacheFile(meta.id)
            downloadPdfForCache(accessToken, meta.id, dest, parsed.resourceKey)
            val prev = dao.getItem(meta.id)
            val entity = DriveItemEntity(
                fileId = meta.id,
                parentId = DIRECT_PDF_PARENT,
                rootFolderId = DIRECT_PDF_PARENT,
                name = meta.name,
                mimeType = meta.mimeType,
                canEdit = meta.canEdit,
                md5Checksum = meta.md5Checksum,
                headRevisionId = meta.headRevisionId,
                modifiedTime = meta.modifiedTime,
                sizeBytes = meta.sizeBytes,
                localPath = dest.absolutePath,
                localMd5 = meta.md5Checksum,
                lastSyncedAtMs = now,
                hasPendingSync = prev?.hasPendingSync ?: false,
                lastSyncError = prev?.lastSyncError,
            )
            dao.upsertItems(listOf(entity))
            return PinLinkResult.DirectPdf(entity, dest)
        }

        throw IllegalArgumentException("El enlace apunta a un tipo no soportado (${meta.mimeType}). Usa una carpeta o un PDF.")
    }

    suspend fun refreshFolder(
        accessToken: String,
        folderId: String,
        rootFolderId: String,
        resourceKey: String? = null,
    ): List<DriveItemEntity> {
        val remoteChildren = api.listFolderChildren(accessToken, folderId, resourceKey)
        val existingById = dao.getItemsInFolder(folderId).associateBy { it.fileId }
        val now = System.currentTimeMillis()

        val merged = remoteChildren.map { dto ->
            val prev = existingById[dto.id] ?: dao.getItem(dto.id)
            val cachedFile = prev?.localPath?.let { File(it) }
            val stillOnDisk = cachedFile != null && cachedFile.exists() && cachedFile.length() > 0L
            DriveItemEntity(
                fileId = dto.id,
                parentId = folderId,
                rootFolderId = rootFolderId,
                name = dto.name,
                mimeType = dto.mimeType,
                canEdit = dto.canEdit,
                md5Checksum = dto.md5Checksum,
                headRevisionId = dto.headRevisionId,
                modifiedTime = dto.modifiedTime,
                sizeBytes = dto.sizeBytes,
                localPath = if (stillOnDisk) prev.localPath else null,
                localMd5 = if (stillOnDisk) prev.localMd5 else null,
                lastSyncedAtMs = now,
                hasPendingSync = prev?.hasPendingSync ?: false,
                lastSyncError = prev?.lastSyncError,
            )
        }

        if (merged.isEmpty()) {
            dao.deleteAllItemsInFolder(folderId)
        } else {
            dao.upsertItems(merged)
            dao.deleteRemovedItemsInFolder(folderId, merged.map { it.fileId })
        }

        if (folderId == rootFolderId) {
            dao.getPinnedFolder(rootFolderId)?.let { pinned ->
                dao.updatePinnedFolderSync(rootFolderId, pinned.name, now)
            }
        }
        return merged
    }

    suspend fun ensureFileDownloaded(
        accessToken: String?,
        item: DriveItemEntity,
    ): File {
        val existingFile = item.localPath?.let { File(it) }
        val exists = existingFile != null && existingFile.exists() && existingFile.length() > 0L
        val status = DriveSyncPlanner.offlineStatus(exists, item.localMd5, item.md5Checksum)

        // If already cached and either up-to-date or currently offline, open local copy immediately.
        if (exists && (status == OfflineStatus.UP_TO_DATE || accessToken.isNullOrBlank())) {
            return existingFile
        }
        if (accessToken.isNullOrBlank()) {
            throw IllegalStateException("Esta partitura no está descargada. Conéctate a Google Drive para bajarla.")
        }

        val dest = localCacheFile(item.fileId)
        downloadPdfForCache(accessToken, item.fileId, dest)
        dao.updateLocalCache(
            fileId = item.fileId,
            localPath = dest.absolutePath,
            localMd5 = item.md5Checksum,
            syncedAtMs = System.currentTimeMillis(),
        )
        return dest
    }

    private suspend fun downloadPdfForCache(
        accessToken: String,
        fileId: String,
        dest: File,
        resourceKey: String? = null,
    ) {
        api.downloadFile(accessToken, fileId, dest, resourceKey)
        // Strip our own PDF annotations when live local strokes exist so they are never double-rendered.
        if (strokeStore.hasAnyLocalStrokes("drive_$fileId")) {
            PdfInkExporter.stripArcoViewerAnnotations(dest, dest)
        }
    }

    /**
     * Recursively indexes subfolders and downloads every new or updated PDF under [folderId].
     */
    suspend fun syncFolderTreeOffline(
        accessToken: String,
        folderId: String,
        rootFolderId: String,
        resourceKey: String? = null,
        onProgress: (SyncProgress) -> Unit,
    ): Int {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<Pair<String, String?>>()
        queue.addLast(folderId to resourceKey)

        val pdfsToDownload = mutableListOf<DriveItemEntity>()
        while (queue.isNotEmpty()) {
            val (currentFolderId, currentKey) = queue.removeFirst()
            if (!visited.add(currentFolderId)) continue

            onProgress(SyncProgress(currentName = "Indexando carpetas...", completed = 0, total = 0))
            val children = refreshFolder(accessToken, currentFolderId, rootFolderId, currentKey)
            for (child in children) {
                if (child.isFolder) {
                    queue.addLast(child.fileId to null)
                } else if (child.isPdf) {
                    val fileExists = child.localPath?.let { File(it).let { f -> f.exists() && f.length() > 0L } } == true
                    if (DriveSyncPlanner.needsDownload(child.mimeType, fileExists, child.localMd5, child.md5Checksum)) {
                        pdfsToDownload.add(child)
                    }
                }
            }
        }

        val total = pdfsToDownload.size
        pdfsToDownload.forEachIndexed { idx, item ->
            onProgress(SyncProgress(currentName = item.name, completed = idx, total = total))
            val dest = localCacheFile(item.fileId)
            downloadPdfForCache(accessToken, item.fileId, dest)
            dao.updateLocalCache(
                fileId = item.fileId,
                localPath = dest.absolutePath,
                localMd5 = item.md5Checksum,
                syncedAtMs = System.currentTimeMillis(),
            )
        }
        onProgress(SyncProgress(currentName = "", completed = total, total = total))
        return total
    }

    suspend fun unpinFolder(folderId: String) = withContext(Dispatchers.IO) {
        val items = dao.getItemsByRoot(folderId)
        for (item in items) {
            item.localPath?.let { File(it).delete() }
        }
        dao.deleteItemsByRoot(folderId)
        dao.deletePinnedFolder(folderId)
    }

    companion object {
        private const val DIRECT_PDF_PARENT = "__direct__"
    }
}
