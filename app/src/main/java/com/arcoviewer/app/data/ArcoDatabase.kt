package com.arcoviewer.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [PinnedFolderEntity::class, DriveItemEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class ArcoDatabase : RoomDatabase() {
    abstract fun driveDao(): DriveDao

    companion object {
        @Volatile
        private var instance: ArcoDatabase? = null

        fun getInstance(context: Context): ArcoDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    ArcoDatabase::class.java,
                    "arcoviewer.db",
                ).build().also { instance = it }
            }
    }
}
