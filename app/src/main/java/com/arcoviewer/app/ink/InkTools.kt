package com.arcoviewer.app.ink

import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes

enum class InkTool {
    PEN,
    HIGHLIGHTER,
    ERASER,
}

data class InkToolState(
    val tool: InkTool = InkTool.PEN,
    val lastDrawTool: InkTool = InkTool.PEN,
    val penColorArgb: Int = COLOR_GRAPHITE,
    val highlighterColorArgb: Int = COLOR_HIGHLIGHT_YELLOW,
    val penSize: Float = 4.0f,
    val highlighterSize: Float = 24.0f,
    val allowFingerDrawing: Boolean = false,
) {
    val activeColorArgb: Int
        get() = when (tool) {
            InkTool.HIGHLIGHTER -> (highlighterColorArgb and 0x00FFFFFF) or 0x66000000
            else -> penColorArgb or 0xFF000000.toInt()
        }

    val activeSize: Float
        get() = if (tool == InkTool.HIGHLIGHTER) highlighterSize else penSize

    fun withTool(next: InkTool): InkToolState = copy(
        tool = next,
        lastDrawTool = if (next == InkTool.ERASER) lastDrawTool else next,
    )

    fun toggleEraser(): InkToolState = if (tool == InkTool.ERASER) {
        copy(tool = lastDrawTool)
    } else {
        copy(tool = InkTool.ERASER, lastDrawTool = tool)
    }

    fun togglePenHighlighter(): InkToolState = when (tool) {
        InkTool.HIGHLIGHTER -> withTool(InkTool.PEN)
        else -> withTool(InkTool.HIGHLIGHTER)
    }

    fun withActiveColor(opaqueRgb: Int): InkToolState = if (tool == InkTool.HIGHLIGHTER) {
        copy(highlighterColorArgb = (opaqueRgb and 0x00FFFFFF) or 0x66000000)
    } else {
        copy(tool = InkTool.PEN, lastDrawTool = InkTool.PEN, penColorArgb = opaqueRgb or 0xFF000000.toInt())
    }

    fun withActiveSize(size: Float): InkToolState = if (tool == InkTool.HIGHLIGHTER) {
        copy(highlighterSize = size.coerceIn(MIN_HIGHLIGHTER_SIZE, MAX_HIGHLIGHTER_SIZE))
    } else {
        copy(penSize = size.coerceIn(MIN_PEN_SIZE, MAX_PEN_SIZE))
    }

    fun toBrush(): Brush = when (tool) {
        InkTool.HIGHLIGHTER -> Brush.createWithColorIntArgb(
            family = StockBrushes.highlighter(),
            colorIntArgb = activeColorArgb,
            size = highlighterSize,
            epsilon = BRUSH_EPSILON,
        )
        else -> Brush.createWithColorIntArgb(
            family = StockBrushes.pressurePen(),
            colorIntArgb = activeColorArgb,
            size = penSize,
            epsilon = BRUSH_EPSILON,
        )
    }

    companion object {
        const val BRUSH_EPSILON = 0.25f
        const val FAMILY_PEN = 0
        const val FAMILY_HIGHLIGHTER = 1

        const val MIN_PEN_SIZE = 1.2f
        const val MAX_PEN_SIZE = 12.0f
        const val MIN_HIGHLIGHTER_SIZE = 10.0f
        const val MAX_HIGHLIGHTER_SIZE = 48.0f

        const val COLOR_GRAPHITE = 0xFF1A1A1A.toInt()
        const val COLOR_DIRECTOR_RED = 0xFFD32F2F.toInt()
        const val COLOR_COBALT = 0xFF1565C0.toInt()
        const val COLOR_HIGHLIGHT_YELLOW = 0x66FFEB3B.toInt()
        const val COLOR_HIGHLIGHT_GREEN = 0x664CAF50.toInt()
        const val COLOR_HIGHLIGHT_PINK = 0x66FF4081.toInt()

        val PEN_QUICK_COLORS = listOf(COLOR_GRAPHITE, COLOR_DIRECTOR_RED, COLOR_COBALT)
        val HIGHLIGHTER_QUICK_COLORS = listOf(COLOR_HIGHLIGHT_YELLOW, COLOR_HIGHLIGHT_GREEN, COLOR_HIGHLIGHT_PINK)
    }
}
