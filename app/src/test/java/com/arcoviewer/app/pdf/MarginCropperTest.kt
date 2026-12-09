package com.arcoviewer.app.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarginCropperTest {

    @Test
    fun cropsWhiteMarginsAroundCenteredContent() {
        // 100x200 page with content in x:[20..80], y:[40..160]
        val crop = MarginCropper.computeCropRect(
            width = 100,
            height = 200,
            paddingFraction = 0.02f,
            sampleStep = 1,
        ) { x, y -> x in 20..80 && y in 40..160 }

        assertEquals(0.18f, crop.left, 0.015f)
        assertEquals(0.18f, crop.top, 0.015f)
        assertEquals(0.83f, crop.right, 0.015f)
        assertEquals(0.825f, crop.bottom, 0.015f)
    }

    @Test
    fun returnsFullPageWhenBlank() {
        val crop = MarginCropper.computeCropRect(
            width = 100,
            height = 100,
            sampleStep = 2,
        ) { _, _ -> false }

        assertEquals(CropRect.FULL, crop)
    }

    @Test
    fun enforcesMinimumSpanOnTinyMark() {
        val crop = MarginCropper.computeCropRect(
            width = 200,
            height = 200,
            paddingFraction = 0.01f,
            sampleStep = 1,
        ) { x, y -> x == 100 && y == 100 }

        assertTrue(crop.width >= 0.25f)
        assertTrue(crop.height >= 0.25f)
        assertTrue(crop.left >= 0f && crop.right <= 1f)
        assertTrue(crop.top >= 0f && crop.bottom <= 1f)
    }
}
