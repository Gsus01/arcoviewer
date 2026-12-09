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
}
