package com.arcoviewer.app.pdf

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.max
import kotlin.math.min

/**
 * Normalized crop rectangle in [0f, 1f] page coordinates.
 */
data class CropRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0.01f)
    val height: Float get() = (bottom - top).coerceAtLeast(0.01f)

    companion object {
        val FULL = CropRect(0f, 0f, 1f, 1f)
    }
}

object MarginCropper {
    private const val WHITE_THRESHOLD = 242
    private const val MIN_CROP_SPAN = 0.25f

    /**
     * Scans a rendered page bitmap to trim blank white margins around sheet music.
     */
    fun computeCropRect(
        bitmap: Bitmap,
        paddingFraction: Float = 0.02f,
        sampleStep: Int = 4,
    ): CropRect {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0 || bitmap.isRecycled) return CropRect.FULL

        // Scan row-by-row (~6 KB buffer) instead of allocating a full-page IntArray (~20-32 MB).
        val step = sampleStep.coerceAtLeast(1)
        val row = IntArray(w)
        var cachedRowY = -1

        return computeCropRect(
            width = w,
            height = h,
            paddingFraction = paddingFraction,
            sampleStep = step,
        ) { x, y ->
            if (y != cachedRowY) {
                bitmap.getPixels(row, 0, w, 0, y, w, 1)
                cachedRowY = y
            }
            val argb = row[x]
            val r = Color.red(argb)
            val g = Color.green(argb)
            val b = Color.blue(argb)
            r < WHITE_THRESHOLD || g < WHITE_THRESHOLD || b < WHITE_THRESHOLD
        }
    }

    /**
     * Pure algorithm split out for fast JVM unit testing.
     */
    fun computeCropRect(
        width: Int,
        height: Int,
        paddingFraction: Float = 0.02f,
        sampleStep: Int = 4,
        isContentPixel: (x: Int, y: Int) -> Boolean,
    ): CropRect {
        if (width <= 0 || height <= 0) return CropRect.FULL
        val step = sampleStep.coerceAtLeast(1)

        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1

        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                if (isContentPixel(x, y)) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += step
            }
            y += step
        }

        if (maxX < minX || maxY < minY) return CropRect.FULL

        var left = (minX.toFloat() / width - paddingFraction).coerceIn(0f, 1f)
        var top = (minY.toFloat() / height - paddingFraction).coerceIn(0f, 1f)
        var right = ((maxX + step).toFloat() / width + paddingFraction).coerceIn(0f, 1f)
        var bottom = ((maxY + step).toFloat() / height + paddingFraction).coerceIn(0f, 1f)

        // Guard against pages with only a tiny page number or single symbol.
        if (right - left < MIN_CROP_SPAN) {
            val center = (left + right) * 0.5f
            left = max(0f, center - MIN_CROP_SPAN * 0.5f)
            right = min(1f, left + MIN_CROP_SPAN)
            left = max(0f, right - MIN_CROP_SPAN)
        }
        if (bottom - top < MIN_CROP_SPAN) {
            val center = (top + bottom) * 0.5f
            top = max(0f, center - MIN_CROP_SPAN * 0.5f)
            bottom = min(1f, top + MIN_CROP_SPAN)
            top = max(0f, bottom - MIN_CROP_SPAN)
        }

        return CropRect(left, top, right, bottom)
    }
}
