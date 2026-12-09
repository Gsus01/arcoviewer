package com.arcoviewer.app.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class GeometricSymbolDetectorTest {

    @Test
    fun detectsUpwardQuadraticSlur() {
        val pts = (0..24).map { i ->
            val t = i / 24f
            val mt = 1f - t
            val x = mt * mt * 100f + 2f * mt * t * 200f + t * t * 300f
            val y = mt * mt * 400f + 2f * mt * t * 320f + t * t * 400f
            Point2D(x, y)
        }
        val slur = GeometricSymbolDetector.detectSlur(pts)
        assertNotNull(slur)
        assertEquals(100f, slur!!.startX, 1f)
        assertEquals(300f, slur.endX, 1f)
        assertEquals(320f, slur.controlY, 4f)
    }

    @Test
    fun rejectsStraightHorizontalLine() {
        val pts = (0..20).map { i -> Point2D(100f + i * 10f, 300f) }
        assertNull(GeometricSymbolDetector.detectSlur(pts))
    }

    @Test
    fun rejectsSharpUpBowV() {
        val left = (0..10).map { i -> Point2D(100f + i * 5f, 200f + i * 8f) }
        val right = (1..10).map { i -> Point2D(150f + i * 5f, 280f - i * 8f) }
        assertNull(GeometricSymbolDetector.detectSlur(left + right))
    }

    @Test
    fun rejectsClosedCircle() {
        val pts = (0..24).map { i ->
            val a = (i / 24.0) * 2.0 * PI
            Point2D(200f + 40f * cos(a).toFloat(), 200f + 40f * sin(a).toFloat())
        }
        assertNull(GeometricSymbolDetector.detectSlur(pts))
    }

    @Test
    fun disambiguatesWideDiminuendoVsCompactAccent() {
        val both = setOf(SymbolCategory.DYNAMICS, SymbolCategory.EXPRESSION)
        assertEquals(
            MusicSymbolKind.DIMINUENDO,
            GeometricSymbolDetector.refineSymbolKind(MusicSymbolKind.ACCENT, 180f, 40f, both),
        )
        assertEquals(
            MusicSymbolKind.ACCENT,
            GeometricSymbolDetector.refineSymbolKind(MusicSymbolKind.DIMINUENDO, 38f, 32f, both),
        )
    }
}
