package com.arcoviewer.app

import android.app.Application
import com.arcoviewer.app.data.AndroidArcoDatabase
import com.arcoviewer.app.drive.DriveApiClient
import com.arcoviewer.app.drive.DriveAuthManager
import com.arcoviewer.app.drive.DriveRepository
import com.arcoviewer.app.drive.DriveSyncEngine
import com.arcoviewer.app.ink.decodeLegacyV1AndroidStroke
import com.arcoviewer.app.pdf.AndroidPdfAnnotationBackend
import com.arcoviewer.app.storage.AnnotationWriter
import com.arcoviewer.app.storage.ArcoStrokeStore
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Holds what the screen and the background upload worker share, so that neither works behind the other's back. */
class ArcoApplication : Application() {
    val driveDao by lazy { AndroidArcoDatabase.getInstance(this).driveDao() }
    val driveAuth by lazy { DriveAuthManager(this) }
    val strokeStore by lazy { ArcoStrokeStore(filesDir, ::decodeLegacyV1AndroidStroke) }

    /** Outlives the activity: closing the score or the app screen must not cancel a save. */
    val annotationWriter by lazy {
        AnnotationWriter(strokeStore, driveDao, CoroutineScope(SupervisorJob() + Dispatchers.IO))
    }
    private val driveApi by lazy { DriveApiClient() }
    val driveSyncEngine by lazy {
        DriveSyncEngine(filesDir, cacheDir, driveDao, strokeStore, AndroidPdfAnnotationBackend(this), driveApi)
    }
    val driveRepository by lazy { DriveRepository(driveDao, driveSyncEngine, driveApi) }

    override fun onCreate() {
        super.onCreate()
        PDFBoxResourceLoader.init(applicationContext)
    }
}
