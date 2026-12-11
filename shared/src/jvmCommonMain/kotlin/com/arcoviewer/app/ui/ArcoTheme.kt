package com.arcoviewer.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val ArcoAmber = Color(0xFFF59E0B)

val ArcoDarkColorScheme = darkColorScheme(
    primary = ArcoAmber,
    onPrimary = Color(0xFF141416),
    primaryContainer = Color(0xFF3A290D),
    onPrimaryContainer = Color(0xFFFDE68A),
    inversePrimary = Color(0xFFB45309),
    secondary = Color(0xFFFBBF24),
    onSecondary = Color(0xFF141416),
    secondaryContainer = Color(0xFF332814),
    onSecondaryContainer = Color(0xFFFDE68A),
    tertiary = ArcoAmber,
    onTertiary = Color(0xFF141416),
    tertiaryContainer = Color(0xFF3A290D),
    onTertiaryContainer = Color(0xFFFDE68A),
    background = Color(0xFF141416),
    onBackground = Color(0xFFF4F4F5),
    surface = Color(0xFF18181B),
    onSurface = Color(0xFFF4F4F5),
    surfaceVariant = Color(0xFF27272A),
    onSurfaceVariant = Color(0xFFD4D4D8),
    surfaceTint = ArcoAmber,
    inverseSurface = Color(0xFFF4F4F5),
    inverseOnSurface = Color(0xFF18181B),
    error = Color(0xFFF87171),
    onError = Color(0xFF141416),
    errorContainer = Color(0xFF3F1D1D),
    onErrorContainer = Color(0xFFFCA5A5),
    outline = Color(0xFF71717A),
    outlineVariant = Color(0xFF2E2E36),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFF141416),
    surfaceBright = Color(0xFF27272A),
    surfaceContainerLowest = Color(0xFF111113),
    surfaceContainerLow = Color(0xFF18181B),
    surfaceContainer = Color(0xFF1F1F24),
    surfaceContainerHigh = Color(0xFF222228),
    surfaceContainerHighest = Color(0xFF2B2B32),
)

val ArcoShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun ArcoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ArcoDarkColorScheme,
        shapes = ArcoShapes,
        content = content,
    )
}
