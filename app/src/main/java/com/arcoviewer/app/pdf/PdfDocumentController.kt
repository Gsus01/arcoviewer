package com.arcoviewer.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.security.MessageDigest

data class RenderedPage(
    val pageIndex: Int,
    val bitmap: Bitmap,
    val cropRect: CropRect,
)

class PdfDocumentController private constructor(
    val documentId: String,
    val title: String,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
) : Closeable {

    val pageCount: Int = renderer.pageCount

    private val renderMutex = Mutex()
    private val cache = LruCache<Int, RenderedPage>(3)
    private val cropCache = mutableMapOf<Int, CropRect>()

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): RenderedPage? {
        if (pageIndex !in 0 until pageCount) return null
        val safeWidth = targetWidthPx.coerceIn(600, 2400)
        cache.get(pageIndex)?.let { cached ->
            if (cached.bitmap.width == safeWidth) return cached
        }

        return withContext(Dispatchers.IO) {
            renderMutex.withLock {
                cache.get(pageIndex)?.let { cached ->
                    if (cached.bitmap.width == safeWidth) return@withLock cached
                }
                renderer.openPage(pageIndex).use { page ->
                    val aspect = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                    val targetHeight = (safeWidth * aspect).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(safeWidth, targetHeight, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                    val crop = cropCache.getOrPut(pageIndex) {
                        MarginCropper.computeCropRect(bitmap)
                    }
                    RenderedPage(pageIndex, bitmap, crop).also {
                        cache.put(pageIndex, it)
                    }
                }
            }
        }
    }

    override fun close() {
        cache.evictAll()
        try {
            renderer.close()
        } catch (_: Exception) {
        }
        try {
            pfd.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        fun openUri(context: Context, uri: Uri): PdfDocumentController {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: error("No se pudo abrir el PDF seleccionado")
            val renderer = PdfRenderer(pfd)
            val title = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "Partitura"
            val docId = sha256Short(uri.toString())
            return PdfDocumentController(docId, title, pfd, renderer)
        }

        fun openFile(file: File, title: String = file.nameWithoutExtension): PdfDocumentController {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            val docId = sha256Short(file.absolutePath)
            return PdfDocumentController(docId, title, pfd, renderer)
        }

        private fun queryDisplayName(context: Context, uri: Uri): String? {
            return runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
        }

        private fun sha256Short(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
