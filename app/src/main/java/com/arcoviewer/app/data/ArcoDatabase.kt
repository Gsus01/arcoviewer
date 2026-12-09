package com.arcoviewer.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        PinnedFolderEntity::class,
        DriveItemEntity::class,
        LocalFolderEntity::class,
        FavoriteFolderEntity::class,
        FolderScoreOrderEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class ArcoDatabase : RoomDatabase() {
    abstract fun driveDao(): DriveDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `local_folders` (" +
                        "`treeUri` TEXT NOT NULL, " +
                        "`name` TEXT NOT NULL, " +
                        "`addedAtMs` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`treeUri`))",
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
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
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folder_score_order` (" +
                        "`folderKey` TEXT NOT NULL, " +
                        "`orderedIdsJson` TEXT NOT NULL, " +
                        "PRIMARY KEY(`folderKey`))",
                )
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `drive_items` ADD COLUMN `hasPendingSync` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `drive_items` ADD COLUMN `lastSyncError` TEXT")
            }
        }

        @Volatile
        private var instance: ArcoDatabase? = null

        fun getInstance(context: Context): ArcoDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ArcoDatabase::class.java,
                    "arcoviewer.db",
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { instance = it }
            }
    }
}
