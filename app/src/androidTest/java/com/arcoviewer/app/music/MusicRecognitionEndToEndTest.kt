package com.arcoviewer.app.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.RenderParams
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.ink.toBrush
import com.arcoviewer.app.pdf.PdfInkExporter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class MusicRecognitionEndToEndTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val penBrush = InkToolState().toBrush()

    private fun makeStroke(pts: List<Pair<Float, Float>>): Stroke {
        val batch = MutableStrokeInputBatch()
        pts.forEachIndexed { idx, (x, y) ->
            batch.add(
                type = InputToolType.STYLUS,
                x = x,
                y = y,
                elapsedTimeMillis = idx * 8L,
            )
        }
        return Stroke(penBrush, batch.toImmutable())
    }

    private fun line(x0: Float, y0: Float, x1: Float, y1: Float, n: Int = 12): List<Pair<Float, Float>> =
        (0 until n).map { i ->
            val t = i / (n - 1).toFloat()
            (x0 + (x1 - x0) * t) to (y0 + (y1 - y0) * t)
        }

    private fun quad(
        x0: Float, y0: Float,
        cx: Float, cy: Float,
        x1: Float, y1: Float,
        n: Int = 18,
    ): List<Pair<Float, Float>> =
        (0 until n).map { i ->
            val t = i / (n - 1).toFloat()
            val mt = 1f - t
            val x = mt * mt * x0 + 2f * mt * t * cx + t * t * x1
            val y = mt * mt * y0 + 2f * mt * t * cy + t * t * y1
            x to y
        }

    private fun arc(
        cx: Float, cy: Float,
        rx: Float, ry: Float,
        a0: Float, a1: Float,
        n: Int = 22,
    ): List<Pair<Float, Float>> =
        (0 until n).map { i ->
            val a = a0 + (a1 - a0) * (i / (n - 1).toFloat())
            (cx + rx * cos(a)) to (cy + ry * sin(a))
        }

    private data class SymbolCase(
        val name: String,
        val expected: MusicSymbolKind,
        val strokes: List<Stroke>,
    )

    @Test
    fun endToEndRecognitionRenderingAndPdfExport() = runBlocking {
        val recognizer = MusicSymbolRecognizer(context)
        val renderer = MusicSymbolRenderer(context)

        try {
            val cases = listOf(
                // Row 1 (y ~ 150)
                SymbolCase(
                    "down_bow_1stroke",
                    MusicSymbolKind.DOWN_BOW,
                    listOf(makeStroke(line(90f, 180f, 90f, 120f) + line(90f, 120f, 150f, 120f) + line(150f, 120f, 150f, 180f))),
                ),
                SymbolCase(
                    "down_bow_3strokes",
                    MusicSymbolKind.DOWN_BOW,
                    listOf(
                        makeStroke(line(240f, 120f, 300f, 120f)),
                        makeStroke(line(242f, 120f, 242f, 180f)),
                        makeStroke(line(298f, 120f, 298f, 180f)),
                    ),
                ),
                SymbolCase(
                    "up_bow",
                    MusicSymbolKind.UP_BOW,
                    listOf(makeStroke(line(390f, 118f, 420f, 182f) + line(420f, 182f, 450f, 118f))),
                ),
                SymbolCase(
                    "fermata",
                    MusicSymbolKind.FERMATA,
                    listOf(
                        makeStroke(arc(580f, 170f, 45f, 36f, PI.toFloat(), (2.0 * PI).toFloat())),
                        makeStroke(arc(580f, 166f, 4f, 4f, 0f, (2.0 * PI).toFloat(), 10)),
                    ),
                ),
                SymbolCase(
                    "accent",
                    MusicSymbolKind.ACCENT,
                    listOf(makeStroke(line(710f, 130f, 765f, 152f) + line(765f, 152f, 710f, 174f))),
                ),
                SymbolCase(
                    "breath_mark",
                    MusicSymbolKind.BREATH_MARK,
                    listOf(makeStroke(quad(870f, 128f, 882f, 152f, 856f, 178f))),
                ),

                // Row 2 (y ~ 340): Accidentals + Dynamics
                SymbolCase(
                    "sharp",
                    MusicSymbolKind.SHARP,
                    listOf(
                        makeStroke(line(105f, 305f, 100f, 385f)),
                        makeStroke(line(130f, 300f, 125f, 380f)),
                        makeStroke(line(85f, 332f, 148f, 322f)),
                        makeStroke(line(85f, 358f, 148f, 348f)),
                    ),
                ),
                SymbolCase(
                    "flat",
                    MusicSymbolKind.FLAT,
                    listOf(
                        makeStroke(line(250f, 300f, 248f, 382f)),
                        makeStroke(quad(249f, 348f, 295f, 340f, 248f, 382f)),
                    ),
                ),
                SymbolCase(
                    "natural",
                    MusicSymbolKind.NATURAL,
                    listOf(
                        makeStroke(line(395f, 302f, 395f, 360f) + line(395f, 360f, 428f, 352f)),
                        makeStroke(line(395f, 334f, 428f, 326f) + line(428f, 326f, 428f, 384f)),
                    ),
                ),
                SymbolCase(
                    "dyn_p",
                    MusicSymbolKind.DYN_P,
                    listOf(
                        makeStroke(line(555f, 315f, 544f, 388f)),
                        makeStroke(arc(568f, 333f, 16f, 16f, (-PI * 0.85).toFloat(), (PI * 0.75).toFloat())),
                    ),
                ),
                SymbolCase(
                    "dyn_f",
                    MusicSymbolKind.DYN_F,
                    listOf(
                        makeStroke(
                            quad(726f, 308f, 706f, 305f, 700f, 336f, 10) +
                                line(700f, 336f, 688f, 384f, 10) +
                                quad(688f, 384f, 682f, 396f, 672f, 392f, 8),
                        ),
                        makeStroke(line(684f, 342f, 720f, 339f, 8)),
                    ),
                ),
                SymbolCase(
                    "dyn_pp",
                    MusicSymbolKind.DYN_PP,
                    listOf(
                        makeStroke(line(810f, 318f, 800f, 386f)),
                        makeStroke(arc(822f, 334f, 14f, 14f, (-PI * 0.85).toFloat(), (PI * 0.75).toFloat())),
                        makeStroke(line(852f, 318f, 842f, 386f)),
                        makeStroke(arc(864f, 334f, 14f, 14f, (-PI * 0.85).toFloat(), (PI * 0.75).toFloat())),
                    ),
                ),

                // Row 3 (y ~ 540): Fingerings 0..5
                SymbolCase(
                    "finger_0",
                    MusicSymbolKind.FINGER_0,
                    listOf(makeStroke(arc(110f, 540f, 20f, 30f, 0f, (2.0 * PI).toFloat(), 28))),
                ),
                SymbolCase(
                    "finger_1",
                    MusicSymbolKind.FINGER_1,
                    listOf(makeStroke(line(240f, 522f, 255f, 508f, 6) + line(255f, 508f, 255f, 572f, 12))),
                ),
                SymbolCase(
                    "finger_2",
                    MusicSymbolKind.FINGER_2,
                    listOf(
                        makeStroke(
                            quad(378f, 522f, 405f, 496f, 422f, 522f, 10) +
                                line(422f, 522f, 378f, 570f, 10) +
                                line(378f, 570f, 426f, 570f, 10),
                        ),
                    ),
                ),
                SymbolCase(
                    "finger_3",
                    MusicSymbolKind.FINGER_3,
                    listOf(
                        makeStroke(
                            quad(528f, 512f, 570f, 504f, 545f, 538f, 12) +
                                quad(545f, 538f, 576f, 558f, 526f, 572f, 12),
                        ),
                    ),
                ),
                SymbolCase(
                    "finger_4",
                    MusicSymbolKind.FINGER_4,
                    listOf(
                        makeStroke(line(685f, 510f, 675f, 546f, 10) + line(675f, 546f, 722f, 546f, 10)),
                        makeStroke(line(710f, 510f, 710f, 574f, 12)),
                    ),
                ),
                SymbolCase(
                    "finger_5",
                    MusicSymbolKind.FINGER_5,
                    listOf(
                        makeStroke(
                            line(876f, 510f, 836f, 510f, 8) +
                                line(836f, 510f, 834f, 538f, 8) +
                                quad(834f, 538f, 886f, 542f, 834f, 572f, 14),
                        ),
                    ),
                ),

                // Row 4 (y ~ 760): Hairpins + Slurs (span-exact)
                SymbolCase(
                    "crescendo",
                    MusicSymbolKind.CRESCENDO,
                    listOf(makeStroke(line(340f, 735f, 110f, 760f) + line(110f, 760f, 340f, 785f))),
                ),
                SymbolCase(
                    "diminuendo",
                    MusicSymbolKind.DIMINUENDO,
                    listOf(makeStroke(line(560f, 735f, 790f, 760f) + line(790f, 760f, 560f, 785f))),
                ),
                SymbolCase(
                    "slur_up",
                    MusicSymbolKind.SLUR,
                    listOf(makeStroke(quad(110f, 940f, 280f, 860f, 450f, 940f, 24))),
                ),
                SymbolCase(
                    "slur_down",
                    MusicSymbolKind.SLUR,
                    listOf(makeStroke(quad(530f, 910f, 700f, 990f, 870f, 910f, 24))),
                ),
            )

            val recognizedSymbols = mutableListOf<MusicSymbolAnnotation>()
            val rawInputPolys = mutableListOf<Pair<StrokeGroupBounds, List<List<Point2D>>>>()
            val failures = mutableListOf<String>()

            for (tc in cases) {
                val polys = tc.strokes.map { StrokeRasterizer.extractPoints(it) }
                val bounds = StrokeRasterizer.computeBounds(polys)!!
                rawInputPolys.add(bounds to polys)

                val t0 = System.nanoTime()
                val result = recognizer.recognize(
                    strokes = tc.strokes,
                    enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                    colorArgb = Color.BLACK,
                    strokeWidth = 3.5f,
                )
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000f

                Log.i(
                    "ArcoE2E",
                    "Case ${tc.name}: expected=${tc.expected} got=${result?.symbol?.kind} conf=${result?.confidence} time=${"%.2f".format(elapsedMs)}ms",
                )
                if (result == null || result.symbol.kind != tc.expected) {
                    failures.add("${tc.name}: expected ${tc.expected} got ${result?.symbol?.kind} (conf=${result?.confidence})")
                } else {
                    // Verify position aligns with drawn stroke bounding box!
                    assertTrue(
                        "${tc.name} centerX mismatch: ${result.symbol.centerX} vs ${bounds.centerX}",
                        abs(result.symbol.centerX - bounds.centerX) <= 3.0f,
                    )
                    assertTrue(
                        "${tc.name} centerY mismatch: ${result.symbol.centerY} vs ${bounds.centerY}",
                        abs(result.symbol.centerY - bounds.centerY) <= 3.0f,
                    )
                    // Verify eraser hit-test hits the symbol right on its rendered ink/curve!
                    val hitX = if (result.symbol.kind == MusicSymbolKind.SLUR) {
                        0.25f * result.symbol.startX + 0.5f * result.symbol.controlX + 0.25f * result.symbol.endX
                    } else {
                        result.symbol.centerX
                    }
                    val hitY = if (result.symbol.kind == MusicSymbolKind.SLUR) {
                        0.25f * result.symbol.startY + 0.5f * result.symbol.controlY + 0.25f * result.symbol.endY
                    } else {
                        result.symbol.centerY
                    }
                    assertTrue(
                        "Eraser failed to hit ${tc.name} at ($hitX, $hitY)",
                        renderer.intersectsEraserSegment(result.symbol, hitX - 4f, hitY, hitX + 4f, hitY, 18f),
                    )
                    recognizedSymbols.add(result.symbol)
                }
            }

            // Test negative rejection (must NOT trigger on closed box, straight line, or X cross).
            val boxStroke = makeStroke(
                line(100f, 1100f, 180f, 1100f) +
                    line(180f, 1100f, 180f, 1180f) +
                    line(180f, 1180f, 100f, 1180f) +
                    line(100f, 1180f, 100f, 1100f),
            )
            val boxOutcome = recognizer.recognize(listOf(boxStroke), SymbolCategory.DEFAULT_ENABLED, Color.BLACK, 3.5f)
            Log.i("ArcoE2E", "Negative closed box -> ${boxOutcome?.symbol?.kind} (${boxOutcome?.confidence})")
            assertNull("Closed box must not be converted into down_bow!", boxOutcome)

            val xOutcome = recognizer.recognize(
                listOf(makeStroke(line(300f, 1100f, 360f, 1160f)), makeStroke(line(360f, 1100f, 300f, 1160f))),
                SymbolCategory.DEFAULT_ENABLED,
                Color.BLACK,
                3.5f,
            )
            Log.i("ArcoE2E", "Negative X cross -> ${xOutcome?.symbol?.kind} (${xOutcome?.confidence})")
            assertNull("X cross must not be converted!", xOutcome)

            // Test category filtering: disabling FINGERING must reject finger_3.
            val finger3Case = cases.first { it.name == "finger_3" }
            val disabledOutcome = recognizer.recognize(
                strokes = finger3Case.strokes,
                enabledCategories = SymbolCategory.DEFAULT_ENABLED - SymbolCategory.FINGERING,
                colorArgb = Color.BLACK,
                strokeWidth = 3.5f,
            )
            assertNull("Disabling FINGERING must reject finger_3 cleanly", disabledOutcome)

            // Render visual Canvas verification bitmap (1000 x 1200)
            val canvasBmp = Bitmap.createBitmap(1000, 1200, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(canvasBmp)
            canvas.drawColor(Color.WHITE)

            val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(120, 220, 38, 38)
                style = Paint.Style.STROKE
                strokeWidth = 1.5f
                pathEffect = DashPathEffect(floatArrayOf(6f, 4f), 0f)
            }
            val rawStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(90, 59, 130, 246)
                style = Paint.Style.STROKE
                strokeWidth = 3f
                strokeCap = Paint.Cap.ROUND
            }
            for ((bounds, polys) in rawInputPolys) {
                canvas.drawRect(bounds.minX, bounds.minY, bounds.maxX, bounds.maxY, boxPaint)
                for (poly in polys) {
                    val p = Path().apply {
                        moveTo(poly[0].x, poly[0].y)
                        for (i in 1 until poly.size) lineTo(poly[i].x, poly[i].y)
                    }
                    canvas.drawPath(p, rawStrokePaint)
                }
            }
            for (sym in recognizedSymbols) {
                renderer.draw(canvas, sym)
            }

            val outDir = context.getExternalFilesDir(null) ?: context.cacheDir
            val canvasPng = File(outDir, "test_canvas_verify.png")
            FileOutputStream(canvasPng).use { canvasBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

            // Export all recognized symbols into a real PDF and render back via Android PdfRenderer!
            val basePdf = File(outDir, "test_base.pdf")
            val exportedPdf = File(outDir, "test_exported.pdf")
            PDDocument().use { doc ->
                doc.addPage(PDPage(PDRectangle.A4))
                doc.save(basePdf)
            }
            PdfInkExporter.exportWithStrokes(
                basePdf = basePdf,
                destPdf = exportedPdf,
                strokesByPage = emptyMap(),
                symbolsByPage = mapOf(0 to recognizedSymbols),
                symbolRenderer = renderer,
            )

            val pdfBmp = Bitmap.createBitmap(1000, 1414, Bitmap.Config.ARGB_8888)
            pdfBmp.eraseColor(Color.WHITE)
            ParcelFileDescriptor.open(exportedPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { pdfRenderer ->
                    pdfRenderer.openPage(0).use { page ->
                        if (Build.VERSION.SDK_INT >= 36) {
                            val params = RenderParams.Builder(RenderParams.RENDER_MODE_FOR_DISPLAY)
                                .setRenderFlags(
                                    RenderParams.FLAG_RENDER_TEXT_ANNOTATIONS or
                                        RenderParams.FLAG_RENDER_HIGHLIGHT_ANNOTATIONS or
                                        RenderParams.FLAG_RENDER_STAMP_ANNOTATIONS or
                                        RenderParams.FLAG_RENDER_FREETEXT_ANNOTATIONS,
                                )
                                .build()
                            page.render(pdfBmp, null, null, params)
                        } else {
                            page.render(pdfBmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        }
                    }
                }
            }

            val pdfPng = File(outDir, "test_pdf_export_verify.png")
            FileOutputStream(pdfPng).use { pdfBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

            // Assert every exported symbol actually rendered dark ink pixels inside its expected PDF area!
            for (sym in recognizedSymbols) {
                val x0 = (sym.centerX - sym.width * 0.6f - 10f).toInt().coerceIn(0, pdfBmp.width - 1)
                val x1 = (sym.centerX + sym.width * 0.6f + 10f).toInt().coerceIn(0, pdfBmp.width - 1)
                val y0 = (sym.centerY - sym.height * 0.6f - 10f).toInt().coerceIn(0, pdfBmp.height - 1)
                val y1 = (sym.centerY + sym.height * 0.6f + 10f).toInt().coerceIn(0, pdfBmp.height - 1)
                var darkPixels = 0
                for (y in y0..y1) {
                    for (x in x0..x1) {
                        val px = pdfBmp.getPixel(x, y)
                        if (Color.red(px) < 180) darkPixels++
                    }
                }
                assertTrue("PDF export missing ink for ${sym.kind} at (${sym.centerX},${sym.centerY})", darkPixels > 15)
            }

            Log.i("ArcoE2E", "Saved verification PNGs to ${outDir.absolutePath}")

            assertTrue("Some symbol cases failed: $failures", failures.isEmpty())
            assertEquals(cases.size, recognizedSymbols.size)
        } finally {
            recognizer.close()
        }
    }
}
