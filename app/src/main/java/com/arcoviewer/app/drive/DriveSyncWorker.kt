package com.arcoviewer.app.drive

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.arcoviewer.app.ArcoApplication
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
        val app = applicationContext as ArcoApplication
        val dao = app.driveDao
        app.annotationWriter.awaitIdle()
        val pending = dao.getPendingSyncItems()
        if (pending.isEmpty()) return Result.success()

        val auth = app.driveAuth
        val token = when (val outcome = auth.authorize()) {
            is DriveAuthOutcome.Authorized -> outcome.accessToken
            is DriveAuthOutcome.NeedsConsent -> {
                // Only the user can fix this: the library shows what is pending and asks again.
                Log.w("ArcoSync", "Background sync deferred: Drive consent required.")
                return Result.success()
            }
            is DriveAuthOutcome.Failed -> {
                Log.w("ArcoSync", "Background sync auth failed: ${outcome.message}")
                return Result.retry()
            }
        }

        var shouldRetry = false
        val permanentlyFailed = mutableSetOf<String>()
        for (item in pending) {
            when (val res = app.driveSyncEngine.syncItem(token, item.fileId)) {
                is SyncItemResult.Failed -> {
                    if (res.isTransientNetwork) shouldRetry = true else permanentlyFailed += item.fileId
                    if (res.isAuthError) {
                        auth.clearCachedToken()
                        shouldRetry = true
                        break
                    }
                }
                else -> Unit
            }
        }

        if (!shouldRetry && dao.getPendingSyncItems().any { it.fileId !in permanentlyFailed }) {
            shouldRetry = true
        }
        return if (shouldRetry) Result.retry() else Result.success()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "arcoviewer_drive_sync"

        fun enqueue(context: Context, delaySeconds: Long = 0L) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<DriveSyncWorker>()
                .setConstraints(constraints)
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                // Exponential by default, which after a day without network means hours of waiting.
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
