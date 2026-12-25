package com.arcoviewer.app.data

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

@Database(
    entities = [
        PinnedFolderEntity::class,
        DriveItemEntity::class,
        LocalFolderEntity::class,
        FavoriteFolderEntity::class,
        FolderScoreOrderEntity::class,
    ],
    version = 6,
    exportSchema = true,
)
@ConstructedBy(ArcoDatabaseConstructor::class)
abstract class ArcoDatabase : RoomDatabase() {
    abstract fun driveDao(): DriveDao

    companion object {
        const val DB_NAME = "arcoviewer.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `local_folders` (" +
                        "`treeUri` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`addedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`treeUri`))",
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `favorite_folders` (" +
                        "`key` TEXT NOT NULL, " +
                        "`isDrive` INTEGER NOT NULL, " +
                        "`folderId` TEXT NOT NULL, " +
                        "`rootId` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`parentName` TEXT NOT NULL, " +
                        "`resourceKey` TEXT, " +
                        "`addedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`key`))",
                )
                connection.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folder_score_order` (" +
                        "`folderKey` TEXT NOT NULL, " +
                        "`orderedIdsJson` TEXT NOT NULL, " +
                        "PRIMARY KEY(`folderKey`))",
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `drive_items` ADD COLUMN `hasPendingSync` INTEGER NOT NULL DEFAULT 0")
                connection.execSQL("ALTER TABLE `drive_items` ADD COLUMN `lastSyncError` TEXT")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(connection: SQLiteConnection) {
                connection.execSQL("ALTER TABLE `drive_items` ADD COLUMN `localEditSeq` INTEGER NOT NULL DEFAULT 0")
                // Older versions could forget that a score had unsent strokes. An unknown md5 makes the next
                // sync compare every score with Drive once and upload whatever is missing there.
                connection.execSQL("UPDATE `drive_items` SET `localMd5` = '' WHERE `localMd5` IS NOT NULL")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(connection: SQLiteConnection) {
                // Same trick: 0.5.2 left the ink as annotations the Google Drive app does not show, so every
                // score is looked at once more and those are rewritten.
                connection.execSQL("UPDATE `drive_items` SET `localMd5` = '' WHERE `localMd5` IS NOT NULL")
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
        )
    }
}

@Suppress("KotlinNoActualForExpect")
expect object ArcoDatabaseConstructor : RoomDatabaseConstructor<ArcoDatabase> {
    override fun initialize(): ArcoDatabase
}
