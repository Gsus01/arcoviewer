package com.arcoviewer.app.drive

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.arcoviewer.app.data.AndroidArcoDatabase
import com.arcoviewer.app.pdf.AndroidPdfAnnotationBackend
import com.arcoviewer.app.storage.StrokeStore
import java.util.concurrent.TimeUnit

/**
 * Background offline upload queue worker. Runs automatically when connectivity returns
 * and pushes any pending Drive annotation changes without blocking the UI.
 */
class DriveSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val dao = AndroidArcoDatabase.getInstance(applicationContext).driveDao()
        val pending = dao.getPendingSyncItems()
        if (pending.isEmpty()) return Result.success()

        val auth = DriveAuthManager(applicationContext)
        val token = when (val outcome = auth.authorize()) {
            is DriveAuthOutcome.Authorized -> outcome.accessToken
            is DriveAuthOutcome.NeedsConsent -> {
                Log.w("ArcoSync", "Background sync deferred: Drive consent required.")
                return Result.success()
            }
            is DriveAuthOutcome.Failed -> {
                Log.w("ArcoSync", "Background sync auth failed: ${outcome.message}")
                return Result.retry()
            }
        }

        val strokeStore = StrokeStore(applicationContext)
        val engine = DriveSyncEngine(
            filesDir = applicationContext.filesDir,
            cacheRootDir = applicationContext.cacheDir,
            dao = dao,
            strokeStore = strokeStore.core,
            pdfExporter = AndroidPdfAnnotationBackend(applicationContext),
        )

        var shouldRetry = false
        for (item in pending) {
            when (val res = engine.syncItem(token, item.fileId)) {
                is SyncItemResult.Failed -> {
                    if (res.isTransientNetwork) shouldRetry = true
                    if (res.isAuthError) {
                        auth.clearCachedToken()
                        shouldRetry = true
                        break
                    }
                }
                else -> Unit
            }
        }

        if (!shouldRetry && dao.getPendingSyncItems().isNotEmpty()) {
            shouldRetry = true
        }
        return if (shouldRetry) Result.retry() else Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "arcoviewer_drive_sync"

        fun enqueue(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<DriveSyncWorker>()
                .setConstraints(constraints)
                .setInitialDelay(4, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
