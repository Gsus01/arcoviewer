package com.arcoviewer.app.pdf

import android.graphics.Matrix
import kotlin.math.min

/**
 * Canonical page coordinate space: width is always [CANONICAL_PAGE_WIDTH] (1000f),
 * height is 1000f * (pageHeight / pageWidth). This keeps 1:1 aspect ratio for Ink brushes
 * while staying completely independent of screen size, zoom, and margin crop.
 */
data class PageTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val pageWidthCanonical: Float,
    val pageHeightCanonical: Float,
) {
    fun toPageToViewMatrix(out: Matrix = Matrix()): Matrix {
        out.reset()
        out.setScale(scale, scale)
        out.postTranslate(offsetX, offsetY)
        return out
    }

    fun toViewToPageMatrix(out: Matrix = Matrix()): Matrix {
        val pageToView = toPageToViewMatrix()
        if (!pageToView.invert(out)) {
            out.reset()
        }
        return out
    }

    fun pageToViewX(pageX: Float): Float = pageX * scale + offsetX
    fun pageToViewY(pageY: Float): Float = pageY * scale + offsetY
    fun viewToPageX(viewX: Float): Float = (viewX - offsetX) / scale
    fun viewToPageY(viewY: Float): Float = (viewY - offsetY) / scale
}

object CoordinateMapper {
    const val CANONICAL_PAGE_WIDTH = 1000f
    const val MIN_ZOOM = 0.4f
    const val MAX_ZOOM = 4.0f

    fun canonicalPageHeight(bitmapWidth: Int, bitmapHeight: Int): Float {
        if (bitmapWidth <= 0 || bitmapHeight <= 0) return CANONICAL_PAGE_WIDTH * 1.414f
        return CANONICAL_PAGE_WIDTH * (bitmapHeight.toFloat() / bitmapWidth.toFloat())
    }

    /**
     * Computes transform mapping canonical page coordinates into view pixel coordinates,
     * fitting [cropRect] inside the viewport and applying user [zoomScale] and [panX]/[panY].
     */
    fun computePageTransform(
        viewWidth: Float,
        viewHeight: Float,
        bitmapWidth: Int,
        bitmapHeight: Int,
        cropRect: CropRect,
        zoomScale: Float = 1f,
        panX: Float = 0f,
        panY: Float = 0f,
    ): PageTransform {
        val pageW = CANONICAL_PAGE_WIDTH
        val pageH = canonicalPageHeight(bitmapWidth, bitmapHeight)
        if (viewWidth <= 0f || viewHeight <= 0f) {
            return PageTransform(1f, 0f, 0f, pageW, pageH)
        }

        val cropW = pageW * cropRect.width
        val cropH = pageH * cropRect.height
        val baseScale = min(viewWidth / cropW, viewHeight / cropH)
        val clampedZoom = zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val scale = baseScale * clampedZoom

        // Center the cropped region in the viewport before applying user pan.
        val cropCenterPageX = pageW * (cropRect.left + cropRect.right) * 0.5f
        val cropCenterPageY = pageH * (cropRect.top + cropRect.bottom) * 0.5f

        val baseOffsetX = viewWidth * 0.5f - cropCenterPageX * scale
        val baseOffsetY = viewHeight * 0.5f - cropCenterPageY * scale

        val scaledCropW = cropW * scale
        val scaledCropH = cropH * scale
        val maxPanX = ((scaledCropW - viewWidth) * 0.5f).coerceAtLeast(0f)
        val maxPanY = ((scaledCropH - viewHeight) * 0.5f).coerceAtLeast(0f)

        val clampedPanX = panX.coerceIn(-maxPanX, maxPanX)
        val clampedPanY = panY.coerceIn(-maxPanY, maxPanY)

        return PageTransform(
            scale = scale,
            offsetX = baseOffsetX + clampedPanX,
            offsetY = baseOffsetY + clampedPanY,
            pageWidthCanonical = pageW,
            pageHeightCanonical = pageH,
        )
    }
}
