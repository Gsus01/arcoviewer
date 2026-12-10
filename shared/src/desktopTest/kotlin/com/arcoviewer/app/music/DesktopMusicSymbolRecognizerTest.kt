package com.arcoviewer.app.music

import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.ArcoStrokePoint
import com.arcoviewer.app.ink.InkToolState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class DesktopMusicSymbolRecognizerTest {

    @Test
    fun bravuraRendererProducesValidVectorGeometryForEverySymbolKind() {
        val renderer = DesktopMusicSymbolRenderer()
        for (kind in MusicSymbolKind.entries) {
            val ann = MusicSymbolAnnotation(
                id = "test_${kind.name}",
                kind = kind,
                centerX = 400f,
                centerY = 500f,
                width = 90f,
                height = 48f,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                startX = 320f,
                startY = 510f,
                controlX = 400f,
                controlY = 450f,
                endX = 480f,
                endY = 510f,
            )
            val geom = renderer.buildVectorGeometry(ann)
            assertTrue("Expected non-empty contours for $kind", geom.contours.isNotEmpty())
            assertTrue("Expected positive bounds width for $kind", geom.bounds.width > 0f)
            assertTrue(
                "Expected eraser hit through center for $kind",
                renderer.intersectsEraserSegment(ann, ann.centerX - 10f, ann.centerY, ann.centerX + 10f, ann.centerY, 15f),
            )
            assertFalse(
                "Expected eraser miss far away for $kind",
                renderer.intersectsEraserSegment(ann, 10f, 10f, 20f, 20f, 5f),
            )
        }
    }

    @Test
    fun tfliteRunnerRecognizesRealHandwrittenMusicalSymbolsAndRejectsScribbles() = runBlocking {
        val recognizer = DesktopMusicSymbolRecognizer()
        try {
            // 1. Slur (geometric detector)
            val slurPts = (0..24).map { i ->
                val t = i / 24f
                val mt = 1f - t
                val x = mt * mt * 200f + 2f * mt * t * 320f + t * t * 440f
                val y = mt * mt * 300f + 2f * mt * t * 230f + t * t * 300f
                ArcoStrokePoint(x, y)
            }
            val slurRes = recognizer.recognize(
                strokes = listOf(ArcoStroke(points = slurPts)),
                enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                strokeWidth = 3.5f,
            )
            assertNotNull("Expected SLUR recognition", slurRes)
            assertEquals(MusicSymbolKind.SLUR, slurRes!!.symbol.kind)

            // 2. Down-bow (∏): left leg, top bar, right leg — tests full CNN forward pass on music_symbols.tflite!
            val downBow = listOf(
                lineStroke(100f, 200f, 100f, 120f),
                lineStroke(100f, 120f, 175f, 120f),
                lineStroke(175f, 120f, 175f, 200f),
            )
            val downBowRes = recognizer.recognize(
                strokes = downBow,
                enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                strokeWidth = 3.5f,
            )
            assertNotNull("Expected DOWN_BOW recognition from music_symbols.tflite", downBowRes)
            assertEquals(MusicSymbolKind.DOWN_BOW, downBowRes!!.symbol.kind)
            assertTrue("Expected high confidence, got ${downBowRes.confidence}", downBowRes.confidence >= 0.78f)

            // 3. Up-bow (V)
            val upBow = listOf(
                ArcoStroke(
                    points = sampleLine(100f, 100f, 132f, 185f, 12) + sampleLine(132f, 185f, 164f, 100f, 12),
                ),
            )
            val upBowRes = recognizer.recognize(
                strokes = upBow,
                enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                strokeWidth = 3.5f,
            )
            assertNotNull("Expected UP_BOW recognition from music_symbols.tflite", upBowRes)
            assertEquals(MusicSymbolKind.UP_BOW, upBowRes!!.symbol.kind)

            // 4. Sharp (#): 2 vertical bars + 2 tilted horizontal bars
            val sharp = listOf(
                lineStroke(120f, 100f, 120f, 190f),
                lineStroke(152f, 96f, 152f, 186f),
                lineStroke(102f, 134f, 170f, 120f),
                lineStroke(102f, 164f, 170f, 150f),
            )
            val sharpRes = recognizer.recognize(
                strokes = sharp,
                enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                strokeWidth = 3.5f,
            )
            assertNotNull("Expected SHARP recognition from music_symbols.tflite", sharpRes)
            assertEquals(MusicSymbolKind.SHARP, sharpRes!!.symbol.kind)

            // 5. Fermata: upward semicircle + center dot
            val arcPts = (0..20).map { i ->
                val a = PI + PI * i / 20.0
                ArcoStrokePoint(300f + (45.0 * cos(a)).toFloat(), 300f + (36.0 * sin(a)).toFloat())
            }
            val dotStroke = ArcoStroke(points = listOf(ArcoStrokePoint(300f, 292f)))
            val fermataRes = recognizer.recognize(
                strokes = listOf(ArcoStroke(points = arcPts), dotStroke),
                enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                strokeWidth = 3.5f,
            )
            assertNotNull("Expected FERMATA recognition from music_symbols.tflite", fermataRes)
            assertEquals(MusicSymbolKind.FERMATA, fermataRes!!.symbol.kind)

            // 6. Crescendo hairpin (<) wide
            val cresc = listOf(
                ArcoStroke(
                    points = sampleLine(340f, 200f, 200f, 222f, 14) + sampleLine(200f, 222f, 340f, 244f, 14),
                ),
            )
            val crescRes = recognizer.recognize(
                strokes = cresc,
                enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                strokeWidth = 3.5f,
            )
            assertNotNull("Expected CRESCENDO recognition from music_symbols.tflite", crescRes)
            assertEquals(MusicSymbolKind.CRESCENDO, crescRes!!.symbol.kind)

            // 7. Non-musical X cross must be rejected (other_freehand).
            val cross = listOf(
                lineStroke(100f, 100f, 180f, 180f),
                lineStroke(180f, 100f, 100f, 180f),
            )
            val crossRes = recognizer.recognize(
                strokes = cross,
                enabledCategories = SymbolCategory.DEFAULT_ENABLED,
                colorArgb = InkToolState.COLOR_GRAPHITE,
                strokeWidth = 3.5f,
            )
            assertNull("Expected non-musical X cross to be rejected", crossRes)
        } finally {
            recognizer.close()
        }
    }

    @Test
    fun halfToFloatMatchesIeee754Binary16() {
        assertEquals(0.0f, DesktopTfliteRunner.halfToFloat(0x0000), 0f)
        assertEquals(1.0f, DesktopTfliteRunner.halfToFloat(0x3C00), 1e-6f)
        assertEquals(-2.0f, DesktopTfliteRunner.halfToFloat(0xC000), 1e-6f)
        assertEquals(0.5f, DesktopTfliteRunner.halfToFloat(0x3800), 1e-6f)
        assertEquals(65504.0f, DesktopTfliteRunner.halfToFloat(0x7BFF), 1e-3f)
        assertTrue(DesktopTfliteRunner.halfToFloat(0x0001) > 0f)
    }

    private fun lineStroke(x0: Float, y0: Float, x1: Float, y1: Float): ArcoStroke =
        ArcoStroke(points = sampleLine(x0, y0, x1, y1, 14))

    private fun sampleLine(x0: Float, y0: Float, x1: Float, y1: Float, steps: Int): List<ArcoStrokePoint> =
        (0..steps).map { i ->
            val t = i.toFloat() / steps
            ArcoStrokePoint(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
        }
}
