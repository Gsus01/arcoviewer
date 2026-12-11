package com.arcoviewer.app.pdf

import kotlinx.serialization.Serializable
import kotlin.math.max
import kotlin.math.min

enum class ReadingMode {
    CONTINUOUS,
    SINGLE_PAGE,
}

@Serializable
enum class PagesPerView(val fixedCount: Int?, val label: String) {
    AUTO(null, "Auto"),
    ONE(1, "1"),
    TWO(2, "2"),
    THREE(3, "3"),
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
    val visibleLeftCanonical: Float = 0f,
    val visibleTopCanonical: Float = 0f,
    val visibleRightCanonical: Float = pageWidthCanonical,
    val visibleBottomCanonical: Float = pageHeightCanonical,
) {
    val hasCustomVisibleClip: Boolean
        get() = visibleLeftCanonical > 0.5f ||
            visibleTopCanonical > 0.5f ||
            visibleRightCanonical < pageWidthCanonical - 0.5f ||
            visibleBottomCanonical < pageHeightCanonical - 0.5f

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
    val colIndex: Int = 0,
    val columns: Int = 1,
)

data class PageNavPosition(
    val pageIndex: Int,
    val halfTurnStep: Int = 0,
) {
    val halfTurnActive: Boolean get() = halfTurnStep > 0
}

data class VisibleSpreadPage(
    val slotIndex: Int,
    val pageIndex: Int,
    val isPreTurned: Boolean,
)

/**
 * Shared multi-page & rolling half-turn navigation logic used by both Desktop and Android viewers.
 */
object SpreadNavigation {

    /**
     * Resolves the ordered left-to-right pages visible in [ReadingMode.SINGLE_PAGE] mode.
     * When [columns] >= 2 and [halfTurnStep] > 0, the leftmost [halfTurnStep] slots pre-advance
     * to the upcoming spread (rolling half-turn: `[0, 1]` -> `[2, 1]` -> `[2, 3]`).
     */
    fun visibleSpreadPages(
        pageIndex: Int,
        halfTurnStep: Int,
        columns: Int,
        pageCount: Int,
    ): List<VisibleSpreadPage> {
        if (pageCount <= 0) return emptyList()
        val cols = columns.coerceAtLeast(1)
        val safeStart = pageIndex.coerceIn(0, pageCount - 1)
        if (cols == 1) {
            return listOf(VisibleSpreadPage(slotIndex = 0, pageIndex = safeStart, isPreTurned = false))
        }
        val clampedStep = halfTurnStep.coerceIn(0, cols - 1)
        val result = ArrayList<VisibleSpreadPage>(cols)
        for (slot in 0 until cols) {
            val baseIdx = safeStart + slot
            if (baseIdx >= pageCount) break
            val nextIdx = baseIdx + cols
            if (slot < clampedStep && nextIdx < pageCount) {
                result.add(VisibleSpreadPage(slotIndex = slot, pageIndex = nextIdx, isPreTurned = true))
            } else {
                result.add(VisibleSpreadPage(slotIndex = slot, pageIndex = baseIdx, isPreTurned = false))
            }
        }
        return result
    }

    /**
     * Steps forward ([delta] > 0) or backward ([delta] < 0) in [ReadingMode.SINGLE_PAGE] mode,
     * supporting 1-page vertical half-turns, multi-page rolling pre-turns, and normal spread jumps.
     */
    fun step(
        currentPageIndex: Int,
        currentHalfTurnStep: Int,
        delta: Int,
        columns: Int,
        pageCount: Int,
        halfPageTurnEnabled: Boolean,
    ): PageNavPosition {
        if (pageCount <= 0) return PageNavPosition(0, 0)
        val cols = columns.coerceAtLeast(1)
        val maxPage = pageCount - 1
        val cur = currentPageIndex.coerceIn(0, maxPage)
        val maxStep = if (cols == 1) 1 else cols - 1
        val step = currentHalfTurnStep.coerceIn(0, maxStep)

        if (delta == 0) return PageNavPosition(cur, step)

        if (!halfPageTurnEnabled) {
            return if (delta > 0) {
                val next = cur + cols
                if (next <= maxPage) PageNavPosition(next, 0) else PageNavPosition(cur, 0)
            } else {
                PageNavPosition((cur - cols).coerceAtLeast(0), 0)
            }
        }

        if (cols == 1) {
            return if (delta > 0) {
                if (step == 0 && cur + 1 <= maxPage) {
                    PageNavPosition(cur, 1)
                } else if (step > 0) {
                    PageNavPosition((cur + 1).coerceAtMost(maxPage), 0)
                } else {
                    PageNavPosition(cur, 0)
                }
            } else {
                if (step > 0) {
                    PageNavPosition(cur, 0)
                } else {
                    PageNavPosition((cur - 1).coerceAtLeast(0), 0)
                }
            }
        }

        // Multi-page rolling half-turn (cols >= 2)
        if (delta > 0) {
            val nextSpreadStart = cur + cols
            if (nextSpreadStart > maxPage) {
                return PageNavPosition(cur, 0)
            }
            val nextSpreadCount = (pageCount - nextSpreadStart).coerceAtMost(cols)
            return if (step < nextSpreadCount && step + 1 < cols) {
                PageNavPosition(cur, step + 1)
            } else {
                PageNavPosition(nextSpreadStart, 0)
            }
        } else {
            return if (step > 0) {
                PageNavPosition(cur, step - 1)
            } else {
                PageNavPosition((cur - cols).coerceAtLeast(0), 0)
            }
        }
    }

    /**
     * Returns the visible page indices for the current reading mode, aligning to row boundaries
     * in multi-column [ReadingMode.CONTINUOUS] mode so indicators and clear actions always agree.
     */
    fun visiblePages(
        readingMode: ReadingMode,
        pageIndex: Int,
        halfTurnStep: Int,
        columns: Int,
        pageCount: Int,
    ): List<Int> {
        if (pageCount <= 0) return emptyList()
        val cols = columns.coerceAtLeast(1)
        if (readingMode == ReadingMode.SINGLE_PAGE) {
            return visibleSpreadPages(pageIndex, halfTurnStep, cols, pageCount).map { it.pageIndex }
        }
        val safeStart = pageIndex.coerceIn(0, pageCount - 1)
        if (cols == 1) return listOf(safeStart)
        val rowStart = (safeStart / cols) * cols
        val rowEnd = (rowStart + cols).coerceAtMost(pageCount)
        return (rowStart until rowEnd).toList()
    }

    /**
     * Returns all page indices that should be preloaded for smooth turns around the current position.
     */
    fun pagesToPreload(
        pageIndex: Int,
        halfTurnStep: Int,
        columns: Int,
        pageCount: Int,
    ): List<Int> {
        if (pageCount <= 0) return emptyList()
        val cols = columns.coerceAtLeast(1)
        val safeStart = pageIndex.coerceIn(0, pageCount - 1)
        val set = LinkedHashSet<Int>()
        for (v in visibleSpreadPages(safeStart, halfTurnStep, cols, pageCount)) {
            set.add(v.pageIndex)
        }
        // Preload upcoming spread + previous spread for instant page turns
        for (i in safeStart until (safeStart + cols * 2).coerceAtMost(pageCount)) {
            set.add(i)
        }
        for (i in (safeStart - cols).coerceAtLeast(0) until safeStart) {
            set.add(i)
        }
        return set.toList()
    }

    fun formatPageLabel(
        readingMode: ReadingMode,
        pageIndex: Int,
        halfTurnStep: Int,
        columns: Int,
        pageCount: Int,
    ): String {
        if (pageCount <= 0) return "0 / 0"
        val cols = columns.coerceAtLeast(1)
        val safeStart = pageIndex.coerceIn(0, pageCount - 1)
        if (readingMode == ReadingMode.SINGLE_PAGE) {
            if (cols == 1) {
                return if (halfTurnStep > 0 && safeStart + 1 < pageCount) {
                    "${safeStart + 1}→${safeStart + 2} / $pageCount"
                } else {
                    "${safeStart + 1} / $pageCount"
                }
            }
            val visible = visibleSpreadPages(safeStart, halfTurnStep, cols, pageCount)
            if (visible.size <= 1) return "${safeStart + 1} / $pageCount"
            val anyPreTurned = visible.any { it.isPreTurned }
            return if (anyPreTurned) {
                val nums = visible.joinToString(" | ") { "${it.pageIndex + 1}" }
                "$nums / $pageCount"
            } else {
                "${visible.first().pageIndex + 1}–${visible.last().pageIndex + 1} / $pageCount"
            }
        }
        if (cols <= 1) return "${safeStart + 1} / $pageCount"
        val rowStart = (safeStart / cols) * cols
        val rowEnd = (rowStart + cols - 1).coerceAtMost(pageCount - 1)
        return if (rowStart == rowEnd) {
            "${rowStart + 1} / $pageCount"
        } else {
            "${rowStart + 1}–${rowEnd + 1} / $pageCount"
        }
    }
}

object CoordinateMapper {
    const val CANONICAL_PAGE_WIDTH = 1000f
    const val MIN_ZOOM = 0.4f
    const val MAX_ZOOM = 4.0f
    const val CONTINUOUS_PAGE_GAP = 26f
    const val SPREAD_PAGE_GAP = 24f
    const val MAX_AUTO_CONTINUOUS_COLUMNS = 4
    private const val MIN_VISIBLE_RATIO = 0.2f

    /**
     * Computes a zoom-driven continuous scale for [PagesPerView.AUTO] so page size scales smoothly
     * without jumping when columns reflow (`1 ↔ 2 ↔ 3 ↔ 4`). At `zoomScale = 1f`, each page fits
     * full-height on landscape/desktop screens (fitting 2+ side-by-side) and full-width on portrait screens.
     */
    fun computeAutoContinuousScale(
        viewWidth: Float,
        viewHeight: Float,
        cropRect: CropRect,
        zoomScale: Float,
        referenceCanonicalHeight: Float = CANONICAL_PAGE_WIDTH * 1.414f,
    ): Float {
        if (viewWidth <= 0f || viewHeight <= 0f) return 1f
        val pageCropW = (CANONICAL_PAGE_WIDTH * cropRect.width).coerceAtLeast(1f)
        val pageCropH = (referenceCanonicalHeight.coerceAtLeast(100f) * cropRect.height).coerceAtLeast(1f)
        val baseScale = min(viewWidth / pageCropW, viewHeight / pageCropH)
        return baseScale * zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
    }

    /**
     * Computes how many pages fit side-by-side in [ReadingMode.CONTINUOUS] auto-layout mode at the
     * current [zoomScale] and viewport size. Zooming in smoothly wraps to fewer columns; zooming out
     * pulls more pages into each row (up to [MAX_AUTO_CONTINUOUS_COLUMNS]).
     */
    fun computeAutoContinuousColumns(
        viewWidth: Float,
        viewHeight: Float,
        cropRect: CropRect,
        zoomScale: Float,
        pageCount: Int,
        referenceCanonicalHeight: Float = CANONICAL_PAGE_WIDTH * 1.414f,
    ): Int {
        if (viewWidth <= 0f || viewHeight <= 0f || pageCount <= 1) return 1
        val scale = computeAutoContinuousScale(viewWidth, viewHeight, cropRect, zoomScale, referenceCanonicalHeight)
        val pageViewW = CANONICAL_PAGE_WIDTH * cropRect.width * scale
        if (pageViewW <= 1f) return 1
        val gapPx = SPREAD_PAGE_GAP * scale
        val fitted = ((viewWidth + gapPx) / (pageViewW + gapPx)).toInt()
        return fitted.coerceIn(1, pageCount.coerceAtMost(MAX_AUTO_CONTINUOUS_COLUMNS))
    }

    /**
     * Resolves how many pages to place side-by-side for [mode] on a viewport of [widthDp] x [heightDp].
     * Phones (smallest dimension < 550dp) always stay on 1 page in [PagesPerView.AUTO] so landscape
     * phones never cram unreadable micro-pages.
     */
    fun resolvePageColumns(
        mode: PagesPerView,
        widthDp: Float,
        heightDp: Float,
        pageCount: Int,
    ): Int {
        val maxCols = pageCount.coerceAtLeast(1)
        mode.fixedCount?.let { return it.coerceIn(1, maxCols) }
        if (widthDp <= 0f || heightDp <= 0f) return 1
        if (min(widthDp, heightDp) < 550f) return 1
        val aspect = widthDp / heightDp
        val desired = when {
            aspect >= 2.05f && widthDp >= 1200f -> 3
            aspect >= 1.18f && widthDp >= 720f -> 2
            else -> 1
        }
        return desired.coerceIn(1, maxCols)
    }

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

    /**
     * Computes side-by-side [PageTransform]s for 1..N pages in [ReadingMode.SINGLE_PAGE] spread mode.
     * Single-page calls delegate identically to [computePageTransform].
     */
    fun computeSpreadPageTransforms(
        pages: List<Pair<Int, PageDimensions>>,
        viewWidth: Float,
        viewHeight: Float,
        cropRectOf: (pageIndex: Int) -> CropRect,
        zoomScale: Float = 1f,
        panX: Float = 0f,
        panY: Float = 0f,
    ): List<Pair<Int, PageTransform>> {
        if (pages.isEmpty()) return emptyList()
        if (pages.size == 1) {
            val (idx, dims) = pages[0]
            return listOf(
                idx to computePageTransform(
                    viewWidth = viewWidth,
                    viewHeight = viewHeight,
                    bitmapWidth = dims.width,
                    bitmapHeight = dims.height,
                    cropRect = cropRectOf(idx),
                    zoomScale = zoomScale,
                    panX = panX,
                    panY = panY,
                ),
            )
        }
        if (viewWidth <= 0f || viewHeight <= 0f) {
            return pages.map { (idx, dims) ->
                idx to PageTransform(1f, 0f, 0f, CANONICAL_PAGE_WIDTH, dims.canonicalHeight)
            }
        }

        val pageW = CANONICAL_PAGE_WIDTH
        var totalCropW = SPREAD_PAGE_GAP * (pages.size - 1)
        var maxCropH = 0f
        val crops = ArrayList<CropRect>(pages.size)
        val heights = FloatArray(pages.size)
        for (i in pages.indices) {
            val (idx, dims) = pages[i]
            val crop = cropRectOf(idx)
            val h = dims.canonicalHeight
            crops.add(crop)
            heights[i] = h
            totalCropW += pageW * crop.width
            maxCropH = max(maxCropH, h * crop.height)
        }

        val baseScale = min(viewWidth / totalCropW.coerceAtLeast(1f), viewHeight / maxCropH.coerceAtLeast(1f))
        val scale = baseScale * zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val spreadViewW = totalCropW * scale
        val spreadViewH = maxCropH * scale
        val maxPanX = (viewWidth * 0.5f + spreadViewW * (0.5f - MIN_VISIBLE_RATIO)).coerceAtLeast(0f)
        val maxPanY = (viewHeight * 0.5f + spreadViewH * (0.5f - MIN_VISIBLE_RATIO)).coerceAtLeast(0f)

        var cursorX = viewWidth * 0.5f - spreadViewW * 0.5f + panX.coerceIn(-maxPanX, maxPanX)
        val centerY = viewHeight * 0.5f + panY.coerceIn(-maxPanY, maxPanY)

        val result = ArrayList<Pair<Int, PageTransform>>(pages.size)
        for (i in pages.indices) {
            val idx = pages[i].first
            val crop = crops[i]
            val h = heights[i]
            val cropW = pageW * crop.width
            val offsetX = cursorX - pageW * crop.left * scale
            val cropCenterPageY = h * (crop.top + crop.bottom) * 0.5f
            val offsetY = centerY - cropCenterPageY * scale
            result.add(
                idx to PageTransform(
                    scale = scale,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    pageWidthCanonical = pageW,
                    pageHeightCanonical = h,
                    visibleLeftCanonical = pageW * crop.left,
                    visibleTopCanonical = h * crop.top,
                    visibleRightCanonical = pageW * crop.right,
                    visibleBottomCanonical = h * crop.bottom,
                ),
            )
            cursorX += (cropW + SPREAD_PAGE_GAP) * scale
        }
        return result
    }

    /**
     * Maps a viewport point ([viewX], [viewY]) to the page containing it, or the nearest page
     * when the pointer lands inside the narrow gap between side-by-side pages.
     */
    fun findHitPage(
        viewX: Float,
        viewY: Float,
        candidates: List<Pair<Int, PageTransform>>,
    ): Pair<Int, PageTransform>? {
        if (candidates.isEmpty()) return null
        var best: Pair<Int, PageTransform>? = null
        var bestDistSq = Float.MAX_VALUE
        for (candidate in candidates) {
            val tf = candidate.second
            val left = tf.pageToViewX(tf.visibleLeftCanonical)
            val top = tf.pageToViewY(tf.visibleTopCanonical)
            val right = tf.pageToViewX(tf.visibleRightCanonical)
            val bottom = tf.pageToViewY(tf.visibleBottomCanonical)
            if (viewX in left..right && viewY in top..bottom) {
                return candidate
            }
            val dx = viewX - viewX.coerceIn(left, right)
            val dy = viewY - viewY.coerceIn(top, bottom)
            val distSq = dx * dx + dy * dy
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                best = candidate
            }
        }
        return best
    }

    fun buildContinuousLayout(
        pages: List<PageDimensions>,
        columns: Int = 1,
    ): List<ContinuousPageSlot> {
        if (pages.isEmpty()) return emptyList()
        val cols = columns.coerceAtLeast(1)
        val slots = ArrayList<ContinuousPageSlot>(pages.size)
        var y = 0f
        var rowStart = 0
        while (rowStart < pages.size) {
            val rowEnd = min(rowStart + cols, pages.size)
            var rowHeight = 0f
            for (i in rowStart until rowEnd) {
                rowHeight = max(rowHeight, pages[i].canonicalHeight)
            }
            for (i in rowStart until rowEnd) {
                val h = pages[i].canonicalHeight
                slots.add(
                    ContinuousPageSlot(
                        pageIndex = i,
                        topDocY = y,
                        bottomDocY = y + h,
                        canonicalHeight = h,
                        colIndex = i - rowStart,
                        columns = cols,
                    ),
                )
            }
            y += rowHeight + CONTINUOUS_PAGE_GAP
            rowStart = rowEnd
        }
        return slots
    }

    fun continuousTotalHeight(slots: List<ContinuousPageSlot>): Float =
        slots.maxOfOrNull { it.bottomDocY } ?: 0f

    fun computeContinuousPageTransform(
        slot: ContinuousPageSlot,
        viewWidth: Float,
        cropRect: CropRect,
        zoomScale: Float,
        panX: Float,
        scrollY: Float,
        explicitScale: Float? = null,
    ): PageTransform {
        val pageW = CANONICAL_PAGE_WIDTH
        val pageH = slot.canonicalHeight
        if (viewWidth <= 0f) {
            return PageTransform(1f, 0f, 0f, pageW, pageH)
        }

        val cols = slot.columns.coerceAtLeast(1)
        val clampedZoom = zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val offsetY: Float
        val scale: Float
        val offsetX: Float

        if (cols == 1) {
            scale = explicitScale ?: ((viewWidth / (pageW * cropRect.width)) * clampedZoom)
            val cropCenterPageX = pageW * (cropRect.left + cropRect.right) * 0.5f
            val baseOffsetX = viewWidth * 0.5f - cropCenterPageX * scale
            val pageViewW = pageW * scale
            val maxPanX = (viewWidth * 0.5f + pageViewW * (0.5f - MIN_VISIBLE_RATIO)).coerceAtLeast(0f)
            offsetX = baseOffsetX + panX.coerceIn(-maxPanX, maxPanX)
            offsetY = slot.topDocY * scale - scrollY
        } else {
            val cropW = pageW * cropRect.width
            val totalRowCropW = cols * cropW + (cols - 1) * SPREAD_PAGE_GAP
            scale = explicitScale ?: ((viewWidth / totalRowCropW.coerceAtLeast(1f)) * clampedZoom)
            val rowViewW = totalRowCropW * scale
            val maxPanX = (viewWidth * 0.5f + rowViewW * (0.5f - MIN_VISIBLE_RATIO)).coerceAtLeast(0f)
            val rowLeft = viewWidth * 0.5f - rowViewW * 0.5f + panX.coerceIn(-maxPanX, maxPanX)
            val colLeft = rowLeft + slot.colIndex * (cropW + SPREAD_PAGE_GAP) * scale
            offsetX = colLeft - pageW * cropRect.left * scale
            offsetY = slot.topDocY * scale - scrollY
        }

        return PageTransform(
            scale = scale,
            offsetX = offsetX,
            offsetY = offsetY,
            pageWidthCanonical = pageW,
            pageHeightCanonical = pageH,
            visibleLeftCanonical = if (cols >= 2) pageW * cropRect.left else 0f,
            visibleRightCanonical = if (cols >= 2) pageW * cropRect.right else pageW,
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
        explicitScale: Float? = null,
    ): Float {
        if (slots.isEmpty() || viewWidth <= 0f) return 0f
        val cols = slots.first().columns.coerceAtLeast(1)
        val totalRowCropW = cols * CANONICAL_PAGE_WIDTH * cropRect.width + (cols - 1) * SPREAD_PAGE_GAP
        val scale = explicitScale ?: ((viewWidth / totalRowCropW.coerceAtLeast(1f)) * zoomScale.coerceIn(MIN_ZOOM, MAX_ZOOM))
        val totalPx = continuousTotalHeight(slots) * scale
        return (totalPx - viewHeight * 0.35f).coerceAtLeast(0f)
    }
}
