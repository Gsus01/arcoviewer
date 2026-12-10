package com.arcoviewer.app.storage

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.min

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

    suspend fun loadPageSymbols(documentId: String, pageIndex: Int): List<MusicSymbolAnnotation> =
        withContext(Dispatchers.IO) {
            val file = symbolsFile(documentId, pageIndex)
            if (!file.exists() || file.length() == 0L) return@withContext emptyList()
            runCatching {
                json.decodeFromString<List<MusicSymbolAnnotation>>(file.readText(Charsets.UTF_8))
            }.getOrDefault(emptyList())
        }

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

    suspend fun hasAnyLocalStrokes(documentId: String): Boolean = withContext(Dispatchers.IO) {
        val dir = docDir(documentId)
        dir.listFiles { f ->
            f.isFile && f.name.startsWith("page_") &&
                (f.name.endsWith(".arco") || f.name.endsWith(".syms.json")) &&
                f.length() > 0L
        }?.isNotEmpty() == true
    }

    /**
     * Packs all page strokes (normalized to portable v2 binary format) and `.syms.json` files
     * into one compact binary blob for Google Drive `appDataFolder` backup.
     */
    suspend fun exportDocumentBundle(documentId: String): ByteArray = withContext(Dispatchers.IO) {
        val allPages = loadAllPages(documentId).toSortedMap()
        val allSymbols = loadAllPageSymbols(documentId).toSortedMap()

        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { out ->
            out.writeInt(BUNDLE_MAGIC)
            out.writeInt(BUNDLE_VERSION_V2)
            out.writeInt(allPages.size)
            for ((idx, strokes) in allPages) {
                val bytes = encodePageV2(strokes)
                out.writeInt(idx)
                out.writeInt(bytes.size)
                out.write(bytes)
            }
            out.writeInt(allSymbols.size)
            for ((idx, syms) in allSymbols) {
                val bytes = json.encodeToString(syms).toByteArray(Charsets.UTF_8)
                out.writeInt(idx)
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
        baos.toByteArray()
    }

    /**
     * Validates the entire bundle in memory before writing anything to disk.
     * Refuses to write unreadable legacy v1 pages when [legacyV1Decoder] is absent (Desktop),
     * preventing Desktop from silently dropping Android v1 strokes and overwriting Drive backups.
     */
    suspend fun importDocumentBundle(documentId: String, bundleBytes: ByteArray): Boolean = withContext(Dispatchers.IO) {
        if (bundleBytes.isEmpty()) return@withContext false
        runCatching {
            val parsedPages = mutableListOf<Pair<Int, ByteArray>>()
            val parsedSymbols = mutableListOf<Pair<Int, ByteArray>>()

            DataInputStream(ByteArrayInputStream(bundleBytes)).use { input ->
                val magic = input.readInt()
                val version = input.readInt()
                if (magic != BUNDLE_MAGIC || (version != BUNDLE_VERSION_V1 && version != BUNDLE_VERSION_V2)) {
                    return@use false
                }

                val pageCount = input.readInt()
                if (pageCount !in 0..MAX_PAGES_PER_BUNDLE) return@use false

                for (i in 0 until pageCount) {
                    val pageIndex = input.readInt()
                    val len = input.readInt()
                    if (pageIndex < 0 || len !in 1..min(MAX_PAGE_BLOB_BYTES, input.available())) {
                        return@use false
                    }
                    val bytes = ByteArray(len)
                    input.readFully(bytes)

                    val pageVersion = peekPageFormatVersion(bytes) ?: return@use false
                    val normalizedBytes = when (pageVersion) {
                        FORMAT_VERSION_V2 -> bytes
                        FORMAT_VERSION_V1 -> {
                            if (legacyV1Decoder == null) {
                                ArcoLog.w(
                                    "ArcoStrokeStore",
                                    "Skipping import of legacy v1 bundle for $documentId on Desktop: open and sync once on Android to upgrade to portable v2.",
                                )
                                return@use false
                            }
                            val decoded = decodePageBytes(bytes)
                            encodePageV2(decoded)
                        }
                        else -> return@use false
                    }
                    parsedPages.add(pageIndex to normalizedBytes)
                }

                if (version >= BUNDLE_VERSION_V2) {
                    val symPageCount = input.readInt()
                    if (symPageCount !in 0..MAX_PAGES_PER_BUNDLE) return@use false
                    for (i in 0 until symPageCount) {
                        val pageIndex = input.readInt()
                        val len = input.readInt()
                        if (pageIndex < 0 || len !in 1..min(MAX_SYMBOL_BLOB_BYTES, input.available())) {
                            return@use false
                        }
                        val bytes = ByteArray(len)
                        input.readFully(bytes)
                        parsedSymbols.add(pageIndex to bytes)
                    }
                }
                true
            }.also { valid ->
                if (valid) {
                    val dir = docDir(documentId).apply { mkdirs() }
                    for ((pageIndex, bytes) in parsedPages) {
                        AtomicFileIO.writeBytesAtomic(File(dir, "page_$pageIndex.arco"), bytes)
                    }
                    for ((pageIndex, bytes) in parsedSymbols) {
                        AtomicFileIO.writeBytesAtomic(File(dir, "page_$pageIndex.syms.json"), bytes)
                    }
                }
            }
        }.getOrDefault(false)
    }

    suspend fun loadPage(documentId: String, pageIndex: Int): List<ArcoStroke> = withContext(Dispatchers.IO) {
        val file = pageFile(documentId, pageIndex)
        if (!file.exists() || file.length() == 0L) return@withContext emptyList()
        runCatching {
            DataInputStream(FileInputStream(file).buffered()).use { input ->
                decodePageStream(input)
            }
        }.getOrDefault(emptyList())
    }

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

    private fun peekPageFormatVersion(bytes: ByteArray): Int? {
        if (bytes.size < 8) return null
        return runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                if (input.readInt() != MAGIC) null else input.readInt()
            }
        }.getOrNull()
    }

    private fun decodePageStream(input: DataInputStream): List<ArcoStroke> {
        val magic = input.readInt()
        val version = input.readInt()
        if (magic != MAGIC) return emptyList()

        return when (version) {
            FORMAT_VERSION_V2 -> {
                val count = input.readInt()
                if (count !in 0..MAX_STROKES_PER_PAGE) return emptyList()
                val strokes = ArrayList<ArcoStroke>(min(count, 1024))
                for (i in 0 until count) {
                    val familyCode = input.readInt()
                    val colorArgb = input.readInt()
                    val rawSize = input.readFloat()
                    val rawEpsilon = input.readFloat()
                    val ptCount = input.readInt()
                    if (ptCount !in 0..MAX_POINTS_PER_STROKE) return emptyList()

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
                val decoder = legacyV1Decoder ?: return emptyList()
                val count = input.readInt()
                if (count !in 0..MAX_STROKES_PER_PAGE) return emptyList()
                val strokes = ArrayList<ArcoStroke>(min(count, 1024))
                for (i in 0 until count) {
                    val familyCode = input.readInt()
                    val colorArgb = input.readInt()
                    val size = input.readFloat()
                    val epsilon = input.readFloat()
                    val byteLen = input.readInt()
                    if (byteLen !in 1..MAX_V1_STROKE_BYTES) return emptyList()
                    val bytes = ByteArray(byteLen)
                    input.readFully(bytes)
                    decoder(familyCode, colorArgb, size, epsilon, bytes)?.let { strokes.add(it) }
                }
                strokes
            }
            else -> emptyList()
        }
    }

    companion object {
        const val MAGIC = 0x4152434F // "ARCO"
        const val BUNDLE_MAGIC = 0x41524342 // "ARCB"
        const val FORMAT_VERSION_V1 = 1
        const val FORMAT_VERSION_V2 = 2
        const val BUNDLE_VERSION_V1 = 1
        const val BUNDLE_VERSION_V2 = 2
        private const val MAX_PAGES_PER_BUNDLE = 2000
        private const val MAX_PAGE_BLOB_BYTES = 10_000_000
        private const val MAX_SYMBOL_BLOB_BYTES = 5_000_000
        private const val MAX_STROKES_PER_PAGE = 10_000
        private const val MAX_POINTS_PER_STROKE = 200_000
        private const val MAX_V1_STROKE_BYTES = 5_000_000
    }
}
