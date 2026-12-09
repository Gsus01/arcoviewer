package com.arcoviewer.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [PinnedFolderEntity::class, DriveItemEntity::class, LocalFolderEntity::class],
    version = 2,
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

        @Volatile
        private var instance: ArcoDatabase? = null

        fun getInstance(context: Context): ArcoDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ArcoDatabase::class.java,
                    "arcoviewer.db",
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { instance = it }
            }
    }
}
