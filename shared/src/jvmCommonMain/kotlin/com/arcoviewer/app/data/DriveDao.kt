package com.arcoviewer.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface DriveDao {

    @Query("SELECT * FROM pinned_folders ORDER BY addedAtMs DESC")
    fun observePinnedFolders(): Flow<List<PinnedFolderEntity>>

    @Query("SELECT * FROM pinned_folders WHERE folderId = :folderId")
    suspend fun getPinnedFolder(folderId: String): PinnedFolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPinnedFolder(folder: PinnedFolderEntity)

    @Query("UPDATE pinned_folders SET lastSyncedAtMs = :syncedAtMs, name = :name WHERE folderId = :folderId")
    suspend fun updatePinnedFolderSync(folderId: String, name: String, syncedAtMs: Long)

    @Query("DELETE FROM pinned_folders WHERE folderId = :folderId")
    suspend fun deletePinnedFolder(folderId: String)

    @Query(
        "SELECT * FROM drive_items WHERE parentId = :parentId " +
            "ORDER BY CASE WHEN mimeType = 'application/vnd.google-apps.folder' THEN 0 ELSE 1 END, " +
            "name COLLATE NOCASE ASC",
    )
    fun observeItemsInFolder(parentId: String): Flow<List<DriveItemEntity>>

    @Query("SELECT * FROM drive_items WHERE parentId = :parentId")
    suspend fun getItemsInFolder(parentId: String): List<DriveItemEntity>

    @Query("SELECT * FROM drive_items WHERE fileId = :fileId")
    suspend fun getItem(fileId: String): DriveItemEntity?

    @Query("SELECT * FROM drive_items WHERE rootFolderId = :rootFolderId")
    suspend fun getItemsByRoot(rootFolderId: String): List<DriveItemEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNewItems(items: List<DriveItemEntity>)

    @Query(
        "UPDATE drive_items SET parentId = :parentId, rootFolderId = :rootFolderId, name = :name, " +
            "mimeType = :mimeType, canEdit = :canEdit, md5Checksum = :md5Checksum, " +
            "headRevisionId = :headRevisionId, modifiedTime = :modifiedTime, sizeBytes = :sizeBytes " +
            "WHERE fileId = :fileId",
    )
    suspend fun updateRemoteMetadata(
        fileId: String,
        parentId: String,
        rootFolderId: String,
        name: String,
        mimeType: String,
        canEdit: Boolean,
        md5Checksum: String?,
        headRevisionId: String?,
        modifiedTime: String?,
        sizeBytes: Long,
    )

    /** Stores what Drive reported without touching what only this device knows (cache and unsent edits). */
    @Transaction
    suspend fun mergeRemoteItems(items: List<DriveItemEntity>) {
        insertNewItems(items)
        for (item in items) {
            updateRemoteMetadata(
                fileId = item.fileId,
                parentId = item.parentId,
                rootFolderId = item.rootFolderId,
                name = item.name,
                mimeType = item.mimeType,
                canEdit = item.canEdit,
                md5Checksum = item.md5Checksum,
                headRevisionId = item.headRevisionId,
                modifiedTime = item.modifiedTime,
                sizeBytes = item.sizeBytes,
            )
        }
    }

    @Query(
        "UPDATE drive_items SET localPath = :localPath, localMd5 = :md5, md5Checksum = :md5, " +
            "lastSyncedAtMs = :syncedAtMs WHERE fileId = :fileId",
    )
    suspend fun updateLocalCache(fileId: String, localPath: String, md5: String, syncedAtMs: Long)

    @Query(
        "UPDATE drive_items SET hasPendingSync = 1, localEditSeq = localEditSeq + 1, lastSyncError = NULL " +
            "WHERE fileId = :fileId",
    )
    suspend fun markLocalEdit(fileId: String)

    @Query("UPDATE drive_items SET lastSyncError = :error WHERE fileId = :fileId")
    suspend fun setSyncError(fileId: String, error: String?)

    /** Only clears the pending flag if nothing was drawn since the upload read [uploadedEditSeq]. */
    @Query(
        "UPDATE drive_items SET hasPendingSync = CASE WHEN localEditSeq = :uploadedEditSeq THEN 0 ELSE 1 END, " +
            "lastSyncError = NULL, lastSyncedAtMs = :syncedAtMs WHERE fileId = :fileId",
    )
    suspend fun markUploaded(fileId: String, uploadedEditSeq: Long, syncedAtMs: Long)

    @Query("SELECT * FROM drive_items WHERE hasPendingSync = 1")
    fun observePendingSyncItems(): Flow<List<DriveItemEntity>>

    @Query("SELECT * FROM drive_items WHERE hasPendingSync = 1")
    suspend fun getPendingSyncItems(): List<DriveItemEntity>

    /** Takes a score out of its folder but keeps the row: it may be open right now or have unsent strokes. */
    @Query("UPDATE drive_items SET parentId = '', rootFolderId = '' WHERE fileId = :fileId")
    suspend fun detachItem(fileId: String)

    @Query(
        "UPDATE drive_items SET parentId = '', rootFolderId = '', localPath = NULL, localMd5 = NULL " +
            "WHERE rootFolderId = :rootFolderId",
    )
    suspend fun detachItemsByRoot(rootFolderId: String)

    @Query("DELETE FROM drive_items WHERE fileId = :fileId")
    suspend fun deleteItem(fileId: String)

    @Query("SELECT * FROM local_folders ORDER BY addedAtMs DESC")
    fun observeLocalFolders(): Flow<List<LocalFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLocalFolder(folder: LocalFolderEntity)

    @Query("DELETE FROM local_folders WHERE treeUri = :treeUri")
    suspend fun deleteLocalFolder(treeUri: String)

    @Query("SELECT * FROM favorite_folders ORDER BY addedAtMs DESC")
    fun observeFavoriteFolders(): Flow<List<FavoriteFolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFavoriteFolder(favorite: FavoriteFolderEntity)

    @Query("DELETE FROM favorite_folders WHERE `key` = :key")
    suspend fun deleteFavoriteFolder(key: String)

    @Query("DELETE FROM favorite_folders WHERE isDrive = 1 AND rootId = :rootFolderId")
    suspend fun deleteDriveFavoritesByRoot(rootFolderId: String)

    @Query("DELETE FROM favorite_folders WHERE isDrive = 0 AND rootId = :treeUri")
    suspend fun deleteLocalFavoritesByRoot(treeUri: String)

    @Query("SELECT * FROM folder_score_order WHERE folderKey = :folderKey")
    fun observeFolderScoreOrder(folderKey: String): Flow<FolderScoreOrderEntity?>

    @Query("SELECT * FROM folder_score_order WHERE folderKey = :folderKey")
    suspend fun getFolderScoreOrder(folderKey: String): FolderScoreOrderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolderScoreOrder(order: FolderScoreOrderEntity)
}
