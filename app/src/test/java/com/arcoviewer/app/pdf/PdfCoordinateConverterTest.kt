package com.arcoviewer.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfCoordinateConverterTest {

    @Test
    fun mapsStandardUprightPageWithFlippedYAxis() {
        // A4 portrait: 600 x 800 pt, rotation 0 -> canonical height = 1000 * 800/600 = 1333.33
        val topLeft = PdfCoordinateConverter.canonicalToPdfPoint(0f, 0f, 0f, 0f, 600f, 800f, 0)
        assertEquals(0f, topLeft.x, 0.01f)
        assertEquals(800f, topLeft.y, 0.01f)

        val bottomRight = PdfCoordinateConverter.canonicalToPdfPoint(1000f, 1333.3334f, 0f, 0f, 600f, 800f, 0)
        assertEquals(600f, bottomRight.x, 0.05f)
        assertEquals(0f, bottomRight.y, 0.05f)
    }

    @Test
    fun mapsRotated90And270PagesCorrectly() {
        // Landscape mediaBox 800x600 rotated 90 deg -> visual portrait 600x800, canonical height = 1333.33
        val topLeft90 = PdfCoordinateConverter.canonicalToPdfPoint(0f, 0f, 10f, 20f, 800f, 600f, 90)
        assertEquals(10f, topLeft90.x, 0.01f)
        assertEquals(20f, topLeft90.y, 0.01f)

        val topRight90 = PdfCoordinateConverter.canonicalToPdfPoint(1000f, 0f, 10f, 20f, 800f, 600f, 90)
        assertEquals(10f, topRight90.x, 0.01f)
        assertEquals(620f, topRight90.y, 0.01f)

        val topLeft270 = PdfCoordinateConverter.canonicalToPdfPoint(0f, 0f, 0f, 0f, 800f, 600f, 270)
        assertEquals(800f, topLeft270.x, 0.01f)
        assertEquals(600f, topLeft270.y, 0.01f)
    }

    @Test
    fun scalesBrushWidthProportionallyToVisualWidth() {
        val width = PdfCoordinateConverter.canonicalSizeToPdfPoints(
            canonicalSize = 4f,
            boxWidth = 600f,
            boxHeight = 800f,
            rotationDegrees = 0,
        )
        assertEquals(2.4f, width, 0.001f)
    }
}
