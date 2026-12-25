package com.arcoviewer.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfInkExporterTest {

    @Test
    fun inkShowsInTheSystemPdfRendererAndStripsCleanly() = runBlocking {
        val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val base = File(dir, "roundtrip_base.pdf")
        val exported = File(dir, "roundtrip_out.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            doc.addPage(PDPage(PDRectangle.A4).apply { rotation = 90 })
            doc.save(base)
        }
        val strokes = listOf(
            ArcoStroke(colorArgb = InkToolState.COLOR_DIRECTOR_RED, points = listOf(ArcoStrokePoint(120f, 200f), ArcoStrokePoint(400f, 260f))),
            ArcoStroke(
                familyCode = InkToolState.FAMILY_HIGHLIGHTER,
                colorArgb = InkToolState.COLOR_HIGHLIGHT_YELLOW,
                size = 22f,
                points = listOf(ArcoStrokePoint(200f, 500f), ArcoStrokePoint(700f, 500f)),
            ),
        )
        PdfInkExporter.exportWithStrokes(base, exported, mapOf(0 to strokes, 1 to strokes), state = byteArrayOf(1, 2, 3))

        val embedded = PdfInkExporter.readArcoAnnotations(exported)
        assertArrayEquals(byteArrayOf(1, 2, 3), embedded.state)
        assertTrue(embedded.inks.isEmpty())
        // What the Google Drive app draws with; it skips /Ink annotations.
        val drawn = render(exported)
        for (page in drawn) {
            assertTrue("Pen", page.colorAt(260f, 230f).let { Color.red(it) > 150 && Color.green(it) < 120 })
            assertTrue("Highlighter", page.colorAt(450f, 500f).let { Color.blue(it) < Color.red(it) - 40 })
        }

        PdfInkExporter.stripArcoViewerAnnotations(exported, exported, emptySet())
        assertNull(PdfInkExporter.readArcoAnnotations(exported).state)
        for ((before, after) in render(base).zip(render(exported))) assertTrue(before.sameAs(after))
    }

    private fun render(pdf: File): List<Bitmap> =
        PdfRenderer(ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY)).use { renderer ->
            (0 until renderer.pageCount).map { index ->
                renderer.openPage(index).use { page ->
                    createBitmap(page.width * 2, page.height * 2).apply {
                        eraseColor(Color.WHITE)
                        page.render(this, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }

    private fun Bitmap.colorAt(x: Float, y: Float): Int {
        val scale = width / CoordinateMapper.CANONICAL_PAGE_WIDTH
        return getPixel((x * scale).toInt(), (y * scale).toInt())
    }
}
