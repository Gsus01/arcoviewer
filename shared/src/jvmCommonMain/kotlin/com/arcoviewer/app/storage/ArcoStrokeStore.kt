package com.arcoviewer.app.storage

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.min

/** What [ArcoStrokeStore.mergeDocument] found out about the two copies. */
data class MergeOutcome(
    /** The copy on this device gained or lost annotations. */
    val localChanged: Boolean,
    /** The other copy is missing something this device has. */
    val remoteBehind: Boolean,
)

/** The bundle comes from a newer app version; overwriting it would destroy what we cannot read. */
class NewerAnnotationFormatException :
    Exception("Estas anotaciones se guardaron con una versión más nueva de ArcoViewer. Actualiza la app.")

/**
 * Portable per-page stroke & musical-symbol store shared by Android and Desktop.
 *
 * Writes portable binary format v2 (`ARCO` v2) containing canonical (x, y, pressure, time) points
 * so annotations and Drive `appDataFolder` bundles round-trip seamlessly across Android & Desktop.
 * Still reads legacy Android v1 (`androidx.ink.storage`) files when [legacyV1Decoder] is supplied.
 */
class ArcoStrokeStore(
    private val filesDir: File,
    private val legacyV1Decoder: ((familyCode: Int, colorArgb: Int, size: Float, epsilon: Float, bytes: ByteArray) -> ArcoStroke?)? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun docDir(documentId: String): File = File(filesDir, "annotations/$documentId")

    private fun pageFile(documentId: String, pageIndex: Int): File =
        File(docDir(documentId), "page_$pageIndex.arco")

    private fun symbolsFile(documentId: String, pageIndex: Int): File =
        File(docDir(documentId), "page_$pageIndex.syms.json")

    private fun countersFile(documentId: String): File = File(docDir(documentId), "counters.json")

    // Keyed by path so the viewer and the background upload worker share it across store instances.
    private suspend fun <T> locked(documentId: String, block: suspend () -> T): T =
        documentLocks.computeIfAbsent(docDir(documentId).absolutePath) { Mutex() }.withLock { block() }

    /** Moves a file we cannot read out of the way instead of letting the next save overwrite it. */
    private fun quarantine(file: File, err: Throwable) {
        ArcoLog.e("ArcoStrokeStore", "Unreadable annotations kept aside: ${file.name}", err)
        file.renameTo(File(file.parentFile, "unreadable_${System.currentTimeMillis()}_${file.name}"))
    }

    suspend fun loadDocument(documentId: String): DocumentAnnotations = locked(documentId) { readDocument(documentId) }

    private suspend fun readDocument(documentId: String) = DocumentAnnotations(
        strokes = loadAllPages(documentId),
        symbols = loadAllPageSymbols(documentId),
        counters = readCounters(documentId),
    )

    private suspend fun readCounters(documentId: String): Map<String, Int> = withContext(Dispatchers.IO) {
        val file = countersFile(documentId)
        if (!file.exists()) return@withContext emptyMap()
        runCatching { json.decodeFromString<Map<String, Int>>(file.readText(Charsets.UTF_8)) }
            .onFailure { quarantine(file, it) }
            .getOrDefault(emptyMap())
    }

    private suspend fun writeCounters(documentId: String, counters: Map<String, Int>) = withContext(Dispatchers.IO) {
        AtomicFileIO.writeBytesAtomic(countersFile(documentId), json.encodeToString(counters).toByteArray(Charsets.UTF_8))
    }

    /**
     * Applies one user action to whatever is on disk right now. Taking only the difference, never the
     * whole page, means a screen that has not caught up with a merge cannot wipe what the merge added.
     */
    suspend fun applyEdit(
        documentId: String,
        pageIndex: Int,
        removedStrokes: List<ArcoStroke> = emptyList(),
        addedStrokes: List<ArcoStroke> = emptyList(),
        removedSymbols: List<MusicSymbolAnnotation> = emptyList(),
        addedSymbols: List<MusicSymbolAnnotation> = emptyList(),
    ) = locked(documentId) {
        val strokes = loadPage(documentId, pageIndex).associateByTo(LinkedHashMap()) {
            DocumentAnnotations.strokeId(pageIndex, it)
        }
        val symbols = loadPageSymbols(documentId, pageIndex).associateByTo(LinkedHashMap()) {
            DocumentAnnotations.symbolId(pageIndex, it)
        }
        val before = readCounters(documentId)
        val counters = before.toMutableMap()

        fun <T> edit(onPage: LinkedHashMap<String, T>, removed: List<T>, added: List<T>, idOf: (Int, T) -> String) {
            fun bump(id: String, present: Boolean) {
                val current = counters[id] ?: if (id in onPage) 1 else 0
                val next = DocumentAnnotations.nextCounter(current, present)
                if (next > 1) counters[id] = next
            }
            for (item in removed) idOf(pageIndex, item).let { bump(it, present = false); onPage.remove(it) }
            for (item in added) idOf(pageIndex, item).let { bump(it, present = true); onPage[it] = item }
        }
        edit(strokes, removedStrokes, addedStrokes, DocumentAnnotations::strokeId)
        edit(symbols, removedSymbols, addedSymbols, DocumentAnnotations::symbolId)

        if (counters != before) writeCounters(documentId, counters)
        if (removedStrokes.isNotEmpty() || addedStrokes.isNotEmpty()) {
            savePage(documentId, pageIndex, strokes.values.toList())
        }
        if (removedSymbols.isNotEmpty() || addedSymbols.isNotEmpty()) {
            savePageSymbols(documentId, pageIndex, symbols.values.toList())
        }
    }

    /** Folds another copy of the score into the one on disk. */
    suspend fun mergeDocument(documentId: String, remote: DocumentAnnotations): MergeOutcome = locked(documentId) {
        val local = readDocument(documentId)
        val merged = local.mergedWith(remote)
        if (merged.counters != local.counters) writeCounters(documentId, merged.counters)
        for (page in local.strokes.keys + merged.strokes.keys) {
            val next = merged.strokes[page].orEmpty()
            if (next != local.strokes[page].orEmpty()) savePage(documentId, page, next)
        }
        for (page in local.symbols.keys + merged.symbols.keys) {
            val next = merged.symbols[page].orEmpty()
            if (next != local.symbols[page].orEmpty()) savePageSymbols(documentId, page, next)
        }
        val versions = merged.versions()
        MergeOutcome(
            localChanged = versions != local.versions(),
            remoteBehind = versions != remote.versions(),
        )
    }

    suspend fun loadPageSymbols(documentId: String, pageIndex: Int): List<MusicSymbolAnnotation> =
        withContext(Dispatchers.IO) {
            val file = symbolsFile(documentId, pageIndex)
            if (!file.exists() || file.length() == 0L) return@withContext emptyList()
            runCatching {
                json.decodeFromString<List<MusicSymbolAnnotation>>(file.readText(Charsets.UTF_8))
            }.onFailure { quarantine(file, it) }.getOrDefault(emptyList())
        }

    /** Replaces the whole page without tracking erasures; user edits go through [applyEdit]. */
    suspend fun savePageSymbols(
        documentId: String,
        pageIndex: Int,
        symbols: List<MusicSymbolAnnotation>,
    ) = withContext(Dispatchers.IO) {
        val target = symbolsFile(documentId, pageIndex)
        if (symbols.isEmpty()) {
            if (target.exists()) target.delete()
            return@withContext
        }
        AtomicFileIO.writeBytesAtomic(target, json.encodeToString(symbols).toByteArray(Charsets.UTF_8))
    }

    suspend fun loadAllPageSymbols(documentId: String): Map<Int, List<MusicSymbolAnnotation>> =
        withContext(Dispatchers.IO) {
            val dir = docDir(documentId)
            val files = dir.listFiles { f -> f.isFile && f.name.startsWith("page_") && f.name.endsWith(".syms.json") }
                ?: return@withContext emptyMap()
            val result = mutableMapOf<Int, List<MusicSymbolAnnotation>>()
            for (file in files) {
                val idx = file.name.removePrefix("page_").removeSuffix(".syms.json").toIntOrNull() ?: continue
                if (idx < 0) continue
                val syms = loadPageSymbols(documentId, idx)
                if (syms.isNotEmpty()) {
                    result[idx] = syms
                }
            }
            result
        }

    suspend fun loadAllPages(documentId: String): Map<Int, List<ArcoStroke>> = withContext(Dispatchers.IO) {
        val dir = docDir(documentId)
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("page_") && f.name.endsWith(".arco") }
            ?: return@withContext emptyMap()
        val result = mutableMapOf<Int, List<ArcoStroke>>()
        for (file in files) {
            val idx = file.name.removePrefix("page_").removeSuffix(".arco").toIntOrNull() ?: continue
            if (idx < 0) continue
            val strokes = loadPage(documentId, idx)
            if (strokes.isNotEmpty()) {
                result[idx] = strokes
            }
        }
        result
    }

    /** Packs a whole score into the compact binary blob embedded in Drive PDFs and private backups. */
    fun encodeBundle(document: DocumentAnnotations): ByteArray {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            fun writeBlob(bytes: ByteArray) {
                out.writeInt(bytes.size)
                out.write(bytes)
            }
            out.writeInt(BUNDLE_MAGIC)
            out.writeInt(BUNDLE_VERSION_V3)
            out.writeInt(document.strokes.size)
            for ((idx, strokes) in document.strokes.toSortedMap()) {
                out.writeInt(idx)
                writeBlob(encodePageV2(strokes))
            }
            out.writeInt(document.symbols.size)
            for ((idx, syms) in document.symbols.toSortedMap()) {
                out.writeInt(idx)
                writeBlob(json.encodeToString(syms).toByteArray(Charsets.UTF_8))
            }
            writeBlob(json.encodeToString(document.counters).toByteArray(Charsets.UTF_8))
        }
        return baos.toByteArray()
    }

    /**
     * Reads any bundle version, or returns null when it is damaged or holds legacy v1 pages that
     * only Android can decode ([legacyV1Decoder]).
     */
    fun decodeBundle(bundleBytes: ByteArray): DocumentAnnotations? = try {
        DataInputStream(ByteArrayInputStream(bundleBytes)).use { input ->
            fun readBlob(maxBytes: Int): ByteArray {
                val len = input.readInt()
                require(len in 1..min(maxBytes, input.available())) { "Bad blob length $len" }
                return ByteArray(len).also(input::readFully)
            }
            fun <T> readPages(decode: () -> T): Map<Int, T> {
                val count = input.readInt()
                require(count in 0..MAX_PAGES_PER_BUNDLE) { "Bad page count $count" }
                return (0 until count).associate {
                    val page = input.readInt()
                    require(page >= 0) { "Bad page index $page" }
                    page to decode()
                }
            }

            require(input.readInt() == BUNDLE_MAGIC) { "Not an ArcoViewer bundle" }
            val version = input.readInt()
            if (version > BUNDLE_VERSION_V3) throw NewerAnnotationFormatException()
            require(version >= BUNDLE_VERSION_V1) { "Bad bundle version $version" }

            val strokes = readPages {
                DataInputStream(ByteArrayInputStream(readBlob(MAX_PAGE_BLOB_BYTES))).use(::decodePageStream)
            }
            val symbols = if (version >= BUNDLE_VERSION_V2) {
                readPages {
                    json.decodeFromString<List<MusicSymbolAnnotation>>(readBlob(MAX_SYMBOL_BLOB_BYTES).toString(Charsets.UTF_8))
                }
            } else {
                emptyMap()
            }
            val counters = if (version >= BUNDLE_VERSION_V3) {
                json.decodeFromString<Map<String, Int>>(readBlob(MAX_SYMBOL_BLOB_BYTES).toString(Charsets.UTF_8))
            } else {
                emptyMap()
            }
            DocumentAnnotations(
                strokes = strokes.filterValues { it.isNotEmpty() },
                symbols = symbols.filterValues { it.isNotEmpty() },
                counters = counters,
            )
        }
    } catch (newer: NewerAnnotationFormatException) {
        throw newer
    } catch (err: Exception) {
        ArcoLog.w("ArcoStrokeStore", "Unreadable annotation bundle: ${err.message}")
        null
    }

    suspend fun loadPage(documentId: String, pageIndex: Int): List<ArcoStroke> = withContext(Dispatchers.IO) {
        val file = pageFile(documentId, pageIndex)
        if (!file.exists() || file.length() == 0L) return@withContext emptyList()
        runCatching {
            DataInputStream(FileInputStream(file).buffered()).use { input ->
                decodePageStream(input)
            }
        }.onFailure { quarantine(file, it) }.getOrDefault(emptyList())
    }

    /** Replaces the whole page without tracking erasures; user edits go through [applyEdit]. */
    suspend fun savePage(documentId: String, pageIndex: Int, strokes: List<ArcoStroke>) = withContext(Dispatchers.IO) {
        val target = pageFile(documentId, pageIndex)
        if (strokes.isEmpty()) {
            if (target.exists()) target.delete()
            return@withContext
        }
        AtomicFileIO.writeBytesAtomic(target, encodePageV2(strokes))
    }

    fun encodePageV2(strokes: List<ArcoStroke>): ByteArray {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(FORMAT_VERSION_V2)
            out.writeInt(strokes.size)
            for (stroke in strokes) {
                out.writeInt(stroke.familyCode)
                out.writeInt(stroke.colorArgb)
                out.writeFloat(stroke.size)
                out.writeFloat(stroke.epsilon)
                out.writeInt(stroke.points.size)
                for (pt in stroke.points) {
                    out.writeFloat(pt.x)
                    out.writeFloat(pt.y)
                    out.writeFloat(pt.pressure)
                    out.writeLong(pt.elapsedTimeMillis)
                }
            }
        }
        return baos.toByteArray()
    }

    fun decodePageBytes(bytes: ByteArray): List<ArcoStroke> =
        runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { decodePageStream(it) }
        }.getOrDefault(emptyList())

    private fun decodePageStream(input: DataInputStream): List<ArcoStroke> {
        val magic = input.readInt()
        val version = input.readInt()
        require(magic == MAGIC) { "Not an ArcoViewer page" }

        return when (version) {
            FORMAT_VERSION_V2 -> {
                val count = input.readInt()
                require(count in 0..MAX_STROKES_PER_PAGE) { "Bad stroke count $count" }
                val strokes = ArrayList<ArcoStroke>(min(count, 1024))
                for (i in 0 until count) {
                    val familyCode = input.readInt()
                    val colorArgb = input.readInt()
                    val rawSize = input.readFloat()
                    val rawEpsilon = input.readFloat()
                    val ptCount = input.readInt()
                    require(ptCount in 0..MAX_POINTS_PER_STROKE) { "Bad point count $ptCount" }

                    val points = ArrayList<ArcoStrokePoint>(min(ptCount, 1024))
                    var allValid = rawSize.isFinite() && rawSize > 0f && rawEpsilon.isFinite()
                    for (j in 0 until ptCount) {
                        val x = input.readFloat()
                        val y = input.readFloat()
                        val rawPressure = input.readFloat()
                        val t = input.readLong()
                        if (!x.isFinite() || !y.isFinite()) {
                            allValid = false
                        } else if (allValid) {
                            val pressure = if (rawPressure.isFinite()) rawPressure.coerceIn(0f, 1f) else 0.5f
                            points.add(ArcoStrokePoint(x, y, pressure, t.coerceAtLeast(0L)))
                        }
                    }
                    if (allValid && points.isNotEmpty()) {
                        val epsilon = rawEpsilon.coerceAtLeast(0.05f)
                        val normalizedFamily = if (familyCode == InkToolState.FAMILY_HIGHLIGHTER) {
                            InkToolState.FAMILY_HIGHLIGHTER
                        } else {
                            InkToolState.FAMILY_PEN
                        }
                        strokes.add(ArcoStroke(normalizedFamily, colorArgb, rawSize, epsilon, points))
                    }
                }
                strokes
            }
            FORMAT_VERSION_V1 -> {
                val decoder = requireNotNull(legacyV1Decoder) { "Legacy v1 page: open it once on Android to upgrade it" }
                val count = input.readInt()
                require(count in 0..MAX_STROKES_PER_PAGE) { "Bad stroke count $count" }
                val strokes = ArrayList<ArcoStroke>(min(count, 1024))
                for (i in 0 until count) {
                    val familyCode = input.readInt()
                    val colorArgb = input.readInt()
                    val size = input.readFloat()
                    val epsilon = input.readFloat()
                    val byteLen = input.readInt()
                    require(byteLen in 1..MAX_V1_STROKE_BYTES) { "Bad stroke length $byteLen" }
                    val bytes = ByteArray(byteLen)
                    input.readFully(bytes)
                    decoder(familyCode, colorArgb, size, epsilon, bytes)?.let { strokes.add(it) }
                }
                strokes
            }
            else -> error("Unsupported page version $version")
        }
    }

    companion object {
        const val MAGIC = 0x4152434F // "ARCO"
        const val BUNDLE_MAGIC = 0x41524342 // "ARCB"
        const val FORMAT_VERSION_V1 = 1
        const val FORMAT_VERSION_V2 = 2
        const val BUNDLE_VERSION_V1 = 1
        const val BUNDLE_VERSION_V2 = 2
        const val BUNDLE_VERSION_V3 = 3
        private val documentLocks = ConcurrentHashMap<String, Mutex>()
        private const val MAX_PAGES_PER_BUNDLE = 2000
        private const val MAX_PAGE_BLOB_BYTES = 10_000_000
        private const val MAX_SYMBOL_BLOB_BYTES = 5_000_000
        private const val MAX_STROKES_PER_PAGE = 10_000
        private const val MAX_POINTS_PER_STROKE = 200_000
        private const val MAX_V1_STROKE_BYTES = 5_000_000
    }
}
