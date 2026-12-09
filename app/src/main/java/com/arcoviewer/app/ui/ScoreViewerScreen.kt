package com.arcoviewer.app.ui

import android.graphics.Color as AndroidColor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixNormal
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.ink.strokes.Stroke
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.ink.ScoreAnnotationView
import com.arcoviewer.app.pdf.CropRect
import com.arcoviewer.app.pdf.RenderedPage

data class ScoreViewerUiState(
    val title: String = "",
    val pageIndex: Int = 0,
    val pageCount: Int = 0,
    val renderedPage: RenderedPage? = null,
    val strokes: List<Stroke> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val autoCropEnabled: Boolean = true,
    // Start collapsed so the full sheet music fills the stand immediately while stylus remains ready.
    val toolbarVisible: Boolean = false,
    val toolState: InkToolState = InkToolState(),
    val errorMessage: String? = null,
)

@Composable
fun ScoreViewerScreen(
    state: ScoreViewerUiState,
    onOpenPdf: () -> Unit,
    onOpenSampleScore: () -> Unit,
    onPreviousPage: () -> Unit,
    onNextPage: () -> Unit,
    onToggleToolbar: () -> Unit,
    onToggleAutoCrop: () -> Unit,
    onToolStateChange: (InkToolState) -> Unit,
    onStrokesCommitted: (List<Stroke>) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClearPage: () -> Unit,
) {
    var colorPickerOpen by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF141416)),
    ) {
        if (state.pageCount == 0) {
            EmptyScoreState(
                errorMessage = state.errorMessage,
                onOpenPdf = onOpenPdf,
                onOpenSampleScore = onOpenSampleScore,
            )
            return
        }

        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                ScoreAnnotationView(ctx).apply {
                    this.onStrokesCommitted = onStrokesCommitted
                    this.onPreviousPage = onPreviousPage
                    this.onNextPage = onNextPage
                    this.onToggleToolbar = {
                        colorPickerOpen = false
                        onToggleToolbar()
                    }
                }
            },
            update = { view ->
                view.onStrokesCommitted = onStrokesCommitted
                view.onPreviousPage = onPreviousPage
                view.onNextPage = onNextPage
                view.onToggleToolbar = {
                    colorPickerOpen = false
                    onToggleToolbar()
                }
                view.setAutoCropEnabled(state.autoCropEnabled)
                view.setToolState(state.toolState)

                val page = state.renderedPage
                val lastTag = view.tag as? Pair<*, *>
                val currentKey = state.title to state.pageIndex
                if (lastTag != currentKey) {
                    view.tag = currentKey
                    view.setPage(
                        bitmap = page?.bitmap,
                        cropRect = page?.cropRect ?: CropRect.FULL,
                        strokes = state.strokes,
                        resetViewport = true,
                    )
                } else {
                    if (page != null) {
                        view.setPage(
                            bitmap = page.bitmap,
                            cropRect = page.cropRect,
                            strokes = state.strokes,
                            resetViewport = false,
                        )
                    } else {
                        view.setStrokes(state.strokes)
                    }
                }
            },
        )

        // Subtle page counter always visible in bottom-right corner.
        Surface(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp),
            shape = RoundedCornerShape(12.dp),
            color = Color(0x88141416),
        ) {
            Text(
                text = "${state.pageIndex + 1} / ${state.pageCount}",
                color = Color(0xFFE4E4E7),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        // Compact floating handle when toolbars are hidden: shows active tool/color and toggles controls.
        AnimatedVisibility(
            visible = !state.toolbarVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(10.dp),
        ) {
            CollapsedToolPill(
                toolState = state.toolState,
                onClick = onToggleToolbar,
            )
        }

        AnimatedVisibility(
            visible = state.toolbarVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        ) {
            TopScoreBar(
                title = state.title,
                autoCropEnabled = state.autoCropEnabled,
                onOpenPdf = onOpenPdf,
                onToggleAutoCrop = onToggleAutoCrop,
                onHideToolbar = {
                    colorPickerOpen = false
                    onToggleToolbar()
                },
            )
        }

        AnimatedVisibility(
            visible = state.toolbarVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 20.dp, start = 16.dp, end = 16.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedVisibility(visible = colorPickerOpen) {
                    ColorPickerPopover(
                        currentOpaqueArgb = state.toolState.activeColorArgb or 0xFF000000.toInt(),
                        onColorSelected = { rgb ->
                            onToolStateChange(state.toolState.withActiveColor(rgb))
                        },
                        onClose = { colorPickerOpen = false },
                    )
                }

                Spacer(Modifier.height(8.dp))

                InkToolbar(
                    toolState = state.toolState,
                    canUndo = state.canUndo,
                    canRedo = state.canRedo,
                    hasStrokes = state.strokes.isNotEmpty(),
                    colorPickerOpen = colorPickerOpen,
                    onToolStateChange = onToolStateChange,
                    onToggleColorPicker = { colorPickerOpen = !colorPickerOpen },
                    onUndo = onUndo,
                    onRedo = onRedo,
                    onClearPage = onClearPage,
                    onHideToolbar = {
                        colorPickerOpen = false
                        onToggleToolbar()
                    },
                )
            }
        }
    }
}

@Composable
private fun CollapsedToolPill(
    toolState: InkToolState,
    onClick: () -> Unit,
) {
    val activeIcon = when (toolState.tool) {
        InkTool.PEN -> Icons.Default.Edit
        InkTool.HIGHLIGHTER -> Icons.Default.BorderColor
        InkTool.ERASER -> Icons.Default.AutoFixNormal
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xAA18181B),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = activeIcon,
                contentDescription = "Mostrar controles",
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(16.dp),
            )
            if (toolState.tool != InkTool.ERASER) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(Color(toolState.activeColorArgb or 0xFF000000.toInt()))
                        .border(1.dp, Color(0x88FFFFFF), CircleShape),
                )
            }
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = "Abrir barra",
                tint = Color(0xFFD4D4D8),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

@Composable
private fun EmptyScoreState(
    errorMessage: String?,
    onOpenPdf: () -> Unit,
    onOpenSampleScore: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Default.LibraryMusic,
            contentDescription = null,
            tint = Color(0xFFF59E0B),
            modifier = Modifier.size(64.dp),
        )
        Spacer(Modifier.size(16.dp))
        Text(
            text = "ArcoViewer",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            color = Color(0xFFF4F4F5),
        )
        Spacer(Modifier.size(8.dp))
        Text(
            text = "Abre un PDF de partitura o prueba directamente con la partitura de ensayo.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFA1A1AA),
        )
        if (errorMessage != null) {
            Spacer(Modifier.size(12.dp))
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFF87171),
            )
        }
        Spacer(Modifier.size(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onOpenPdf) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Abrir PDF")
            }
            OutlinedButton(onClick = onOpenSampleScore) {
                Icon(Icons.Default.LibraryMusic, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Partitura de prueba")
            }
        }
    }
}

@Composable
private fun TopScoreBar(
    title: String,
    autoCropEnabled: Boolean,
    onOpenPdf: () -> Unit,
    onToggleAutoCrop: () -> Unit,
    onHideToolbar: () -> Unit,
) {
    Surface(
        color = Color(0xDD18181B),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                color = Color(0xFFF4F4F5),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (autoCropEnabled) Color(0x33F59E0B) else Color(0x333F3F46),
                modifier = Modifier.clickable(onClick = onToggleAutoCrop),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Crop,
                        contentDescription = "Recorte automático",
                        tint = if (autoCropEnabled) Color(0xFFF59E0B) else Color(0xFFD4D4D8),
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Recorte",
                        color = if (autoCropEnabled) Color(0xFFF59E0B) else Color(0xFFD4D4D8),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0x333F3F46),
                modifier = Modifier.clickable(onClick = onOpenPdf),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = "Abrir PDF",
                        tint = Color(0xFFE4E4E7),
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Abrir PDF",
                        color = Color(0xFFE4E4E7),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            IconButton(onClick = onHideToolbar, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Ocultar barras",
                    tint = Color(0xFFA1A1AA),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun InkToolbar(
    toolState: InkToolState,
    canUndo: Boolean,
    canRedo: Boolean,
    hasStrokes: Boolean,
    colorPickerOpen: Boolean,
    onToolStateChange: (InkToolState) -> Unit,
    onToggleColorPicker: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClearPage: () -> Unit,
    onHideToolbar: () -> Unit,
) {
    val isHighlighter = toolState.tool == InkTool.HIGHLIGHTER
    val quickColors = if (isHighlighter) InkToolState.HIGHLIGHTER_QUICK_COLORS else InkToolState.PEN_QUICK_COLORS
    val activeRgb = toolState.activeColorArgb and 0x00FFFFFF
    val isCustomColor = quickColors.none { (it and 0x00FFFFFF) == activeRgb }
    val sizeRange = if (isHighlighter) {
        InkToolState.MIN_HIGHLIGHTER_SIZE..InkToolState.MAX_HIGHLIGHTER_SIZE
    } else {
        InkToolState.MIN_PEN_SIZE..InkToolState.MAX_PEN_SIZE
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = Color(0xEB18181B),
        tonalElevation = 6.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ToolToggleIcon(
                    icon = Icons.Default.Edit,
                    contentDescription = "Lápiz",
                    selected = toolState.tool == InkTool.PEN,
                    onClick = { onToolStateChange(toolState.withTool(InkTool.PEN)) },
                )
                ToolToggleIcon(
                    icon = Icons.Default.BorderColor,
                    contentDescription = "Subrayador",
                    selected = toolState.tool == InkTool.HIGHLIGHTER,
                    onClick = { onToolStateChange(toolState.withTool(InkTool.HIGHLIGHTER)) },
                )
                ToolToggleIcon(
                    icon = Icons.Default.AutoFixNormal,
                    contentDescription = "Goma",
                    selected = toolState.tool == InkTool.ERASER,
                    onClick = { onToolStateChange(toolState.withTool(InkTool.ERASER)) },
                )

                ToolbarDivider()

                quickColors.forEach { argb ->
                    ColorDot(
                        color = Color(argb or 0xFF000000.toInt()),
                        selected = (argb and 0x00FFFFFF) == activeRgb && toolState.tool != InkTool.ERASER,
                        onClick = { onToolStateChange(toolState.withActiveColor(argb)) },
                    )
                }

                // 4th slot: custom color picker button showing a rainbow ring or current custom color.
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(
                            if (isCustomColor && toolState.tool != InkTool.ERASER) {
                                Color(toolState.activeColorArgb or 0xFF000000.toInt())
                            } else {
                                Color(0xFF27272A)
                            },
                        )
                        .border(
                            width = if (colorPickerOpen || isCustomColor) 2.5.dp else 1.5.dp,
                            brush = Brush.sweepGradient(
                                listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                            ),
                            shape = CircleShape,
                        )
                        .clickable(onClick = onToggleColorPicker),
                    contentAlignment = Alignment.Center,
                ) {
                    if (!isCustomColor || toolState.tool == InkTool.ERASER) {
                        Icon(
                            imageVector = Icons.Default.Palette,
                            contentDescription = "Selector de color",
                            tint = Color(0xFFE4E4E7),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                ToolbarDivider()

                IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "Deshacer",
                        tint = if (canUndo) Color(0xFFF4F4F5) else Color(0xFF52525B),
                    )
                }
                IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "Rehacer",
                        tint = if (canRedo) Color(0xFFF4F4F5) else Color(0xFF52525B),
                    )
                }
                IconButton(onClick = onClearPage, enabled = hasStrokes, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Default.DeleteSweep,
                        contentDescription = "Borrar página",
                        tint = if (hasStrokes) Color(0xFFF87171) else Color(0xFF52525B),
                    )
                }

                ToolbarDivider()

                ToolToggleIcon(
                    icon = Icons.Default.TouchApp,
                    contentDescription = "Permitir dibujar con dedo",
                    selected = toolState.allowFingerDrawing,
                    onClick = { onToolStateChange(toolState.copy(allowFingerDrawing = !toolState.allowFingerDrawing)) },
                )
                IconButton(onClick = onHideToolbar, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Ocultar barra",
                        tint = Color(0xFFA1A1AA),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (toolState.tool != InkTool.ERASER) {
                Row(
                    modifier = Modifier
                        .widthIn(min = 240.dp, max = 380.dp)
                        .padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val normalized = ((toolState.activeSize - sizeRange.start) / (sizeRange.endInclusive - sizeRange.start))
                        .coerceIn(0f, 1f)
                    val previewDp = (5f + normalized * 14f).dp
                    Box(
                        modifier = Modifier.size(22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(previewDp)
                                .clip(CircleShape)
                                .background(Color(toolState.activeColorArgb or 0xFF000000.toInt())),
                        )
                    }
                    Slider(
                        value = toolState.activeSize,
                        onValueChange = { onToolStateChange(toolState.withActiveSize(it)) },
                        valueRange = sizeRange,
                        modifier = Modifier
                            .weight(1f)
                            .height(28.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFFF59E0B),
                            activeTrackColor = Color(0xFFF59E0B),
                            inactiveTrackColor = Color(0xFF3F3F46),
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun ColorPickerPopover(
    currentOpaqueArgb: Int,
    onColorSelected: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val initialHsv = remember(currentOpaqueArgb) {
        FloatArray(3).also { AndroidColor.colorToHSV(currentOpaqueArgb, it) }
    }
    var hue by remember(currentOpaqueArgb) { mutableFloatStateOf(initialHsv[0]) }
    var saturation by remember(currentOpaqueArgb) { mutableFloatStateOf(initialHsv[1].coerceAtLeast(0.15f)) }
    var brightness by remember(currentOpaqueArgb) { mutableFloatStateOf(initialHsv[2].coerceAtLeast(0.15f)) }

    val swatches = listOf(
        0xFF1A1A1A.toInt(), 0xFF52525B.toInt(), 0xFFD32F2F.toInt(), 0xFFE65100.toInt(),
        0xFFFBC02D.toInt(), 0xFF2E7D32.toInt(), 0xFF00838F.toInt(), 0xFF1565C0.toInt(),
        0xFF6A1B9A.toInt(), 0xFFC2185B.toInt(),
    )

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xF518181B),
        tonalElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 360.dp)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Color",
                    color = Color(0xFFF4F4F5),
                    style = MaterialTheme.typography.labelLarge,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar", tint = Color(0xFFA1A1AA), modifier = Modifier.size(16.dp))
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                swatches.forEach { argb ->
                    ColorDot(
                        color = Color(argb),
                        selected = (argb and 0x00FFFFFF) == (currentOpaqueArgb and 0x00FFFFFF),
                        onClick = { onColorSelected(argb) },
                    )
                }
            }

            // Hue slider over a rainbow bar.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                        ),
                    ),
            )
            Slider(
                value = hue,
                onValueChange = {
                    hue = it
                    val effectiveSat = if (saturation < 0.25f) 0.85f else saturation
                    saturation = effectiveSat
                    onColorSelected(AndroidColor.HSVToColor(floatArrayOf(hue, effectiveSat, brightness)))
                },
                valueRange = 0f..360f,
                modifier = Modifier.height(26.dp),
            )

            // Brightness / shade slider so musicians can pick dark inks or bright highlights.
            Slider(
                value = brightness,
                onValueChange = {
                    brightness = it
                    onColorSelected(AndroidColor.HSVToColor(floatArrayOf(hue, saturation, brightness)))
                },
                valueRange = 0.08f..1f,
                modifier = Modifier.height(26.dp),
            )
        }
    }
}

@Composable
private fun ToolToggleIcon(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(if (selected) Color(0x33F59E0B) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) Color(0xFFF59E0B) else Color(0xFFE4E4E7),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun ColorDot(
    color: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .border(
                width = if (selected) 2.5.dp else 1.dp,
                color = if (selected) Color(0xFFF59E0B) else Color(0xFF52525B),
                shape = CircleShape,
            )
            .padding(4.dp)
            .clip(CircleShape)
            .background(color)
            .clickable(onClick = onClick),
    )
}

@Composable
private fun ToolbarDivider() {
    Box(
        modifier = Modifier
            .padding(horizontal = 2.dp)
            .size(width = 1.dp, height = 22.dp)
            .background(Color(0xFF3F3F46)),
    )
}
