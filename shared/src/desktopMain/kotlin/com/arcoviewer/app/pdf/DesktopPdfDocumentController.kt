package com.arcoviewer.app.pdf

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

data class DesktopRenderedPage(
    val pageIndex: Int,
    val image: ImageBitmap,
    val widthPx: Int,
    val heightPx: Int,
    val requestedWidthPx: Int,
    val cropRect: CropRect,
)

fun MarginCropper.computeCropRect(
    image: BufferedImage,
    paddingFraction: Float = 0.02f,
    sampleStep: Int = 4,
): CropRect {
    val w = image.width
    val h = image.height
    if (w <= 0 || h <= 0) return CropRect.FULL
    val step = sampleStep.coerceAtLeast(1)
    val row = IntArray(w)
    var cachedY = -1
    return computeCropRect(
        width = w,
        height = h,
        paddingFraction = paddingFraction,
        sampleStep = step,
    ) { x, y ->
        if (y != cachedY) {
            image.getRGB(0, y, w, 1, row, 0, w)
            cachedY = y
        }
        isDarkArgbPixel(row[x])
    }
}

/**
 * Thread-safe Desktop PDF controller powered by Apache PDFBox 3.
 * Loads PDF bytes into a memory buffer so Windows never holds a file handle lock on cached PDFs
 * while Drive sync or external tools update them.
 */
class DesktopPdfDocumentController private constructor(
    val documentId: String,
    val title: String,
    private val document: PDDocument,
    val pageDimensions: List<PageDimensions>,
    private val exactVisualWidthsPt: FloatArray,
    private val exactVisualHeightsPt: FloatArray,
) : Closeable {

    val pageCount: Int = pageDimensions.size

    private val pdfLock = Any()
    private val closed = AtomicBoolean(false)
    private val renderer = PDFRenderer(document).apply {
        isSubsamplingAllowed = true
    }
    private val cache = object : LinkedHashMap<Int, DesktopRenderedPage>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, DesktopRenderedPage>?): Boolean =
            size > MAX_CACHED_PAGES
    }
    private val cropCache = mutableMapOf<Int, CropRect>()

    fun getCachedPage(pageIndex: Int): DesktopRenderedPage? = synchronized(pdfLock) {
        if (closed.get()) null else cache[pageIndex]
    }

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): DesktopRenderedPage? {
        if (closed.get() || pageIndex !in 0 until pageCount) return null
        val safeWidth = targetWidthPx.coerceIn(600, 2400)

        synchronized(pdfLock) {
            if (closed.get()) return null
            cache[pageIndex]?.let { cached ->
                if (cached.requestedWidthPx == safeWidth) return cached
            }
        }

        return withContext(Dispatchers.IO) {
            if (closed.get()) return@withContext null
            synchronized(pdfLock) {
                if (closed.get()) return@synchronized null
                cache[pageIndex]?.let { cached ->
                    if (cached.requestedWidthPx == safeWidth) return@synchronized cached
                }
                try {
                    val visW = exactVisualWidthsPt[pageIndex].coerceAtLeast(1f)
                    val visH = exactVisualHeightsPt[pageIndex].coerceAtLeast(1f)
                    val rawScale = safeWidth.toFloat() / visW
                    val maxScaleByHeight = MAX_RENDER_HEIGHT_PX.toFloat() / visH
                    val scale = minOf(rawScale, maxScaleByHeight).coerceAtLeast(0.1f)
                    val rendered: BufferedImage = renderer.renderImage(pageIndex, scale, ImageType.RGB)
                    val crop = cropCache.getOrPut(pageIndex) {
                        MarginCropper.computeCropRect(rendered)
                    }
                    val bitmap = rendered.toComposeImageBitmap()
                    DesktopRenderedPage(
                        pageIndex = pageIndex,
                        image = bitmap,
                        widthPx = rendered.width,
                        heightPx = rendered.height,
                        requestedWidthPx = safeWidth,
                        cropRect = crop,
                    ).also {
                        if (!closed.get()) {
                            cache[pageIndex] = it
                        }
                    }
                } catch (oom: OutOfMemoryError) {
                    ArcoLog.e(TAG, "OOM rendering PDF page $pageIndex of $documentId", oom)
                    cache.clear()
                    null
                } catch (err: Throwable) {
                    ArcoLog.w(TAG, "Failed rendering PDF page $pageIndex of $documentId: ${err.message}")
                    null
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        closeExecutor.execute {
            synchronized(pdfLock) {
                cache.clear()
                try {
                    document.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    companion object {
        private const val TAG = "ArcoPdfDesktop"
        private const val MAX_CACHED_PAGES = 16
        private const val MAX_RENDER_HEIGHT_PX = 4400

        private val closeExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "ArcoDesktopPdfClose").apply { isDaemon = true }
        }

        suspend fun openFile(
            file: File,
            documentIdOverride: String? = null,
            titleOverride: String? = null,
        ): DesktopPdfDocumentController = withContext(Dispatchers.IO) {
            val bytes = file.readBytes()
            val document = Loader.loadPDF(RandomAccessReadBuffer(bytes))
            try {
                val count = document.numberOfPages
                if (count <= 0) {
                    throw IllegalStateException("El PDF no contiene páginas.")
                }
                val dims = ArrayList<PageDimensions>(count)
                val exactW = FloatArray(count)
                val exactH = FloatArray(count)
                for (i in 0 until count) {
                    val page = document.getPage(i)
                    val box = page.cropBox ?: page.mediaBox
                    val rot = ((page.rotation % 360) + 360) % 360
                    val fW = box.width.coerceAtLeast(1f)
                    val fH = box.height.coerceAtLeast(1f)
                    val (visW, visH) = if (rot == 90 || rot == 270) fH to fW else fW to fH
                    exactW[i] = visW
                    exactH[i] = visH
                    dims.add(PageDimensions(visW.roundToInt().coerceAtLeast(1), visH.roundToInt().coerceAtLeast(1)))
                }
                val docId = documentIdOverride ?: stableDocId(file.absolutePath)
                val title = titleOverride ?: file.name
                DesktopPdfDocumentController(docId, title, document, dims, exactW, exactH)
            } catch (t: Throwable) {
                try {
                    document.close()
                } catch (_: Throwable) {
                }
                throw t
            }
        }

        fun stableDocId(rawKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(rawKey.toByteArray(Charsets.UTF_8))
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}
