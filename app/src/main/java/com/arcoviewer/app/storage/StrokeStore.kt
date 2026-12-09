package com.arcoviewer.app.storage

import android.content.Context
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.storage.decode
import androidx.ink.storage.encode
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInputBatch
import com.arcoviewer.app.ink.InkToolState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Persists per-page Ink strokes locally in canonical page coordinates using atomic writes.
 * shortcut: binary file per page; will migrate to Room metadata + Drive sync in Phase 2/3.
 */
class StrokeStore(private val context: Context) {

    private fun pageFile(documentId: String, pageIndex: Int): File {
        val dir = File(context.filesDir, "annotations/$documentId")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "page_$pageIndex.arco")
    }

    suspend fun loadPage(documentId: String, pageIndex: Int): List<Stroke> = withContext(Dispatchers.IO) {
        val file = pageFile(documentId, pageIndex)
        if (!file.exists() || file.length() == 0L) return@withContext emptyList()

        runCatching {
            DataInputStream(FileInputStream(file).buffered()).use { input ->
                val magic = input.readInt()
                val version = input.readInt()
                if (magic != MAGIC || version != FORMAT_VERSION) return@use emptyList()

                val count = input.readInt().coerceIn(0, 10_000)
                val strokes = ArrayList<Stroke>(count)
                for (i in 0 until count) {
                    val familyCode = input.readInt()
                    val colorArgb = input.readInt()
                    val size = input.readFloat()
                    val epsilon = input.readFloat()
                    val byteLen = input.readInt()
                    if (byteLen <= 0 || byteLen > 5_000_000) continue
                    val bytes = ByteArray(byteLen)
                    input.readFully(bytes)

                    val family = if (familyCode == InkToolState.FAMILY_HIGHLIGHTER) {
                        StockBrushes.highlighter()
                    } else {
                        StockBrushes.pressurePen()
                    }
                    val brush = Brush.createWithColorIntArgb(
                        family = family,
                        colorIntArgb = colorArgb,
                        size = size,
                        epsilon = epsilon,
                    )
                    val batch = StrokeInputBatch.decode(ByteArrayInputStream(bytes))
                    strokes.add(Stroke(brush, batch))
                }
                strokes
            }
        }.getOrDefault(emptyList())
    }

    suspend fun savePage(documentId: String, pageIndex: Int, strokes: List<Stroke>) = withContext(Dispatchers.IO) {
        val target = pageFile(documentId, pageIndex)
        if (strokes.isEmpty()) {
            if (target.exists()) target.delete()
            return@withContext
        }

        val tmp = File(target.parentFile, "${target.name}.tmp")
        DataOutputStream(FileOutputStream(tmp).buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(FORMAT_VERSION)
            out.writeInt(strokes.size)
            for (stroke in strokes) {
                val isHighlighter = stroke.brush.family == StockBrushes.highlighter()
                out.writeInt(if (isHighlighter) InkToolState.FAMILY_HIGHLIGHTER else InkToolState.FAMILY_PEN)
                out.writeInt(stroke.brush.colorIntArgb)
                out.writeFloat(stroke.brush.size)
                out.writeFloat(stroke.brush.epsilon)

                val baos = ByteArrayOutputStream()
                stroke.inputs.encode(baos)
                val bytes = baos.toByteArray()
                out.writeInt(bytes.size)
                out.write(bytes)
            }
        }
        if (target.exists()) target.delete()
        tmp.renameTo(target)
    }

    companion object {
        private const val MAGIC = 0x4152434F // "ARCO"
        private const val FORMAT_VERSION = 1
    }
}
