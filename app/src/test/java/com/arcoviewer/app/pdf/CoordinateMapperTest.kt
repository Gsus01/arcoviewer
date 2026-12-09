package com.arcoviewer.app.pdf

import org.junit.Assert.assertEquals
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
}
