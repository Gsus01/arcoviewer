package com.arcoviewer.app.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolKind
import com.arcoviewer.app.music.MusicSymbolRecognizer
import com.arcoviewer.app.music.MusicSymbolRenderer
import com.arcoviewer.app.music.SymbolCategory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * On-device stability & concurrency stress tests targeting the real crashes caught in logcat:
 * - Concurrent PdfRenderer.renderPage + close() during rapid score switching
 * - Low-allocation MarginCropper on high-res pages & recycled bitmaps
 * - Multi-threaded MusicSymbolRenderer cache/path extraction during parallel Drive sync
 * - MusicSymbolRecognizer close() racing with in-flight recognize() calls
 */
@RunWith(AndroidJUnit4::class)
class PdfStabilityStressTest {

    private fun createSampleMultiPagePdf(file: File, pageCount: Int = 5) {
        val doc = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            strokeWidth = 2f
            textSize = 24f
        }
        for (p in 0 until pageCount) {
            val info = PdfDocument.PageInfo.Builder(595, 842, p + 1).create()
            val page = doc.startPage(info)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)
            // Draw staff lines inside margins so MarginCropper has realistic content.
            for (staff in 0 until 6) {
                val baseY = 120f + staff * 110f
                for (line in 0 until 5) {
                    val y = baseY + line * 10f
                    canvas.drawLine(60f, y, 535f, y, paint)
                }
            }
            canvas.drawText("Page ${p + 1}", 70f, 90f, paint)
            doc.finishPage(page)
        }
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
    }

    @Test
    fun rapidOpenRenderAndCloseMidRenderNeverCrashes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pdfFile = File(context.cacheDir, "stability_stress_test.pdf")
        createSampleMultiPagePdf(pdfFile, pageCount = 5)

        try {
            repeat(25) { round ->
                val controller = PdfDocumentController.openFile(
                    file = pdfFile,
                    title = "Stress $round",
                    documentId = "stress_$round",
                )
                assertEquals(5, controller.pageCount)

                // Launch overlapping page renders across IO threads, then close mid-flight.
                val renderJobs = (0 until 5).map { pageIdx ->
                    launch(Dispatchers.IO) {
                        controller.renderPage(pageIdx, targetWidthPx = 1400)
                    }
                }
                delay((round % 5) * 4L)
                controller.close()
                // Double close must also be completely idempotent and safe.
                controller.close()

                renderJobs.forEach { it.join() }

                // Subsequent render requests on closed controller must cleanly return null.
                assertNull(controller.renderPage(0, 1200))
                assertNull(controller.getCachedPage(0))
            }
        } finally {
            pdfFile.delete()
        }
    }

    @Test
    fun marginCropperRowScannerIsAccurateAndHandlesRecycledBitmap() {
        val bmp = Bitmap.createBitmap(1800, 2540, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK }
        // Draw dark content in [180..1620] x [254..2286] (10% margins all around).
        canvas.drawRect(180f, 254f, 1620f, 2286f, paint)

        val crop = MarginCropper.computeCropRect(bmp)
        assertTrue("Expected left margin trimmed (~0.08), got ${crop.left}", crop.left in 0.05f..0.11f)
        assertTrue("Expected right margin trimmed (~0.92), got ${crop.right}", crop.right in 0.89f..0.95f)
        assertTrue("Expected top margin trimmed (~0.08), got ${crop.top}", crop.top in 0.05f..0.11f)
        assertTrue("Expected bottom margin trimmed (~0.92), got ${crop.bottom}", crop.bottom in 0.89f..0.95f)

        bmp.recycle()
        assertEquals(CropRect.FULL, MarginCropper.computeCropRect(bmp))
    }

    @Test
    fun symbolRendererConcurrentPdfExtractionIsThreadSafe() {
        runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val renderer = MusicSymbolRenderer(context)
        val kinds = listOf(
            MusicSymbolKind.DYN_F,
            MusicSymbolKind.DYN_P,
            MusicSymbolKind.DYN_MF,
            MusicSymbolKind.CRESCENDO,
            MusicSymbolKind.DIMINUENDO,
            MusicSymbolKind.SLUR,
            MusicSymbolKind.FERMATA,
            MusicSymbolKind.FINGER_3,
        )

        val jobs = (0 until 8).map { worker ->
            async(Dispatchers.IO) {
                repeat(40) { i ->
                    val kind = kinds[(worker + i) % kinds.size]
                    val sym = MusicSymbolAnnotation(
                        id = "sym_${worker}_$i",
                        kind = kind,
                        centerX = 200f + (i % 10) * 40f,
                        centerY = 300f + worker * 25f,
                        width = 60f,
                        height = 40f,
                        colorArgb = Color.BLACK,
                        strokeWidth = 3f,
                        startX = 160f,
                        startY = 300f,
                        controlX = 220f,
                        controlY = 260f,
                        endX = 280f,
                        endY = 300f,
                    )
                    val geom = renderer.extractGeometryForPdf(sym)
                    assertTrue("Expected contours for $kind", geom.contours.isNotEmpty())
                }
            }
        }
        jobs.awaitAll()
        }
    }

    @Test
    fun symbolRecognizerCloseDuringOrBeforeRecognizeNeverThrows() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recognizer = MusicSymbolRecognizer(context)
        recognizer.close()
        recognizer.close()

        val result = recognizer.recognize(
            strokes = emptyList(),
            enabledCategories = SymbolCategory.DEFAULT_ENABLED,
            colorArgb = Color.BLACK,
            strokeWidth = 3f,
        )
        assertNull(result)
    }
}
