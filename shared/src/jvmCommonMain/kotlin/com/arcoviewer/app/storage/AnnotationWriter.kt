package com.arcoviewer.app.storage

import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Writes every annotation edit to disk one at a time, in the order the user made them.
 * [scope] must outlive the screen so that leaving a score never cancels a write.
 */
class AnnotationWriter(
    private val store: ArcoStrokeStore,
    private val dao: DriveDao,
    scope: CoroutineScope,
) {
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch { for (task in queue) task() }
    }

    fun submit(
        documentId: String,
        pageIndex: Int,
        removedStrokes: List<ArcoStroke>,
        addedStrokes: List<ArcoStroke>,
        removedSymbols: List<MusicSymbolAnnotation>,
        addedSymbols: List<MusicSymbolAnnotation>,
        onSaved: () -> Unit,
        onFailed: (Throwable) -> Unit,
    ) {
        val driveFileId = documentId.takeIf { it.startsWith(DRIVE_PREFIX) }?.removePrefix(DRIVE_PREFIX)
        queue.trySend {
            try {
                // Flagged before the write so a crash cannot leave unsent ink unflagged, and again after it
                // so an upload that read the pages in between does not count this edit as sent.
                driveFileId?.let { dao.markLocalEdit(it) }
                store.applyEdit(documentId, pageIndex, removedStrokes, addedStrokes, removedSymbols, addedSymbols)
                driveFileId?.let { dao.markLocalEdit(it) }
                onSaved()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                ArcoLog.e("ArcoStrokeStore", "Could not save page $pageIndex of $documentId", err)
                onFailed(err)
            }
        }
    }

    /** Suspends until every edit submitted so far is on disk. */
    suspend fun awaitIdle() {
        val done = CompletableDeferred<Unit>()
        queue.send { done.complete(Unit) }
        done.await()
    }

    companion object {
        const val DRIVE_PREFIX = "drive_"
    }
}
