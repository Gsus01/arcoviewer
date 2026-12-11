package com.arcoviewer.app.data

import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import java.io.File

object DesktopArcoDatabase {
    fun open(dbFile: File): ArcoDatabase {
        dbFile.parentFile?.mkdirs()
        return Room.databaseBuilder<ArcoDatabase>(
            name = dbFile.absolutePath,
        )
            .setDriver(JdbcSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(*ArcoDatabase.ALL_MIGRATIONS)
            .build()
    }
}
