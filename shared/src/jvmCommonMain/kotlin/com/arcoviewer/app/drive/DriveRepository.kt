package com.arcoviewer.app.drive

import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File

data class SyncProgress(
    val currentName: String,
    val completed: Int,
    val total: Int,
)

data class FolderSyncSummary(
    val downloaded: Int = 0,
    val uploaded: Int = 0,
    val failedNames: List<String> = emptyList(),
    val firstError: String? = null,
    val isAuthError: Boolean = false,
) {
    fun message(): String {
        val done = listOfNotNull(
            "$downloaded descargadas".takeIf { downloaded > 0 },
            "$uploaded subidas".takeIf { uploaded > 0 },
        ).joinToString(" · ")
        if (failedNames.isEmpty()) return if (done.isEmpty()) "Todo está sincronizado con Drive" else "Sincronizado: $done"
        val names = failedNames.take(3).joinToString(", ") + if (failedNames.size > 3) "…" else ""
        return "${failedNames.size} sin sincronizar ($names): $firstError" + if (done.isEmpty()) "" else " · $done"
    }
}

sealed interface PinLinkResult {
    data class PinnedFolder(val folder: PinnedFolderEntity) : PinLinkResult
    data class DirectPdf(val item: DriveItemEntity, val localFile: File) : PinLinkResult
}

/**
 * Coordinates Google Drive API v3 metadata/downloads with local Room cache for offline rehearsal use.
 */
class DriveRepository(
    private val dao: DriveDao,
    private val engine: DriveSyncEngine,
    private val api: DriveApiClient = DriveApiClient(),
) {
    fun observePinnedFolders(): Flow<List<PinnedFolderEntity>> = dao.observePinnedFolders()

    fun observeFolderItems(parentId: String): Flow<List<DriveItemEntity>> = dao.observeItemsInFolder(parentId)

    suspend fun getItem(fileId: String): DriveItemEntity? = dao.getItem(fileId)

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
            // A score that already belongs to a pinned folder stays there.
            val folderRow = dao.getItem(meta.id)?.takeIf { it.parentId.isNotEmpty() }
            dao.mergeRemoteItems(
                listOf(
                    meta.toEntity(
                        parentId = folderRow?.parentId ?: DIRECT_PDF_PARENT,
                        rootFolderId = folderRow?.rootFolderId ?: DIRECT_PDF_PARENT,
                    ),
                ),
            )
            val file = engine.download(accessToken, meta.id, parsed.resourceKey)
            return PinLinkResult.DirectPdf(checkNotNull(dao.getItem(meta.id)), file)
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
        dao.mergeRemoteItems(remoteChildren.map { it.toEntity(folderId, rootFolderId) })
        val remoteIds = remoteChildren.mapTo(HashSet()) { it.id }
        for (item in dao.getItemsInFolder(folderId)) {
            if (item.fileId in remoteIds) continue
            if (item.isPdf) dao.detachItem(item.fileId) else dao.deleteItem(item.fileId)
        }

        if (folderId == rootFolderId) {
            dao.getPinnedFolder(rootFolderId)?.let { pinned ->
                dao.updatePinnedFolderSync(rootFolderId, pinned.name, System.currentTimeMillis())
            }
        }
        return dao.getItemsInFolder(folderId)
    }

    private fun DriveFileDto.toEntity(parentId: String, rootFolderId: String) = DriveItemEntity(
        fileId = id,
        parentId = parentId,
        rootFolderId = rootFolderId,
        name = name,
        mimeType = mimeType,
        canEdit = canEdit,
        md5Checksum = md5Checksum,
        headRevisionId = headRevisionId,
        modifiedTime = modifiedTime,
        sizeBytes = sizeBytes,
    )

    /**
     * Returns the copy on this device at once if there is one, so that opening a score never waits for the
     * network; `DriveSyncEngine.syncItem` brings it up to date afterwards.
     */
    suspend fun ensureFileDownloaded(accessToken: String?, item: DriveItemEntity): File {
        val existingFile = item.localPath?.let(::File)
        if (existingFile != null && existingFile.length() > 0L) return existingFile
        check(!accessToken.isNullOrBlank()) {
            "Esta partitura no está descargada. Conéctate a Google Drive para bajarla."
        }
        return engine.download(accessToken, item.fileId)
    }

    /** Sends everything pending and downloads whatever is missing or outdated under [folderId]. */
    suspend fun syncFolderTreeOffline(
        accessToken: String,
        folderId: String,
        rootFolderId: String,
        resourceKey: String? = null,
        onProgress: (SyncProgress) -> Unit,
    ): FolderSyncSummary {
        val visited = mutableSetOf<String>()
        val queue = ArrayDeque<Pair<String, String?>>()
        queue.addLast(folderId to resourceKey)

        val toSync = LinkedHashMap<String, String>()
        dao.getPendingSyncItems().forEach { toSync[it.fileId] = it.name }
        while (queue.isNotEmpty()) {
            val (currentFolderId, currentKey) = queue.removeFirst()
            if (!visited.add(currentFolderId)) continue

            onProgress(SyncProgress(currentName = "Indexando carpetas...", completed = 0, total = 0))
            for (child in refreshFolder(accessToken, currentFolderId, rootFolderId, currentKey)) {
                if (child.isFolder) {
                    queue.addLast(child.fileId to null)
                } else if (child.isPdf && child.offlineStatus() != OfflineStatus.UP_TO_DATE) {
                    toSync[child.fileId] = child.name
                }
            }
        }

        var summary = FolderSyncSummary()
        var transientFailuresInARow = 0
        val names = toSync.entries.toList()
        for ((idx, entry) in names.withIndex()) {
            val (fileId, name) = entry
            onProgress(SyncProgress(currentName = name, completed = idx, total = names.size))
            when (val result = engine.syncItem(accessToken, fileId)) {
                is SyncItemResult.Synced -> {
                    transientFailuresInARow = 0
                    summary = summary.copy(
                        downloaded = summary.downloaded + if (result.baseChanged) 1 else 0,
                        uploaded = summary.uploaded + if (result.uploaded) 1 else 0,
                    )
                }
                is SyncItemResult.Failed -> {
                    if (result.isTransientNetwork) transientFailuresInARow++
                    // Without session or network the rest would fail too, each after its own timeout.
                    val giveUp = result.isAuthError || transientFailuresInARow == 3
                    val failed = if (giveUp) names.drop(idx).map { it.value } else listOf(name)
                    summary = summary.copy(
                        failedNames = summary.failedNames + failed,
                        firstError = summary.firstError ?: result.message,
                        isAuthError = result.isAuthError,
                    )
                    if (giveUp) break
                }
                SyncItemResult.Skipped -> Unit
            }
        }
        onProgress(SyncProgress(currentName = "", completed = names.size, total = names.size))
        return summary
    }

    suspend fun unpinFolder(folderId: String) = withContext(Dispatchers.IO) {
        val items = dao.getItemsByRoot(folderId)
        for (item in items) {
            item.localPath?.let { File(it).delete() }
        }
        items.filter { it.isFolder }.forEach { dao.deleteItem(it.fileId) }
        dao.detachItemsByRoot(folderId)
        dao.deletePinnedFolder(folderId)
    }

    companion object {
        private const val DIRECT_PDF_PARENT = "__direct__"
    }
}
