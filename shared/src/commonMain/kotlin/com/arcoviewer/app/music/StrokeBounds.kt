package com.arcoviewer.app.music

import kotlin.math.max

data class StrokeGroupBounds(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
) {
    val width: Float get() = max(maxX - minX, 1f)
    val height: Float get() = max(maxY - minY, 1f)
    val centerX: Float get() = 0.5f * (minX + maxX)
    val centerY: Float get() = 0.5f * (minY + maxY)
}

data class RectBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

data class SymbolVectorContour(
    val points: List<Point2D>,
    val closed: Boolean,
)

data class SymbolVectorGeometry(
    val contours: List<SymbolVectorContour>,
    val isFilled: Boolean,
    val strokeWidth: Float,
    val bounds: RectBounds,
)

interface SymbolVectorProvider {
    fun buildVectorGeometry(symbol: MusicSymbolAnnotation): SymbolVectorGeometry?
}

object StrokeGrouping {
    fun computeBounds(strokePolylines: List<List<Point2D>>): StrokeGroupBounds? {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        var any = false
        for (poly in strokePolylines) {
            for (pt in poly) {
                any = true
                if (pt.x < minX) minX = pt.x
                if (pt.x > maxX) maxX = pt.x
                if (pt.y < minY) minY = pt.y
                if (pt.y > maxY) maxY = pt.y
            }
        }
        return if (any) StrokeGroupBounds(minX, minY, maxX, maxY) else null
    }

    fun isSpatiallyClose(
        groupBounds: StrokeGroupBounds,
        newStrokeBounds: StrokeGroupBounds,
    ): Boolean {
        val refSize = max(max(groupBounds.width, groupBounds.height), max(newStrokeBounds.width, newStrokeBounds.height))
            .coerceIn(22f, 110f)
        val padX = refSize * 0.85f
        val padY = refSize * 0.65f
        val expandedMinX = groupBounds.minX - padX
        val expandedMaxX = groupBounds.maxX + padX
        val expandedMinY = groupBounds.minY - padY
        val expandedMaxY = groupBounds.maxY + padY
        return newStrokeBounds.maxX >= expandedMinX &&
            newStrokeBounds.minX <= expandedMaxX &&
            newStrokeBounds.maxY >= expandedMinY &&
            newStrokeBounds.minY <= expandedMaxY
    }
}
