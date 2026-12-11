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
    version = 4,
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

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
        )
    }
}

@Suppress("KotlinNoActualForExpect")
expect object ArcoDatabaseConstructor : RoomDatabaseConstructor<ArcoDatabase> {
    override fun initialize(): ArcoDatabase
}
