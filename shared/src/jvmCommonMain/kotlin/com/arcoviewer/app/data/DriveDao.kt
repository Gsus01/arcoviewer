package com.arcoviewer.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItems(items: List<DriveItemEntity>)

    @Query("UPDATE drive_items SET localPath = :localPath, localMd5 = :localMd5, lastSyncedAtMs = :syncedAtMs WHERE fileId = :fileId")
    suspend fun updateLocalCache(fileId: String, localPath: String?, localMd5: String?, syncedAtMs: Long)

    @Query("UPDATE drive_items SET hasPendingSync = :pending, lastSyncError = :error WHERE fileId = :fileId")
    suspend fun markPendingSync(fileId: String, pending: Boolean, error: String? = null)

    @Query(
        "UPDATE drive_items SET md5Checksum = :md5Checksum, localMd5 = :md5Checksum, " +
            "headRevisionId = :headRevisionId, modifiedTime = :modifiedTime, sizeBytes = :sizeBytes, " +
            "lastSyncedAtMs = :syncedAtMs, hasPendingSync = :hasPendingSync, lastSyncError = NULL " +
            "WHERE fileId = :fileId",
    )
    suspend fun updateAfterUpload(
        fileId: String,
        md5Checksum: String?,
        headRevisionId: String?,
        modifiedTime: String?,
        sizeBytes: Long,
        syncedAtMs: Long,
        hasPendingSync: Boolean,
    )

    @Query("SELECT * FROM drive_items WHERE hasPendingSync = 1")
    suspend fun getPendingSyncItems(): List<DriveItemEntity>

    @Query("DELETE FROM drive_items WHERE parentId = :parentId AND fileId NOT IN (:keepIds)")
    suspend fun deleteRemovedItemsInFolder(parentId: String, keepIds: List<String>)

    @Query("DELETE FROM drive_items WHERE parentId = :parentId")
    suspend fun deleteAllItemsInFolder(parentId: String)

    @Query("DELETE FROM drive_items WHERE rootFolderId = :rootFolderId")
    suspend fun deleteItemsByRoot(rootFolderId: String)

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
