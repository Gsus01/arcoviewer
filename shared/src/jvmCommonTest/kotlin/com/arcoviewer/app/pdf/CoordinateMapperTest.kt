package com.arcoviewer.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateMapperTest {

    @Test
    fun roundTripsPageAndViewCoordinatesWithCropAndZoom() {
        val crop = CropRect(left = 0.1f, top = 0.15f, right = 0.9f, bottom = 0.85f)
        val transform = CoordinateMapper.computePageTransform(
            viewWidth = 1800f,
            viewHeight = 2880f,
            bitmapWidth = 1000,
            bitmapHeight = 1414,
            cropRect = crop,
            zoomScale = 2f,
            panX = 120f,
            panY = -80f,
        )

        val pageX = 432.5f
        val pageY = 789.25f
        val viewX = transform.pageToViewX(pageX)
        val viewY = transform.pageToViewY(pageY)

        assertEquals(pageX, transform.viewToPageX(viewX), 0.01f)
        assertEquals(pageY, transform.viewToPageY(viewY), 0.01f)
    }

    @Test
    fun centersCroppedPageAtDefaultZoom() {
        val crop = CropRect(left = 0.2f, top = 0.1f, right = 0.8f, bottom = 0.9f)
        val transform = CoordinateMapper.computePageTransform(
            viewWidth = 1000f,
            viewHeight = 2000f,
            bitmapWidth = 1000,
            bitmapHeight = 1000,
            cropRect = crop,
            zoomScale = 1f,
        )

        // Center of crop is (500, 500) in canonical space -> should land at view center (500, 1000).
        assertEquals(500f, transform.pageToViewX(500f), 0.01f)
        assertEquals(1000f, transform.pageToViewY(500f), 0.01f)
    }

    @Test
    fun allowsZoomingOutSmallerThanFullPage() {
        val full = CoordinateMapper.computePageTransform(
            viewWidth = 1000f,
            viewHeight = 1414f,
            bitmapWidth = 1000,
            bitmapHeight = 1414,
            cropRect = CropRect.FULL,
            zoomScale = 1f,
        )
        val zoomedOut = CoordinateMapper.computePageTransform(
            viewWidth = 1000f,
            viewHeight = 1414f,
            bitmapWidth = 1000,
            bitmapHeight = 1414,
            cropRect = CropRect.FULL,
            zoomScale = 0.5f,
        )

        assertEquals(full.scale * 0.5f, zoomedOut.scale, 0.001f)
        assertEquals(500f, zoomedOut.pageToViewX(500f), 0.01f)
        assertEquals(707f, zoomedOut.pageToViewY(707f), 0.01f)
    }

    @Test
    fun allowsFreeDraggingAtSmallZoom() {
        val centered = CoordinateMapper.computePageTransform(
            viewWidth = 1000f,
            viewHeight = 1414f,
            bitmapWidth = 1000,
            bitmapHeight = 1414,
            cropRect = CropRect.FULL,
            zoomScale = 0.6f,
            panX = 0f,
            panY = 0f,
        )
        val dragged = CoordinateMapper.computePageTransform(
            viewWidth = 1000f,
            viewHeight = 1414f,
            bitmapWidth = 1000,
            bitmapHeight = 1414,
            cropRect = CropRect.FULL,
            zoomScale = 0.6f,
            panX = 180f,
            panY = -120f,
        )

        assertEquals(centered.offsetX + 180f, dragged.offsetX, 0.01f)
        assertEquals(centered.offsetY - 120f, dragged.offsetY, 0.01f)
    }

    @Test
    fun buildsContinuousVerticalLayoutWithPageGaps() {
        val slots = CoordinateMapper.buildContinuousLayout(
            listOf(
                PageDimensions(1000, 1400),
                PageDimensions(1000, 1500),
            ),
        )
        assertEquals(2, slots.size)
        assertEquals(0f, slots[0].topDocY, 0.01f)
        assertEquals(1400f, slots[0].bottomDocY, 0.01f)
        assertEquals(1400f + CoordinateMapper.CONTINUOUS_PAGE_GAP, slots[1].topDocY, 0.01f)
        assertEquals(2900f + CoordinateMapper.CONTINUOUS_PAGE_GAP, slots[1].bottomDocY, 0.01f)
        assertEquals(-700f, CoordinateMapper.minContinuousScrollY(2000f), 0.01f)
    }

    @Test
    fun resolvesAutoColumnsForPhoneTabletDesktopAndUltrawide() {
        // Portrait & landscape phones stay at 1 page
        assertEquals(1, CoordinateMapper.resolvePageColumns(PagesPerView.AUTO, 390f, 844f, 10))
        assertEquals(1, CoordinateMapper.resolvePageColumns(PagesPerView.AUTO, 844f, 390f, 10))
        // Portrait tablet stays at 1; landscape tablet & desktop window pick 2
        assertEquals(1, CoordinateMapper.resolvePageColumns(PagesPerView.AUTO, 800f, 1280f, 10))
        assertEquals(2, CoordinateMapper.resolvePageColumns(PagesPerView.AUTO, 1280f, 800f, 10))
        assertEquals(2, CoordinateMapper.resolvePageColumns(PagesPerView.AUTO, 1280f, 860f, 10))
        // Ultrawide desktop picks 3
        assertEquals(3, CoordinateMapper.resolvePageColumns(PagesPerView.AUTO, 2560f, 1080f, 10))
        // Clamps to pageCount
        assertEquals(1, CoordinateMapper.resolvePageColumns(PagesPerView.THREE, 2560f, 1080f, 1))
        assertEquals(2, CoordinateMapper.resolvePageColumns(PagesPerView.THREE, 2560f, 1080f, 2))
        // Explicit user overrides
        assertEquals(1, CoordinateMapper.resolvePageColumns(PagesPerView.ONE, 2560f, 1080f, 10))
        assertEquals(2, CoordinateMapper.resolvePageColumns(PagesPerView.TWO, 390f, 844f, 10))
    }

    @Test
    fun spreadNavigationRollingHalfTurnTwoPages() {
        // 5-page score, 2 pages per view, half-turn enabled:
        // [0,1] -> [2,1] -> [2,3] -> [4,3] -> [4]
        var pos = PageNavPosition(0, 0)
        assertEquals(listOf(0, 1), SpreadNavigation.visibleSpreadPages(pos.pageIndex, pos.halfTurnStep, 2, 5).map { it.pageIndex })
        assertEquals("1–2 / 5", SpreadNavigation.formatPageLabel(ReadingMode.SINGLE_PAGE, pos.pageIndex, pos.halfTurnStep, 2, 5))

        pos = SpreadNavigation.step(pos.pageIndex, pos.halfTurnStep, +1, 2, 5, true)
        assertEquals(PageNavPosition(0, 1), pos)
        assertEquals(listOf(2, 1), SpreadNavigation.visibleSpreadPages(pos.pageIndex, pos.halfTurnStep, 2, 5).map { it.pageIndex })
        assertEquals("3 | 2 / 5", SpreadNavigation.formatPageLabel(ReadingMode.SINGLE_PAGE, pos.pageIndex, pos.halfTurnStep, 2, 5))

        pos = SpreadNavigation.step(pos.pageIndex, pos.halfTurnStep, +1, 2, 5, true)
        assertEquals(PageNavPosition(2, 0), pos)
        assertEquals(listOf(2, 3), SpreadNavigation.visibleSpreadPages(pos.pageIndex, pos.halfTurnStep, 2, 5).map { it.pageIndex })

        pos = SpreadNavigation.step(pos.pageIndex, pos.halfTurnStep, +1, 2, 5, true)
        assertEquals(PageNavPosition(2, 1), pos)
        assertEquals(listOf(4, 3), SpreadNavigation.visibleSpreadPages(pos.pageIndex, pos.halfTurnStep, 2, 5).map { it.pageIndex })

        pos = SpreadNavigation.step(pos.pageIndex, pos.halfTurnStep, +1, 2, 5, true)
        assertEquals(PageNavPosition(4, 0), pos)
        assertEquals(listOf(4), SpreadNavigation.visibleSpreadPages(pos.pageIndex, pos.halfTurnStep, 2, 5).map { it.pageIndex })

        // Stepping forward at end stays on final spread
        assertEquals(PageNavPosition(4, 0), SpreadNavigation.step(pos.pageIndex, pos.halfTurnStep, +1, 2, 5, true))

        // Stepping backward from [4] goes to [2,3]; from [2,1] reverts pre-turn back to [0,1]
        assertEquals(PageNavPosition(2, 0), SpreadNavigation.step(4, 0, -1, 2, 5, true))
        assertEquals(PageNavPosition(0, 0), SpreadNavigation.step(0, 1, -1, 2, 5, true))
    }

    @Test
    fun spreadNavigationRollingHalfTurnThreePages() {
        // 7-page score, 3 columns, half-turn enabled:
        // [0,1,2] -> [3,1,2] -> [3,4,2] -> [3,4,5] -> [6,4,5] -> [6]
        val expectedVisible = listOf(
            listOf(0, 1, 2),
            listOf(3, 1, 2),
            listOf(3, 4, 2),
            listOf(3, 4, 5),
            listOf(6, 4, 5),
            listOf(6),
        )
        var pos = PageNavPosition(0, 0)
        for ((stepIdx, expected) in expectedVisible.withIndex()) {
            val visible = SpreadNavigation.visibleSpreadPages(pos.pageIndex, pos.halfTurnStep, 3, 7).map { it.pageIndex }
            assertEquals("Mismatch at step $stepIdx", expected, visible)
            pos = SpreadNavigation.step(pos.pageIndex, pos.halfTurnStep, +1, 3, 7, true)
        }
    }

    @Test
    fun spreadPageTransformsAreSideBySideCenteredAndHitTestable() {
        val pages = listOf(
            0 to PageDimensions(1000, 1414),
            1 to PageDimensions(1000, 1414),
        )
        val transforms = CoordinateMapper.computeSpreadPageTransforms(
            pages = pages,
            viewWidth = 1600f,
            viewHeight = 900f,
            cropRectOf = { CropRect.FULL },
            zoomScale = 1f,
        )
        assertEquals(2, transforms.size)
        val leftTf = transforms[0].second
        val rightTf = transforms[1].second
        assertEquals(leftTf.scale, rightTf.scale, 0.0001f)
        val leftRightEdge = leftTf.pageToViewX(CoordinateMapper.CANONICAL_PAGE_WIDTH)
        assertTrue("Right page should sit to the right of left page", rightTf.offsetX > leftRightEdge)

        // Hit test inside left page, inside right page, and inside the gap
        val hitLeft = CoordinateMapper.findHitPage(leftTf.pageToViewX(500f), leftTf.pageToViewY(500f), transforms)
        val hitRight = CoordinateMapper.findHitPage(rightTf.pageToViewX(500f), rightTf.pageToViewY(500f), transforms)
        val hitGap = CoordinateMapper.findHitPage((leftRightEdge + rightTf.offsetX) * 0.5f, leftTf.pageToViewY(500f), transforms)
        assertNotNull(hitLeft)
        assertNotNull(hitRight)
        assertNotNull(hitGap)
        assertEquals(0, hitLeft!!.first)
        assertEquals(1, hitRight!!.first)
    }

    @Test
    fun buildsMultiColumnContinuousGridLayout() {
        val pages = listOf(
            PageDimensions(1000, 1400),
            PageDimensions(1000, 1500),
            PageDimensions(1000, 1400),
        )
        val slots = CoordinateMapper.buildContinuousLayout(pages, columns = 2)
        assertEquals(3, slots.size)
        // Row 0 contains pages 0 and 1 at topDocY = 0
        assertEquals(0f, slots[0].topDocY, 0.01f)
        assertEquals(0, slots[0].colIndex)
        assertEquals(0f, slots[1].topDocY, 0.01f)
        assertEquals(1, slots[1].colIndex)
        // Row 1 starts after max row height (1500) + gap
        assertEquals(1500f + CoordinateMapper.CONTINUOUS_PAGE_GAP, slots[2].topDocY, 0.01f)
        assertEquals(0, slots[2].colIndex)

        val tf0 = CoordinateMapper.computeContinuousPageTransform(slots[0], 1600f, CropRect.FULL, 1f, 0f, 0f)
        val tf1 = CoordinateMapper.computeContinuousPageTransform(slots[1], 1600f, CropRect.FULL, 1f, 0f, 0f)
        assertTrue("Column 1 should be right of column 0", tf1.offsetX > tf0.pageToViewX(CoordinateMapper.CANONICAL_PAGE_WIDTH))
    }

    @Test
    fun croppedMultiPageSpreadAndContinuousHaveNonOverlappingVisibleBoundsAndExactHitTesting() {
        val crop = CropRect(left = 0.15f, top = 0.1f, right = 0.85f, bottom = 0.9f)
        val pages = listOf(
            0 to PageDimensions(1000, 1414),
            1 to PageDimensions(1000, 1414),
        )
        val spread = CoordinateMapper.computeSpreadPageTransforms(
            pages = pages,
            viewWidth = 1600f,
            viewHeight = 900f,
            cropRectOf = { crop },
            zoomScale = 1f,
        )
        val leftTf = spread[0].second
        val rightTf = spread[1].second
        assertTrue(leftTf.hasCustomVisibleClip)
        assertTrue(rightTf.hasCustomVisibleClip)

        val leftVisibleRightEdge = leftTf.pageToViewX(leftTf.visibleRightCanonical)
        val rightVisibleLeftEdge = rightTf.pageToViewX(rightTf.visibleLeftCanonical)
        assertTrue(
            "Visible cropped right edge of page 0 must remain strictly left of page 1's visible left edge",
            rightVisibleLeftEdge > leftVisibleRightEdge,
        )

        // Point just inside page 1's visible left edge (which lies inside page 0's uncropped margin!)
        // must hit page 1, NOT page 0.
        val justInsideRightPageX = rightVisibleLeftEdge + 5f
        val midY = rightTf.pageToViewY(rightTf.pageHeightCanonical * 0.5f)
        val hitRight = CoordinateMapper.findHitPage(justInsideRightPageX, midY, spread)
        assertNotNull(hitRight)
        assertEquals(1, hitRight!!.first)

        // Same seam guarantee in 2-column CONTINUOUS mode
        val slots = CoordinateMapper.buildContinuousLayout(pages.map { it.second }, columns = 2)
        val c0 = CoordinateMapper.computeContinuousPageTransform(slots[0], 1600f, crop, 1f, 0f, 0f)
        val c1 = CoordinateMapper.computeContinuousPageTransform(slots[1], 1600f, crop, 1f, 0f, 0f)
        assertTrue(c1.pageToViewX(c1.visibleLeftCanonical) > c0.pageToViewX(c0.visibleRightCanonical))
        val hitContRight = CoordinateMapper.findHitPage(
            viewX = c1.pageToViewX(c1.visibleLeftCanonical) + 5f,
            viewY = c1.pageToViewY(500f),
            candidates = listOf(0 to c0, 1 to c1),
        )
        assertNotNull(hitContRight)
        assertEquals(1, hitContRight!!.first)
    }

    @Test
    fun continuousVisiblePagesAlignToRowBoundariesMatchingBadge() {
        // 5-page score, 2 columns: row 0 = [0,1], row 1 = [2,3], row 2 = [4]
        assertEquals(listOf(0, 1), SpreadNavigation.visiblePages(ReadingMode.CONTINUOUS, 1, 0, 2, 5))
        assertEquals("1–2 / 5", SpreadNavigation.formatPageLabel(ReadingMode.CONTINUOUS, 1, 0, 2, 5))
        assertEquals(listOf(2, 3), SpreadNavigation.visiblePages(ReadingMode.CONTINUOUS, 3, 0, 2, 5))
        assertEquals(listOf(4), SpreadNavigation.visiblePages(ReadingMode.CONTINUOUS, 4, 0, 2, 5))
        // SINGLE_PAGE preserves rolling half-turn order [2, 1]
        assertEquals(listOf(2, 1), SpreadNavigation.visiblePages(ReadingMode.SINGLE_PAGE, 0, 1, 2, 5))
    }

    @Test
    fun autoContinuousReflowsColumnsSmoothlyByZoomWithoutScaleJump() {
        // Desktop 16:9 viewport (1920x1080) with 10 A4 pages:
        // zoom=1.0 -> 2 cols; zoom=1.3 -> 1 col; zoom=0.78 -> 3 cols; zoom=0.55 -> 4 cols
        assertEquals(2, CoordinateMapper.computeAutoContinuousColumns(1920f, 1080f, CropRect.FULL, 1.0f, 10))
        assertEquals(1, CoordinateMapper.computeAutoContinuousColumns(1920f, 1080f, CropRect.FULL, 1.3f, 10))
        assertEquals(3, CoordinateMapper.computeAutoContinuousColumns(1920f, 1080f, CropRect.FULL, 0.78f, 10))
        assertEquals(4, CoordinateMapper.computeAutoContinuousColumns(1920f, 1080f, CropRect.FULL, 0.55f, 10))

        // Portrait phone (390x844) stays at 1 column at default zoom, reflows to 2 only if zoomed out far
        assertEquals(1, CoordinateMapper.computeAutoContinuousColumns(390f, 844f, CropRect.FULL, 1.0f, 10))
        assertEquals(2, CoordinateMapper.computeAutoContinuousColumns(390f, 844f, CropRect.FULL, 0.45f, 10))

        // Scale is strictly monotonic across the 2 -> 1 column transition (no abrupt jump!)
        val sBefore = CoordinateMapper.computeAutoContinuousScale(1920f, 1080f, CropRect.FULL, 1.20f)
        val sAfter = CoordinateMapper.computeAutoContinuousScale(1920f, 1080f, CropRect.FULL, 1.25f)
        assertEquals(2, CoordinateMapper.computeAutoContinuousColumns(1920f, 1080f, CropRect.FULL, 1.20f, 10))
        assertEquals(1, CoordinateMapper.computeAutoContinuousColumns(1920f, 1080f, CropRect.FULL, 1.25f, 10))
        assertEquals(1.25f / 1.20f, sAfter / sBefore, 0.001f)
    }
}
