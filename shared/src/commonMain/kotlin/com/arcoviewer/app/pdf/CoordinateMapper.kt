package com.arcoviewer.app.pdf

import kotlin.math.min

enum class ReadingMode {
    CONTINUOUS,
    SINGLE_PAGE,
}

data class PageDimensions(
    val width: Int,
    val height: Int,
) {
    val canonicalHeight: Float
        get() = CoordinateMapper.canonicalPageHeight(width, height)
}

/**
 * Canonical page coordinate space: width is always [CoordinateMapper.CANONICAL_PAGE_WIDTH] (1000f),
 * height is 1000f * (pageHeight / pageWidth). Keeps 1:1 aspect ratio for strokes independent of screen size.
 */
data class PageTransform(
    val scale: Float,
    val offsetX: Float,
    val offsetY: Float,
    val pageWidthCanonical: Float,
    val pageHeightCanonical: Float,
) {
    fun pageToViewX(pageX: Float): Float = pageX * scale + offsetX
    fun pageToViewY(pageY: Float): Float = pageY * scale + offsetY
    fun viewToPageX(viewX: Float): Float = (viewX - offsetX) / scale
    fun viewToPageY(viewY: Float): Float = (viewY - offsetY) / scale
}

data class ContinuousPageSlot(
    val pageIndex: Int,
    val topDocY: Float,
    val bottomDocY: Float,
    val canonicalHeight: Float,
)

object CoordinateMapper {
    const val CANONICAL_PAGE_WIDTH = 1000f
    const val MIN_ZOOM = 0.4f
    const val MAX_ZOOM = 4.0f
    const val CONTINUOUS_PAGE_GAP = 26f
    private const val MIN_VISIBLE_RATIO = 0.2f

    fun canonicalPageHeight(bitmapWidth: Int, bitmapHeight: Int): Float {
        if (bitmapWidth <= 0 || bitmapHeight <= 0) return CANONICAL_PAGE_WIDTH * 1.414f
        return CANONICAL_PAGE_WIDTH * (bitmapHeight.toFloat() / bitmapWidth.toFloat())
    }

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

        val cropCenterPageX = pageW * (cropRect.left + cropRect.right) * 0.5f
        val cropCenterPageY = pageH * (cropRect.top + cropRect.bottom) * 0.5f

        val baseOffsetX = viewWidth * 0.5f - cropCenterPageX * scale
        val baseOffsetY = viewHeight * 0.5f - cropCenterPageY * scale

        val pageViewW = pageW * scale
        val pageViewH = pageH * scale
        val maxPanX = (viewWidth * 0.5f + pageViewW * (0.5f - MIN_VISIBLE_RATIO)).coerceAtLeast(0f)
        val maxPanY = (viewHeight * 0.5f + pageViewH * (0.5f - MIN_VISIBLE_RATIO)).coerceAtLeast(0f)

        return PageTransform(
            scale = scale,
            offsetX = baseOffsetX + panX.coerceIn(-maxPanX, maxPanX),
            offsetY = baseOffsetY + panY.coerceIn(-maxPanY, maxPanY),
            pageWidthCanonical = pageW,
            pageHeightCanonical = pageH,
        )
    }

    fun buildContinuousLayout(pages: List<PageDimensions>): List<ContinuousPageSlot> {
        if (pages.isEmpty()) return emptyList()
        val slots = ArrayList<ContinuousPageSlot>(pages.size)
        var y = 0f
        for (i in pages.indices) {
            val h = pages[i].canonicalHeight
            slots.add(ContinuousPageSlot(i, y, y + h, h))
            y += h + CONTINUOUS_PAGE_GAP
        }
        return slots
    }

    fun continuousTotalHeight(slots: List<ContinuousPageSlot>): Float =
        slots.lastOrNull()?.bottomDocY ?: 0f

    fun computeContinuousPageTransform(
        slot: ContinuousPageSlot,
        viewWidth: Float,
        cropRect: CropRect,
        zoomScale: Float,
        panX: Float,
        scrollY: Float,
    ): PageTransform {
        val pageW = CANONICAL_PAGE_WIDTH
        val pageH = slot.canonicalHeight
        if (viewWidth <= 0f) {
            return PageTransform(1f, 0f, 0f, pageW, pageH)
        }

        val baseScale = viewWidth / (pageW * cropRect.width)
        val clampedZoom = zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val scale = baseScale * clampedZoom

        val cropCenterPageX = pageW * (cropRect.left + cropRect.right) * 0.5f
        val baseOffsetX = viewWidth * 0.5f - cropCenterPageX * scale

        val pageViewW = pageW * scale
        val maxPanX = (viewWidth * 0.5f + pageViewW * (0.5f - MIN_VISIBLE_RATIO)).coerceAtLeast(0f)
        val offsetX = baseOffsetX + panX.coerceIn(-maxPanX, maxPanX)
        val offsetY = slot.topDocY * scale - scrollY

        return PageTransform(
            scale = scale,
            offsetX = offsetX,
            offsetY = offsetY,
            pageWidthCanonical = pageW,
            pageHeightCanonical = pageH,
        )
    }

    fun minContinuousScrollY(viewHeight: Float): Float =
        -(viewHeight * 0.35f).coerceAtLeast(0f)

    fun maxContinuousScrollY(
        slots: List<ContinuousPageSlot>,
        viewWidth: Float,
        viewHeight: Float,
        cropRect: CropRect,
        zoomScale: Float,
    ): Float {
        if (slots.isEmpty() || viewWidth <= 0f) return 0f
        val baseScale = viewWidth / (CANONICAL_PAGE_WIDTH * cropRect.width)
        val scale = baseScale * zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val totalPx = continuousTotalHeight(slots) * scale
        return (totalPx - viewHeight * 0.35f).coerceAtLeast(0f)
    }
}
