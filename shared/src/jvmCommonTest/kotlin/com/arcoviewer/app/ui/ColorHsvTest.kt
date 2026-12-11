package com.arcoviewer.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class ColorHsvTest {

    @Test
    fun argbToHsvAndBackRoundTripsPrimaryAndCustomColors() {
        val samples = listOf(
            0xFFFF0000.toInt(), // Red
            0xFF00FF00.toInt(), // Green
            0xFF0000FF.toInt(), // Blue
            0xFFFFFF00.toInt(), // Yellow
            0xFF1A1A1A.toInt(), // Graphite
            0xFFD32F2F.toInt(), // Director Red
            0xFF1565C0.toInt(), // Cobalt
            0xFFFFFFFF.toInt(), // White
        )
        for (color in samples) {
            val hsv = argbToHsv(color)
            val roundTripped = hsvToArgb(hsv[0], hsv[1], hsv[2])
            assertEquals("Round-trip mismatch for 0x${color.toUInt().toString(16)}", color, roundTripped)
        }
    }
}
