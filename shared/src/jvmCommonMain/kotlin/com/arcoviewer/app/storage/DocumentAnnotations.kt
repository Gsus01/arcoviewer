package com.arcoviewer.app.storage

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.music.MusicSymbolAnnotation
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Everything drawn on one score, mergeable with any other copy of the same score without losing ink.
 *
 * Each annotation has a stable id and a counter that goes up every time it is drawn or erased, so an
 * odd counter means "on the page" and an even one "erased". Merging keeps the highest counter, which
 * gives the same result in any order and never mistakes "this copy has not seen it yet" for "erased".
 */
data class DocumentAnnotations(
    val strokes: Map<Int, List<ArcoStroke>> = emptyMap(),
    val symbols: Map<Int, List<MusicSymbolAnnotation>> = emptyMap(),
    /** Only counters above 1 are stored; an annotation drawn once and never erased needs no entry. */
    val counters: Map<String, Int> = emptyMap(),
) {
    /** Counter of every annotation this copy knows about. What is actually on the pages wins over [counters]. */
    fun versions(): Map<String, Int> {
        val present = strokes.flatMapTo(HashSet()) { (page, list) -> list.map { strokeId(page, it) } }
        symbols.flatMapTo(present) { (page, list) -> list.map { symbolId(page, it) } }
        val result = HashMap<String, Int>()
        for (id in counters.keys + present) result[id] = nextCounter(counters[id] ?: 0, present = id in present)
        return result
    }

    fun mergedWith(other: DocumentAnnotations): DocumentAnnotations {
        val versions = HashMap(versions())
        for ((id, n) in other.versions()) versions[id] = maxOf(n, versions[id] ?: 0)

        fun <T> union(a: Map<Int, List<T>>, b: Map<Int, List<T>>, idOf: (Int, T) -> String): Map<Int, List<T>> =
            (a.keys + b.keys).associateWith { page ->
                (a[page].orEmpty() + b[page].orEmpty())
                    .distinctBy { idOf(page, it) }
                    .filter { versions.getValue(idOf(page, it)) % 2 == 1 }
            }.filterValues { it.isNotEmpty() }

        return DocumentAnnotations(
            strokes = union(strokes, other.strokes, ::strokeId),
            symbols = union(symbols, other.symbols, ::symbolId),
            counters = versions.filterValues { it > 1 },
        )
    }

    companion object {
        /** Smallest counter not below [current] whose parity matches [present]. */
        fun nextCounter(current: Int, present: Boolean): Int =
            if ((current % 2 == 1) == present) current else current + 1

        /** Derived from the ink itself, so it survives every file format and needs no extra bookkeeping. */
        fun strokeId(pageIndex: Int, stroke: ArcoStroke): String {
            val buffer = ByteBuffer.allocate(16 + stroke.points.size * 8)
                .putInt(pageIndex)
                .putInt(stroke.familyCode)
                .putInt(stroke.colorArgb)
                .putFloat(stroke.size)
            stroke.points.forEach { buffer.putFloat(it.x).putFloat(it.y) }
            return MessageDigest.getInstance("SHA-256").digest(buffer.array())
                .take(8).joinToString("") { "%02x".format(it) }
        }

        fun symbolId(pageIndex: Int, symbol: MusicSymbolAnnotation): String = "$pageIndex:${symbol.id}"
    }
}
