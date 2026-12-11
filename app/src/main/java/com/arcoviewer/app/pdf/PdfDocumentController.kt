package com.arcoviewer.app.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class RenderedPage(
    val pageIndex: Int,
    val bitmap: Bitmap,
    val cropRect: CropRect,
)

/**
 * Thread-safe wrapper around Android's native PdfRenderer.
 * Serializes every native PdfRenderer openPage/render/close operation under [nativeLock]
 * and defers native teardown off the main thread so switching scores mid-render can never
 * trigger native PDFium SIGSEGV or `IllegalStateException: Document already closed`.
 */
class PdfDocumentController private constructor(
    val documentId: String,
    val title: String,
    private val pfd: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    val pageDimensions: List<PageDimensions>,
) : Closeable {

    val pageCount: Int = pageDimensions.size

    private val nativeLock = Any()
    private val closed = AtomicBoolean(false)
    private val cache = LruCache<Int, RenderedPage>(24)
    private val cropCache = mutableMapOf<Int, CropRect>()

    fun getCachedPage(pageIndex: Int): RenderedPage? = synchronized(nativeLock) {
        if (closed.get()) null else cache.get(pageIndex)
    }

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): RenderedPage? {
        if (closed.get() || pageIndex !in 0 until pageCount) return null
        val safeWidth = targetWidthPx.coerceIn(600, 2200)

        synchronized(nativeLock) {
            if (closed.get()) return null
            cache.get(pageIndex)?.let { cached ->
                if (cached.bitmap.width == safeWidth && !cached.bitmap.isRecycled) return cached
            }
        }

        return withContext(Dispatchers.IO) {
            if (closed.get()) return@withContext null
            synchronized(nativeLock) {
                if (closed.get()) return@synchronized null
                cache.get(pageIndex)?.let { cached ->
                    if (cached.bitmap.width == safeWidth && !cached.bitmap.isRecycled) return@synchronized cached
                }

                try {
                    renderer.openPage(pageIndex).use { page ->
                        val aspect = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                        val targetHeight = (safeWidth * aspect).toInt().coerceIn(1, 4400)
                        val bitmap = Bitmap.createBitmap(safeWidth, targetHeight, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bitmap)
                        canvas.drawColor(Color.WHITE)

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                            var flags = RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
                                RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS
                            if (Build.VERSION.SDK_INT >= 36) {
                                flags = flags or RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS or
                                    RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS
                            }
                            val params = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                                .setRenderFlags(flags)
                                .build()
                            page.render(bitmap, null, null, params)
                        } else {
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }

                        val crop = cropCache.getOrPut(pageIndex) {
                            MarginCropper.computeCropRect(bitmap)
                        }
                        RenderedPage(pageIndex, bitmap, crop).also {
                            if (!closed.get()) {
                                cache.put(pageIndex, it)
                            }
                        }
                    }
                } catch (err: OutOfMemoryError) {
                    Log.e(TAG, "OOM rendering PDF page $pageIndex of $documentId", err)
                    cache.evictAll()
                    null
                } catch (err: Throwable) {
                    Log.w(TAG, "Failed rendering PDF page $pageIndex of $documentId: ${err.message}")
                    null
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // Defer native PdfRenderer/PFD close onto a background thread under [nativeLock]
        // so it cleanly waits for any in-flight page.render() without blocking the UI thread.
        closeExecutor.execute {
            synchronized(nativeLock) {
                cache.evictAll()
                cropCache.clear()
                try {
                    renderer.close()
                } catch (_: Throwable) {
                }
                try {
                    pfd.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    companion object {
        private const val TAG = "ArcoPdf"
        private val closeExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "ArcoPdfCloser").apply { isDaemon = true }
        }

        private fun safeClose(closeable: AutoCloseable?) {
            try {
                closeable?.close()
            } catch (_: Throwable) {
            }
        }

        fun openUri(context: Context, uri: Uri): PdfDocumentController {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: error("No se pudo abrir el PDF seleccionado")
            val renderer = try {
                PdfRenderer(pfd)
            } catch (t: Throwable) {
                safeClose(pfd)
                throw t
            }
            val dims = try {
                readAllPageDimensions(renderer)
            } catch (t: Throwable) {
                safeClose(renderer)
                safeClose(pfd)
                throw t
            }
            val title = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "Partitura"
            val docId = sha256Short(uri.toString())
            return PdfDocumentController(docId, title, pfd, renderer, dims)
        }

        fun openFile(
            file: File,
            title: String = file.nameWithoutExtension,
            documentId: String = sha256Short(file.absolutePath),
        ): PdfDocumentController {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = try {
                PdfRenderer(pfd)
            } catch (t: Throwable) {
                safeClose(pfd)
                throw t
            }
            val dims = try {
                readAllPageDimensions(renderer)
            } catch (t: Throwable) {
                safeClose(renderer)
                safeClose(pfd)
                throw t
            }
            return PdfDocumentController(documentId, title, pfd, renderer, dims)
        }

        private fun readAllPageDimensions(renderer: PdfRenderer): List<PageDimensions> {
            val list = ArrayList<PageDimensions>(renderer.pageCount)
            for (i in 0 until renderer.pageCount) {
                renderer.openPage(i).use { p ->
                    list.add(PageDimensions(p.width, p.height))
                }
            }
            return list
        }

        private fun queryDisplayName(context: Context, uri: Uri): String? {
            return runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull()
        }

        private fun sha256Short(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
