package com.arcoviewer.app.data

import android.content.Context
import androidx.room.Room

object AndroidArcoDatabase {
    @Volatile
    private var instance: ArcoDatabase? = null

    fun getInstance(context: Context): ArcoDatabase =
        instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder<ArcoDatabase>(
                context = context.applicationContext,
                name = context.applicationContext.getDatabasePath(ArcoDatabase.DB_NAME).absolutePath,
            )
                .addMigrations(*ArcoDatabase.ALL_MIGRATIONS)
                .build()
                .also { instance = it }
        }
}
