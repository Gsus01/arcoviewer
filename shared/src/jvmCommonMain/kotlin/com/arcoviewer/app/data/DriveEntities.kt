package com.arcoviewer.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.arcoviewer.app.drive.DriveSyncPlanner
import com.arcoviewer.app.drive.OfflineStatus
import java.io.File

@Entity(tableName = "pinned_folders")
data class PinnedFolderEntity(
    @PrimaryKey val folderId: String,
    val name: String,
    val resourceKey: String? = null,
    val addedAtMs: Long,
    val lastSyncedAtMs: Long = 0L,
)

@Entity(tableName = "local_folders")
data class LocalFolderEntity(
    @PrimaryKey val treeUri: String,
    val name: String,
    val addedAtMs: Long,
)

@Entity(tableName = "favorite_folders")
data class FavoriteFolderEntity(
    @PrimaryKey val key: String,
    val isDrive: Boolean,
    val folderId: String,
    val rootId: String,
    val name: String,
    val parentName: String,
    val resourceKey: String? = null,
    val addedAtMs: Long,
) {
    companion object {
        fun driveKey(folderId: String): String = "drive_$folderId"
        fun localKey(treeUri: String, documentId: String): String = "local_${treeUri}|$documentId"
        // Uses treeUri as documentId so shared UI can match root local folders without platform SAF APIs.
        fun localRootKey(treeUri: String): String = localKey(treeUri, treeUri)
    }
}

@Entity(tableName = "folder_score_order")
data class FolderScoreOrderEntity(
    @PrimaryKey val folderKey: String,
    val orderedIdsJson: String,
)

@Entity(
    tableName = "drive_items",
    indices = [Index("parentId"), Index("rootFolderId")],
)
data class DriveItemEntity(
    @PrimaryKey val fileId: String,
    val parentId: String,
    val rootFolderId: String,
    val name: String,
    val mimeType: String,
    val canEdit: Boolean,
    val md5Checksum: String?,
    val headRevisionId: String?,
    val modifiedTime: String?,
    val sizeBytes: Long,
    val localPath: String? = null,
    val localMd5: String? = null,
    val lastSyncedAtMs: Long = 0L,
    val hasPendingSync: Boolean = false,
    val lastSyncError: String? = null,
    /** Goes up with every edit, so an upload can tell whether anything was drawn after it read the pages. */
    @ColumnInfo(defaultValue = "0") val localEditSeq: Long = 0L,
) {
    val isFolder: Boolean get() = mimeType == DriveSyncPlanner.MIME_FOLDER
    val isPdf: Boolean get() = mimeType == DriveSyncPlanner.MIME_PDF

    fun offlineStatus(): OfflineStatus {
        val exists = localPath != null && File(localPath).let { it.exists() && it.length() > 0L }
        return DriveSyncPlanner.offlineStatus(exists, localMd5, md5Checksum)
    }
}
