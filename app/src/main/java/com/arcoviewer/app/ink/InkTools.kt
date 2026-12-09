package com.arcoviewer.app.ink

import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes

enum class InkTool {
    PEN,
    HIGHLIGHTER,
    ERASER,
}

enum class StrokeSizePreset(val label: String, val penSize: Float, val highlighterSize: Float) {
    FINE("F", 2.4f, 16f),
    MEDIUM("M", 4.0f, 24f),
    THICK("G", 6.5f, 34f),
}

enum class InkColorPreset(val label: String, val argb: Int) {
    GRAPHITE("Grafito", 0xFF1A1A1A.toInt()),
    DIRECTOR_RED("Rojo", 0xFFD32F2F.toInt()),
    COBALT("Azul", 0xFF1565C0.toInt()),
    EMERALD("Verde", 0xFF2E7D32.toInt()),
    HIGHLIGHT_YELLOW("Amarillo", 0x66FFEB3B.toInt()),
}

data class InkToolState(
    val tool: InkTool = InkTool.PEN,
    val penColor: InkColorPreset = InkColorPreset.GRAPHITE,
    val highlighterColor: InkColorPreset = InkColorPreset.HIGHLIGHT_YELLOW,
    val sizePreset: StrokeSizePreset = StrokeSizePreset.MEDIUM,
    val allowFingerDrawing: Boolean = false,
) {
    fun activeColorArgb(): Int = when (tool) {
        InkTool.HIGHLIGHTER -> {
            // Keep highlighter translucent even if user selects a solid color preset.
            val base = highlighterColor.argb
            (base and 0x00FFFFFF) or 0x66000000
        }
        else -> penColor.argb
    }

    fun toBrush(): Brush = when (tool) {
        InkTool.HIGHLIGHTER -> Brush.createWithColorIntArgb(
            family = StockBrushes.highlighter(),
            colorIntArgb = activeColorArgb(),
            size = sizePreset.highlighterSize,
            epsilon = BRUSH_EPSILON,
        )
        else -> Brush.createWithColorIntArgb(
            family = StockBrushes.pressurePen(),
            colorIntArgb = activeColorArgb(),
            size = sizePreset.penSize,
            epsilon = BRUSH_EPSILON,
        )
    }

    companion object {
        // Canonical page width is 1000 units; 0.25 gives crisp curves without bloated meshes.
        const val BRUSH_EPSILON = 0.25f
        const val FAMILY_PEN = 0
        const val FAMILY_HIGHLIGHTER = 1
    }
}
