package com.arcoviewer.app.drive

import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Desktop replacement for Android's WorkManager sync queue:
 * debounces rapid annotation edits and retries transient/offline Drive uploads while the app runs,
 * without spinning on permanent 4xx errors.
 */
class DesktopDriveSyncScheduler(
    private val scope: CoroutineScope,
    private val dao: DriveDao,
    private val auth: DesktopDriveAuthManager,
    private val syncEngine: DriveSyncEngine,
    private val retryDelayMs: Long = 30_000L,
    private val onSyncResult: (fileId: String, result: SyncItemResult) -> Unit = { _, _ -> },
) {
    private val jobLock = Any()
    private var debounceJob: Job? = null
    private var retryJob: Job? = null

    fun scheduleUpload(delayMs: Long = 3_500L) {
        synchronized(jobLock) {
            debounceJob?.cancel()
            debounceJob = scope.launch {
                delay(delayMs)
                val shouldRetry = flushPendingOnce()
                if (shouldRetry) ensureRetryLoop()
            }
        }
    }

    /**
     * Attempts one sync pass over all pending items.
     * Returns `true` if another retry pass should be scheduled (transient network/offline error,
     * auth token refresh needed, or item edited mid-flight); returns `false` if everything synced
     * or only permanent non-transient failures remain.
     */
    suspend fun flushPendingOnce(): Boolean {
        val pending = dao.getPendingSyncItems()
        if (pending.isEmpty()) return false

        val token = when (val outcome = auth.authorizeSilently()) {
            is DesktopAuthOutcome.Authorized -> outcome.accessToken
            is DesktopAuthOutcome.NeedsClientConfig -> return false
            is DesktopAuthOutcome.Failed -> {
                // Retry while offline if the user still has a stored refresh token.
                return auth.hasStoredSession()
            }
        }

        var shouldRetry = false
        val permanentlyFailedIds = mutableSetOf<String>()
        for (item in pending) {
            val res = try {
                syncEngine.syncItem(token, item.fileId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                ArcoLog.w("ArcoSyncDesktop", "Unexpected sync failure for ${item.fileId}: ${err.message}")
                SyncItemResult.Failed(err.message ?: "Error al sincronizar", isTransientNetwork = true)
            }
            onSyncResult(item.fileId, res)
            when (res) {
                is SyncItemResult.Failed -> {
                    if (res.isAuthError) {
                        auth.clearCachedToken()
                        shouldRetry = true
                        break
                    } else if (res.isTransientNetwork) {
                        shouldRetry = true
                    } else {
                        permanentlyFailedIds.add(item.fileId)
                    }
                }
                else -> Unit
            }
        }

        if (!shouldRetry) {
            val remaining = dao.getPendingSyncItems()
            if (remaining.any { it.fileId !in permanentlyFailedIds }) {
                shouldRetry = true
            }
        }
        return shouldRetry
    }

    private fun ensureRetryLoop() {
        synchronized(jobLock) {
            if (retryJob?.isActive == true) return
            retryJob = scope.launch {
                while (isActive) {
                    delay(retryDelayMs)
                    val keepRetrying = flushPendingOnce()
                    if (!keepRetrying) break
                }
            }
        }
    }

    fun stop() {
        synchronized(jobLock) {
            debounceJob?.cancel()
            retryJob?.cancel()
            debounceJob = null
            retryJob = null
        }
    }
}
