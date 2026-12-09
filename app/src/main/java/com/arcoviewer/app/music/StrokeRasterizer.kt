package com.arcoviewer.app.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import kotlin.math.max
import kotlin.math.min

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

/**
 * Rasterizes one or more Jetpack Ink strokes into the exact 64x64 grayscale float32 format
 * expected by `music_symbols.tflite` (mirrors `ml/train_music_symbols.py`).
 */
object StrokeRasterizer {
    const val INPUT_SIZE = 64
    private const val TARGET_SPAN = 46.0f
    private const val STROKE_WIDTH_PX = 2.7f

    fun extractPoints(stroke: Stroke): List<Point2D> {
        val count = stroke.inputs.size
        if (count <= 0) return emptyList()
        val pts = ArrayList<Point2D>(count)
        val scratch = StrokeInput()
        for (i in 0 until count) {
            stroke.inputs.populate(i, scratch)
            pts.add(Point2D(scratch.x, scratch.y))
        }
        return pts
    }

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

    fun rasterizeToFloatArray(
        strokePolylines: List<List<Point2D>>,
        bounds: StrokeGroupBounds,
    ): FloatArray {
        val scale = TARGET_SPAN / max(bounds.width, bounds.height)
        val cx = bounds.centerX
        val cy = bounds.centerY

        val bitmap = Bitmap.createBitmap(INPUT_SIZE, INPUT_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = STROKE_WIDTH_PX
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        val path = Path()
        for (poly in strokePolylines) {
            if (poly.isEmpty()) continue
            if (poly.size == 1) {
                val px = (poly[0].x - cx) * scale + 32f
                val py = (poly[0].y - cy) * scale + 32f
                canvas.drawCircle(px, py, STROKE_WIDTH_PX * 0.55f, dotPaint)
                continue
            }
            path.reset()
            val firstX = (poly[0].x - cx) * scale + 32f
            val firstY = (poly[0].y - cy) * scale + 32f
            path.moveTo(firstX, firstY)
            for (i in 1 until poly.size) {
                val px = (poly[i].x - cx) * scale + 32f
                val py = (poly[i].y - cy) * scale + 32f
                path.lineTo(px, py)
            }
            canvas.drawPath(path, paint)
        }

        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        bitmap.getPixels(pixels, 0, INPUT_SIZE, 0, 0, INPUT_SIZE, INPUT_SIZE)
        bitmap.recycle()

        val out = FloatArray(INPUT_SIZE * INPUT_SIZE)
        for (i in pixels.indices) {
            // White-on-black grayscale: red channel equals luminance.
            out[i] = ((pixels[i] shr 16) and 0xFF) / 255.0f
        }
        return out
    }

    /**
     * Checks whether a newly drawn stroke belongs spatially to the currently accumulating symbol group
     * (e.g., dot under fermata, second stroke of ∏ / #, or 'f' next to 'm' in mf).
     */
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
