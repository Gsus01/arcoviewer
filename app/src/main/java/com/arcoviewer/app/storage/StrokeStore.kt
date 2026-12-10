package com.arcoviewer.app.storage

import android.content.Context
import androidx.ink.strokes.Stroke
import com.arcoviewer.app.ink.decodeLegacyV1AndroidStroke
import com.arcoviewer.app.ink.toArcoStroke
import com.arcoviewer.app.ink.toJetpackStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation

/**
 * Android adapter over [ArcoStrokeStore] bridging Jetpack Ink [Stroke] to portable v2 [ArcoStroke]
 * while remaining backward-compatible with legacy v1 Android `.arco` files.
 */
class StrokeStore(context: Context) {

    val core: ArcoStrokeStore = ArcoStrokeStore(
        filesDir = context.applicationContext.filesDir,
        legacyV1Decoder = ::decodeLegacyV1AndroidStroke,
    )

    suspend fun loadPageSymbols(documentId: String, pageIndex: Int): List<MusicSymbolAnnotation> =
        core.loadPageSymbols(documentId, pageIndex)

    suspend fun savePageSymbols(documentId: String, pageIndex: Int, symbols: List<MusicSymbolAnnotation>) =
        core.savePageSymbols(documentId, pageIndex, symbols)

    suspend fun loadAllPageSymbols(documentId: String): Map<Int, List<MusicSymbolAnnotation>> =
        core.loadAllPageSymbols(documentId)

    suspend fun loadAllPages(documentId: String): Map<Int, List<Stroke>> =
        core.loadAllPages(documentId).mapValues { (_, strokes) ->
            strokes.mapNotNull { runCatching { it.toJetpackStroke() }.getOrNull() }
        }

    suspend fun hasAnyLocalStrokes(documentId: String): Boolean =
        core.hasAnyLocalStrokes(documentId)

    suspend fun loadPage(documentId: String, pageIndex: Int): List<Stroke> =
        core.loadPage(documentId, pageIndex).mapNotNull { runCatching { it.toJetpackStroke() }.getOrNull() }

    suspend fun savePage(documentId: String, pageIndex: Int, strokes: List<Stroke>) =
        core.savePage(documentId, pageIndex, strokes.map { it.toArcoStroke() })
}
