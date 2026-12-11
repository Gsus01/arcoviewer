package com.arcoviewer.app.pdf

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolKind
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DesktopPdfEngineTest {

    @Test
    fun exportStripRenderAndUnlockedOverwriteWorkEndToEnd() = runBlocking {
        val dir = Files.createTempDirectory("arco_pdf_test").toFile()
        try {
            val basePdf = File(dir, "score.pdf")
            val exportedPdf = File(dir, "score_exported.pdf")

            // Build a 2-page PDF: page 0 A4 portrait with black staff bars + third-party annotation; page 1 rotated 90°.
            PDDocument().use { doc ->
                val p0 = PDPage(PDRectangle.A4)
                doc.addPage(p0)
                PDPageContentStream(doc, p0).use { cs ->
                    cs.setNonStrokingColor(0f, 0f, 0f)
                    cs.addRect(100f, 350f, 390f, 120f)
                    cs.fill()
                }
                val thirdParty = PDAnnotationText().apply {
                    annotationName = "other_musician_note"
                    rectangle = PDRectangle(50f, 50f, 20f, 20f)
                    contents = "Keep me"
                }
                p0.annotations.add(thirdParty)

                val p1 = PDPage(PDRectangle.A4).apply { rotation = 90 }
                doc.addPage(p1)
                doc.save(basePdf)
            }

            val backend = DesktopPdfAnnotationBackend()
            val strokes = listOf(
                ArcoStroke(
                    familyCode = InkToolState.FAMILY_PEN,
                    colorArgb = InkToolState.COLOR_DIRECTOR_RED,
                    size = 4f,
                    points = listOf(ArcoStrokePoint(120f, 200f), ArcoStrokePoint(400f, 260f)),
                ),
                ArcoStroke(
                    familyCode = InkToolState.FAMILY_HIGHLIGHTER,
                    colorArgb = InkToolState.COLOR_HIGHLIGHT_YELLOW,
                    size = 22f,
                    points = listOf(ArcoStrokePoint(200f, 500f), ArcoStrokePoint(700f, 500f)),
                ),
                ArcoStroke(
                    familyCode = InkToolState.FAMILY_PEN,
                    colorArgb = InkToolState.COLOR_GRAPHITE,
                    size = 4f,
                    points = listOf(ArcoStrokePoint(350f, 350f)), // single-point staccato dot
                ),
            )
            val rotatedPageStrokes = listOf(
                ArcoStroke(
                    familyCode = InkToolState.FAMILY_PEN,
                    colorArgb = InkToolState.COLOR_COBALT,
                    size = 4f,
                    points = listOf(ArcoStrokePoint(100f, 100f), ArcoStrokePoint(600f, 200f)),
                ),
            )
            val symbols = listOf(
                MusicSymbolAnnotation("s1", MusicSymbolKind.DOWN_BOW, 300f, 300f, 40f, 44f, InkToolState.COLOR_GRAPHITE),
                MusicSymbolAnnotation("s2", MusicSymbolKind.CRESCENDO, 500f, 600f, 120f, 24f, InkToolState.COLOR_GRAPHITE),
                MusicSymbolAnnotation(
                    id = "s3",
                    kind = MusicSymbolKind.SLUR,
                    centerX = 400f,
                    centerY = 450f,
                    width = 180f,
                    height = 40f,
                    colorArgb = InkToolState.COLOR_DIRECTOR_RED,
                    startX = 310f,
                    startY = 470f,
                    controlX = 400f,
                    controlY = 400f,
                    endX = 490f,
                    endY = 470f,
                ),
            )

            backend.exportWithStrokes(
                basePdf = basePdf,
                destPdf = exportedPdf,
                strokesByPage = mapOf(0 to strokes, 1 to rotatedPageStrokes),
                symbolsByPage = mapOf(0 to symbols),
            )

            // Verify exported PDF has 1 third-party + 3 Ink + 3 Stamp annotations on page 0, 1 Ink on rotated page 1.
            Loader.loadPDF(exportedPdf).use { doc ->
                val annots = doc.getPage(0).annotations
                assertEquals(7, annots.size)
                assertTrue(annots.any { it.annotationName == "other_musician_note" })
                val arcoAnnots = annots.filter { it.annotationName.orEmpty().startsWith("arcoviewer_") }
                assertEquals(6, arcoAnnots.size)
                assertTrue(arcoAnnots.all { it.appearance?.normalAppearance != null })
                assertEquals(1, doc.getPage(1).annotations.size)
            }

            // Re-open & render exportedPdf to confirm generated /AP /N appearance streams render cleanly in PDFBox 3.
            DesktopPdfDocumentController.openFile(exportedPdf).use { expCtrl ->
                assertNotNull(expCtrl.renderPage(0, 900))
                val rotPage = expCtrl.renderPage(1, 900)
                assertNotNull(rotPage)
                assertTrue("Expected landscape rendered pixels for 90°-rotated page", rotPage!!.widthPx > rotPage.heightPx)
            }

            // Strip only ArcoViewer annotations in-place and confirm third-party annotation survives.
            val stripped = backend.stripArcoViewerAnnotations(exportedPdf, exportedPdf)
            assertTrue(stripped)
            Loader.loadPDF(exportedPdf).use { doc ->
                val remaining = doc.getPage(0).annotations
                assertEquals(1, remaining.size)
                assertEquals("other_musician_note", remaining[0].annotationName)
            }
            // Stripping again returns false.
            assertFalse(backend.stripArcoViewerAnnotations(exportedPdf, exportedPdf))

            // Open via DesktopPdfDocumentController, verify dimensions (including 90° rotation) and rendering.
            val controller = DesktopPdfDocumentController.openFile(basePdf)
            try {
                assertEquals(2, controller.pageCount)
                // Page 0 portrait (h > w), Page 1 rotated 90° -> landscape (w > h).
                assertTrue(controller.pageDimensions[0].height > controller.pageDimensions[0].width)
                assertTrue(controller.pageDimensions[1].width > controller.pageDimensions[1].height)

                val page0 = controller.renderPage(0, 1200)
                assertNotNull(page0)
                assertEquals(1200, page0!!.requestedWidthPx)
                assertTrue(page0.heightPx > 1200)
                // Standard A4 (595.28pt) must hit the LRU cache on repeated renders at 1200px.
                val page0Cached = controller.renderPage(0, 1200)
                assertSame("Expected A4 page render to hit LRU cache", page0, page0Cached)
                // Margin crop should tighten around the central black content rectangle.
                assertTrue("Expected tightened left margin, got ${page0.cropRect}", page0.cropRect.left > 0.05f)
                assertTrue("Expected tightened right margin, got ${page0.cropRect}", page0.cropRect.right < 0.95f)

                // Crucial Windows test: file on disk must NOT be locked while controller is still open!
                val overwritten = File(dir, "replacement.tmp")
                overwritten.writeBytes(basePdf.readBytes())
                com.arcoviewer.app.storage.AtomicFileIO.replaceTarget(overwritten, basePdf)
                assertTrue(basePdf.exists() && basePdf.length() > 0L)
            } finally {
                controller.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
