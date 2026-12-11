package com.arcoviewer.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ArcoThemeTest {

    @Test
    fun darkColorSchemeUsesAmberAccentAndOverridesDefaultPurpleTokens() {
        val defaultM3 = darkColorScheme()

        assertEquals(ArcoAmber, ArcoDarkColorScheme.primary)
        assertNotEquals(defaultM3.primary, ArcoDarkColorScheme.primary)
        assertNotEquals(defaultM3.primaryContainer, ArcoDarkColorScheme.primaryContainer)
        assertNotEquals(defaultM3.secondary, ArcoDarkColorScheme.secondary)
        assertNotEquals(defaultM3.secondaryContainer, ArcoDarkColorScheme.secondaryContainer)
        assertNotEquals(defaultM3.tertiary, ArcoDarkColorScheme.tertiary)
        assertNotEquals(defaultM3.surfaceContainer, ArcoDarkColorScheme.surfaceContainer)
        assertNotEquals(defaultM3.surfaceContainerHigh, ArcoDarkColorScheme.surfaceContainerHigh)
        assertNotEquals(defaultM3.surfaceContainerHighest, ArcoDarkColorScheme.surfaceContainerHighest)
    }

    @Test
    fun shapesUseRoundedCornersAcrossAllScaleSlots() {
        assertEquals(RoundedCornerShape(12.dp), ArcoShapes.extraSmall)
        assertEquals(RoundedCornerShape(14.dp), ArcoShapes.small)
        assertEquals(RoundedCornerShape(16.dp), ArcoShapes.medium)
        assertEquals(RoundedCornerShape(20.dp), ArcoShapes.large)
        assertEquals(RoundedCornerShape(24.dp), ArcoShapes.extraLarge)
    }
}
