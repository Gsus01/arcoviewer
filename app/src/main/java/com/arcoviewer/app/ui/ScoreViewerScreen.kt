package com.arcoviewer.app.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoFixNormal
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.ink.strokes.Stroke
import com.arcoviewer.app.ink.InkColorPreset
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.ink.ScoreAnnotationView
import com.arcoviewer.app.ink.StrokeSizePreset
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
    val toolbarVisible: Boolean = true,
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
                    this.onToggleToolbar = onToggleToolbar
                }
            },
            update = { view ->
                view.onStrokesCommitted = onStrokesCommitted
                view.onPreviousPage = onPreviousPage
                view.onNextPage = onNextPage
                view.onToggleToolbar = onToggleToolbar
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

        // Subtle page indicator always visible in bottom-right corner so musicians never lose place.
        Surface(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(12.dp),
            shape = RoundedCornerShape(12.dp),
            color = Color(0x99141416),
        ) {
            Text(
                text = "${state.pageIndex + 1} / ${state.pageCount}",
                color = Color(0xFFE4E4E7),
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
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
                onOpenSampleScore = onOpenSampleScore,
                onToggleAutoCrop = onToggleAutoCrop,
            )
        }

        AnimatedVisibility(
            visible = state.toolbarVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp, start = 16.dp, end = 16.dp),
        ) {
            InkToolbar(
                toolState = state.toolState,
                canUndo = state.canUndo,
                canRedo = state.canRedo,
                hasStrokes = state.strokes.isNotEmpty(),
                onToolStateChange = onToolStateChange,
                onUndo = onUndo,
                onRedo = onRedo,
                onClearPage = onClearPage,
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
    onOpenSampleScore: () -> Unit,
    onToggleAutoCrop: () -> Unit,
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
        ) {
            Text(
                text = title,
                color = Color(0xFFF4F4F5),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            ToolToggleIcon(
                icon = Icons.Default.Crop,
                contentDescription = "Recorte automático de márgenes",
                selected = autoCropEnabled,
                onClick = onToggleAutoCrop,
            )
            IconButton(onClick = onOpenSampleScore) {
                Icon(Icons.Default.LibraryMusic, contentDescription = "Partitura de prueba", tint = Color(0xFFE4E4E7))
            }
            IconButton(onClick = onOpenPdf) {
                Icon(Icons.Default.FolderOpen, contentDescription = "Abrir PDF", tint = Color(0xFFE4E4E7))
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
    onToolStateChange: (InkToolState) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClearPage: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color(0xEB18181B),
        tonalElevation = 6.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ToolToggleIcon(
                icon = Icons.Default.Edit,
                contentDescription = "Lápiz",
                selected = toolState.tool == InkTool.PEN,
                onClick = { onToolStateChange(toolState.copy(tool = InkTool.PEN)) },
            )
            ToolToggleIcon(
                icon = Icons.Default.BorderColor,
                contentDescription = "Subrayador",
                selected = toolState.tool == InkTool.HIGHLIGHTER,
                onClick = { onToolStateChange(toolState.copy(tool = InkTool.HIGHLIGHTER)) },
            )
            ToolToggleIcon(
                icon = Icons.Default.AutoFixNormal,
                contentDescription = "Goma",
                selected = toolState.tool == InkTool.ERASER,
                onClick = { onToolStateChange(toolState.copy(tool = InkTool.ERASER)) },
            )

            ToolbarDivider()

            val colors = if (toolState.tool == InkTool.HIGHLIGHTER) {
                listOf(InkColorPreset.HIGHLIGHT_YELLOW, InkColorPreset.DIRECTOR_RED, InkColorPreset.EMERALD, InkColorPreset.COBALT)
            } else {
                listOf(InkColorPreset.GRAPHITE, InkColorPreset.DIRECTOR_RED, InkColorPreset.COBALT, InkColorPreset.EMERALD)
            }
            val selectedColor = if (toolState.tool == InkTool.HIGHLIGHTER) toolState.highlighterColor else toolState.penColor
            colors.forEach { preset ->
                ColorDot(
                    color = Color(preset.argb or 0xFF000000.toInt()),
                    selected = selectedColor == preset && toolState.tool != InkTool.ERASER,
                    onClick = {
                        val updated = if (toolState.tool == InkTool.HIGHLIGHTER) {
                            toolState.copy(highlighterColor = preset)
                        } else {
                            toolState.copy(tool = InkTool.PEN, penColor = preset)
                        }
                        onToolStateChange(updated)
                    },
                )
            }

            ToolbarDivider()

            StrokeSizePreset.entries.forEach { size ->
                val selected = toolState.sizePreset == size
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(if (selected) Color(0xFF3F3F46) else Color.Transparent)
                        .clickable { onToolStateChange(toolState.copy(sizePreset = size)) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = size.label,
                        color = if (selected) Color(0xFFF59E0B) else Color(0xFFD4D4D8),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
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
