package com.arcoviewer.app.ui

import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.InkToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorHsvTest {

    @Test
    fun argbToHsvAndBackRoundTripsPrimaryCustomWhiteAndGrayscaleColors() {
        val samples = listOf(
            0xFFFF0000.toInt(), // Red
            0xFF00FF00.toInt(), // Green
            0xFF0000FF.toInt(), // Blue
            0xFFFFFF00.toInt(), // Yellow
            0xFF000000.toInt(), // Black
            0xFF1A1A1A.toInt(), // Graphite
            0xFF52525B.toInt(), // Dark Gray
            0xFF808080.toInt(), // Mid Gray
            0xFFD4D4D8.toInt(), // Light Gray
            0xFFFFFFFF.toInt(), // White
            0xFFD32F2F.toInt(), // Director Red
            0xFF1565C0.toInt(), // Cobalt
            0xFFFCE4EC.toInt(), // Soft Pastel Pink
        )
        for (color in samples) {
            val hsv = argbToHsv(color)
            val roundTripped = hsvToArgb(hsv[0], hsv[1], hsv[2])
            assertEquals("Round-trip mismatch for 0x${color.toUInt().toString(16)}", color, roundTripped)
        }
    }

    @Test
    fun zeroSaturationReachesPureWhiteAndGrayscaleAtAnyHue() {
        for (hue in listOf(0f, 60f, 180f, 275f, 360f)) {
            assertEquals(0xFFFFFFFF.toInt(), hsvToArgb(hue, 0f, 1f))
            assertEquals(0xFF000000.toInt(), hsvToArgb(hue, 0f, 0f))
            assertEquals(0xFF808080.toInt(), hsvToArgb(hue, 0f, 128f / 255f))
        }
        val whiteHsv = argbToHsv(InkToolState.COLOR_WHITE)
        assertEquals(0f, whiteHsv[1], 1e-4f)
        assertEquals(1f, whiteHsv[2], 1e-4f)
    }

    @Test
    fun hsvAfterHueDragWakesUpAchromaticAndPreservesPastels() {
        // From white (s=0, v=1), dragging hue reveals a vivid color while preserving brightness.
        val fromWhite = hsvAfterHueDrag(newHue = 210f, currentSat = 0f, currentVal = 1f)
        assertEquals(210f, fromWhite[0], 1e-4f)
        assertTrue(fromWhite[1] >= 0.7f)
        assertEquals(1f, fromWhite[2], 1e-4f)

        // From graphite/black (s=0, v=0.1), dragging hue lifts both saturation and brightness.
        val fromGraphite = hsvAfterHueDrag(newHue = 120f, currentSat = 0f, currentVal = 0.10f)
        assertEquals(120f, fromGraphite[0], 1e-4f)
        assertTrue(fromGraphite[1] >= 0.7f)
        assertTrue(fromGraphite[2] >= 0.7f)

        // From a pastel (s=0.18, v=0.95), dragging hue keeps the pastel saturation and brightness intact.
        val fromPastel = hsvAfterHueDrag(newHue = 300f, currentSat = 0.18f, currentVal = 0.95f)
        assertEquals(300f, fromPastel[0], 1e-4f)
        assertEquals(0.18f, fromPastel[1], 1e-4f)
        assertEquals(0.95f, fromPastel[2], 1e-4f)
    }

    @Test
    fun luminanceAndHexFormattingHandleWhiteAndDarkColors() {
        assertTrue(isLightColor(InkToolState.COLOR_WHITE))
        assertTrue(isLightColor(0xFFFBC02D.toInt()))
        assertFalse(isLightColor(0xFF000000.toInt()))
        assertFalse(isLightColor(InkToolState.COLOR_GRAPHITE))
        assertFalse(isLightColor(InkToolState.COLOR_COBALT))

        assertEquals("#FFFFFF", formatOpaqueHex(InkToolState.COLOR_WHITE))
        assertEquals("#000000", formatOpaqueHex(0xFF000000.toInt()))
        assertEquals("#1565C0", formatOpaqueHex(0x661565C0))
    }

    @Test
    fun inkToolStateSupportsOpaqueWhitePen() {
        val state = InkToolState(tool = InkTool.PEN).withActiveColor(InkToolState.COLOR_WHITE)
        assertEquals(InkTool.PEN, state.tool)
        assertEquals(0xFFFFFFFF.toInt(), state.activeColorArgb)
    }
}
