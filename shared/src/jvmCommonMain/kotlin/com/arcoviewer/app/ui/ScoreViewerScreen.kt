package com.arcoviewer.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixNormal
import androidx.compose.material.icons.filled.BorderColor
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FitScreen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.SymbolCategory
import com.arcoviewer.app.pdf.CoordinateMapper
import com.arcoviewer.app.pdf.PageDimensions
import com.arcoviewer.app.pdf.PagesPerView
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.pdf.SpreadNavigation
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class DriveSyncStatus {
    IDLE,
    PENDING,
    SYNCING,
    SYNCED,
    ERROR,
}

data class ScoreViewerUiState(
    val documentId: String = "",
    val title: String = "",
    val driveFileId: String? = null,
    val driveCanEdit: Boolean? = null,
    val driveSyncStatus: DriveSyncStatus = DriveSyncStatus.IDLE,
    val driveSyncMessage: String? = null,
    val programFolderName: String? = null,
    val programEntries: List<ProgramScoreEntry> = emptyList(),
    val activeProgramEntryId: String? = null,
    val pageIndex: Int = 0,
    val pageCount: Int = 0,
    val pageDimensions: List<PageDimensions> = emptyList(),
    val symbolsByPage: Map<Int, List<MusicSymbolAnnotation>> = emptyMap(),
    val hasCurrentPageAnnotations: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val readingMode: ReadingMode = ReadingMode.CONTINUOUS,
    val pagesPerView: PagesPerView = PagesPerView.AUTO,
    val effectivePagesPerView: Int = 1,
    val halfPageTurnEnabled: Boolean = false,
    val halfTurnStep: Int = 0,
    val autoRecognizeEnabled: Boolean = false,
    val enabledSymbolCategories: Set<SymbolCategory> = SymbolCategory.DEFAULT_ENABLED,
    val cropFitted: Boolean = false,
    val cropCommandSeq: Int = 0,
    val cropCommandValue: Boolean = false,
    val toolbarVisible: Boolean = false,
    val settingsOpen: Boolean = false,
    val toolState: InkToolState = InkToolState(),
    val errorMessage: String? = null,
) {
    val halfTurnActive: Boolean get() = halfTurnStep > 0
}

private enum class ActivePopover {
    NONE,
    COLOR,
    SIZE,
}

@Composable
fun ScoreViewerScreen(
    state: ScoreViewerUiState,
    scoreCanvas: @Composable (Modifier, onDismissPopovers: () -> Unit) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenPdf: () -> Unit,
    onPreviousScore: () -> Unit,
    onNextScore: () -> Unit,
    onSelectProgramScore: (ProgramScoreEntry) -> Unit,
    onCommitProgramOrder: (List<String>) -> Unit,
    onToggleToolbar: () -> Unit,
    onToggleAutoCrop: () -> Unit,
    onSyncDriveNow: () -> Unit,
    onOpenSettings: () -> Unit,
    onCloseSettings: () -> Unit,
    onReadingModeChange: (ReadingMode) -> Unit,
    onPagesPerViewChange: (PagesPerView) -> Unit,
    onEffectivePagesPerViewChanged: (Int) -> Unit,
    onHalfPageTurnEnabledChange: (Boolean) -> Unit,
    onToggleAutoRecognize: () -> Unit,
    onToggleSymbolCategory: (SymbolCategory) -> Unit,
    onToolStateChange: (InkToolState) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClearCurrentPage: () -> Unit,
) {
    var activePopover by remember { mutableStateOf(ActivePopover.NONE) }
    var programPopupOpen by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF141416)),
    ) {
        val isCompact = maxWidth < 600.dp
        val safeBarInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        val bottomBarInsets = WindowInsets.navigationBars.union(WindowInsets.displayCutout)
        val isAutoContinuous = state.readingMode == ReadingMode.CONTINUOUS && state.pagesPerView == PagesPerView.AUTO
        val resolvedPagesPerView = remember(state.pagesPerView, maxWidth, maxHeight, state.pageCount) {
            CoordinateMapper.resolvePageColumns(
                mode = state.pagesPerView,
                widthDp = maxWidth.value,
                heightDp = maxHeight.value,
                pageCount = state.pageCount,
            )
        }
        LaunchedEffect(isAutoContinuous, resolvedPagesPerView) {
            if (!isAutoContinuous) {
                onEffectivePagesPerViewChanged(resolvedPagesPerView)
            }
        }
        val activeColumns = if (isAutoContinuous) state.effectivePagesPerView else resolvedPagesPerView
        if (state.pageCount == 0) {
            EmptyScoreState(
                errorMessage = state.errorMessage,
                onOpenLibrary = onOpenLibrary,
                onOpenPdf = onOpenPdf,
            )
            return@BoxWithConstraints
        }

        scoreCanvas(Modifier.fillMaxSize()) {
            activePopover = ActivePopover.NONE
        }

        // Subtle page counter always visible in bottom-right corner.
        Surface(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(bottomBarInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                .padding(14.dp),
            shape = RoundedCornerShape(14.dp),
            color = Color(0x88141416),
        ) {
            val pageBadgeText = SpreadNavigation.formatPageLabel(
                readingMode = state.readingMode,
                pageIndex = state.pageIndex,
                halfTurnStep = state.halfTurnStep,
                columns = activeColumns,
                pageCount = state.pageCount,
            )
            Text(
                text = pageBadgeText,
                color = Color(0xFFE4E4E7),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }

        // Compact floating handle when toolbars are hidden.
        AnimatedVisibility(
            visible = !state.toolbarVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(safeBarInsets.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                .padding(10.dp),
        ) {
            CollapsedToolPill(
                toolState = state.toolState,
                autoRecognizeEnabled = state.autoRecognizeEnabled,
                onClick = onToggleToolbar,
            )
        }

        val activeProgramIdx = remember(state.programEntries, state.activeProgramEntryId) {
            state.programEntries.indexOfFirst { it.id == state.activeProgramEntryId }
        }
        val hasMultiScoreProgram = state.programEntries.size > 1 && activeProgramIdx >= 0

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
                driveCanEdit = state.driveCanEdit,
                driveSyncStatus = state.driveSyncStatus,
                driveSyncMessage = state.driveSyncMessage,
                cropFitted = state.cropFitted,
                isCompact = isCompact,
                onBackToLibrary = {
                    activePopover = ActivePopover.NONE
                    onOpenLibrary()
                },
                onSyncDriveNow = onSyncDriveNow,
                onToggleAutoCrop = onToggleAutoCrop,
                onOpenSettings = {
                    activePopover = ActivePopover.NONE
                    onOpenSettings()
                },
            )
        }

        AnimatedVisibility(
            visible = state.toolbarVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(bottomBarInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(
                    bottom = if (isCompact) 12.dp else 20.dp,
                    start = if (isCompact) 10.dp else 16.dp,
                    end = if (isCompact) 10.dp else 16.dp,
                ),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AnimatedVisibility(visible = activePopover == ActivePopover.COLOR) {
                    ColorPickerPopover(
                        currentOpaqueArgb = state.toolState.activeColorArgb or 0xFF000000.toInt(),
                        isCompact = isCompact,
                        onColorSelected = { rgb ->
                            onToolStateChange(state.toolState.withActiveColor(rgb))
                        },
                        onClose = { activePopover = ActivePopover.NONE },
                    )
                }

                AnimatedVisibility(visible = activePopover == ActivePopover.SIZE && state.toolState.tool != InkTool.ERASER) {
                    StrokeSizePopover(
                        toolState = state.toolState,
                        onSizeChange = { onToolStateChange(state.toolState.withActiveSize(it)) },
                        onClose = { activePopover = ActivePopover.NONE },
                    )
                }

                AnimatedVisibility(visible = hasMultiScoreProgram && activePopover == ActivePopover.NONE) {
                    ProgramNavCapsule(
                        currentNumber = activeProgramIdx + 1,
                        totalCount = state.programEntries.size,
                        canPrevious = activeProgramIdx > 0,
                        canNext = activeProgramIdx < state.programEntries.lastIndex,
                        isCompact = isCompact,
                        onPrevious = {
                            activePopover = ActivePopover.NONE
                            onPreviousScore()
                        },
                        onNext = {
                            activePopover = ActivePopover.NONE
                            onNextScore()
                        },
                        onOpenProgramPopup = {
                            activePopover = ActivePopover.NONE
                            programPopupOpen = true
                        },
                    )
                }

                Spacer(Modifier.height(8.dp))

                InkToolbar(
                    toolState = state.toolState,
                    autoRecognizeEnabled = state.autoRecognizeEnabled,
                    canUndo = state.canUndo,
                    canRedo = state.canRedo,
                    hasAnnotations = state.hasCurrentPageAnnotations,
                    activePopover = activePopover,
                    isCompact = isCompact,
                    onToolStateChange = { updated ->
                        if (updated.tool == InkTool.ERASER && activePopover == ActivePopover.SIZE) {
                            activePopover = ActivePopover.NONE
                        }
                        onToolStateChange(updated)
                    },
                    onToggleAutoRecognize = onToggleAutoRecognize,
                    onToggleColorPicker = {
                        activePopover = if (activePopover == ActivePopover.COLOR) ActivePopover.NONE else ActivePopover.COLOR
                    },
                    onToggleSizePicker = {
                        activePopover = if (activePopover == ActivePopover.SIZE) ActivePopover.NONE else ActivePopover.SIZE
                    },
                    onUndo = onUndo,
                    onRedo = onRedo,
                    onClearPage = onClearCurrentPage,
                )
            }
        }

        if (state.settingsOpen) {
            SettingsDialog(
                readingMode = state.readingMode,
                pagesPerView = state.pagesPerView,
                resolvedPagesPerView = activeColumns,
                halfPageTurnEnabled = state.halfPageTurnEnabled,
                enabledSymbolCategories = state.enabledSymbolCategories,
                onReadingModeChange = onReadingModeChange,
                onPagesPerViewChange = onPagesPerViewChange,
                onHalfPageTurnEnabledChange = onHalfPageTurnEnabledChange,
                onToggleSymbolCategory = onToggleSymbolCategory,
                onDismiss = onCloseSettings,
            )
        }

        if (programPopupOpen && state.programEntries.isNotEmpty()) {
            ProgramOrderPopup(
                folderName = state.programFolderName ?: "Programa",
                entries = state.programEntries,
                activeScoreId = state.activeProgramEntryId,
                onSelectScore = { entry ->
                    programPopupOpen = false
                    onSelectProgramScore(entry)
                },
                onCommitOrder = onCommitProgramOrder,
                onDismiss = { programPopupOpen = false },
            )
        }
    }
}

@Composable
fun SettingsDialog(
    readingMode: ReadingMode,
    pagesPerView: PagesPerView = PagesPerView.AUTO,
    resolvedPagesPerView: Int? = null,
    halfPageTurnEnabled: Boolean,
    enabledSymbolCategories: Set<SymbolCategory>,
    onReadingModeChange: (ReadingMode) -> Unit,
    onPagesPerViewChange: (PagesPerView) -> Unit = {},
    onHalfPageTurnEnabledChange: (Boolean) -> Unit,
    onToggleSymbolCategory: (SymbolCategory) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajustes") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Modo de lectura",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color(0xFFF59E0B),
                )
                ReadingModeOption(
                    title = "Continuo",
                    subtitle = "Desplazamiento vertical continuo entre páginas.",
                    selected = readingMode == ReadingMode.CONTINUOUS,
                    onClick = { onReadingModeChange(ReadingMode.CONTINUOUS) },
                )
                ReadingModeOption(
                    title = "Página a página",
                    subtitle = "Paso por bordes, teclado/pedal o deslizamiento.",
                    selected = readingMode == ReadingMode.SINGLE_PAGE,
                    onClick = { onReadingModeChange(ReadingMode.SINGLE_PAGE) },
                )
                if (readingMode == ReadingMode.SINGLE_PAGE) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (halfPageTurnEnabled) Color(0x22F59E0B) else Color(0x18FFFFFF),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onHalfPageTurnEnabledChange(!halfPageTurnEnabled) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Paso de media página",
                                    color = Color(0xFFF4F4F5),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "Adelanta media página (1 pág.) o la página izquierda del siguiente pliego (2–3 págs.).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFA1A1AA),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = halfPageTurnEnabled,
                                onCheckedChange = onHalfPageTurnEnabledChange,
                                colors = SwitchDefaults.colors(
                                    uncheckedThumbColor = Color(0xFFA1A1AA),
                                ),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Páginas en pantalla",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color(0xFFF59E0B),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PagesPerView.entries.forEach { option ->
                        val selected = pagesPerView == option
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) Color(0x33F59E0B) else Color(0x14FFFFFF),
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (selected) Color(0xFFF59E0B) else Color(0x26FFFFFF),
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPagesPerViewChange(option) }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(
                                    text = option.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) Color(0xFFF59E0B) else Color(0xFFE4E4E7),
                                )
                            }
                        }
                    }
                }
                val pagesHint = if (pagesPerView == PagesPerView.AUTO) {
                    val nowLabel = resolvedPagesPerView?.let { n ->
                        " (ahora: $n ${if (n == 1) "página" else "páginas"})"
                    }.orEmpty()
                    if (readingMode == ReadingMode.CONTINUOUS) {
                        "Auto-layout según el zoom y el tamaño de pantalla$nowLabel. Haz zoom para cambiar cuántas páginas caben por fila."
                    } else {
                        "Automático según el tamaño de la pantalla$nowLabel."
                    }
                } else {
                    val n = pagesPerView.fixedCount ?: 1
                    "Muestra $n ${if (n == 1) "página" else "páginas"} lado a lado."
                }
                Text(
                    text = pagesHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFA1A1AA),
                )

                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Símbolos de autorreconocimiento",
                    style = MaterialTheme.typography.titleSmall,
                    color = Color(0xFFF59E0B),
                )
                Text(
                    text = "Activa solo las categorías que quieras convertir automáticamente.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFA1A1AA),
                )
                SymbolCategory.entries.forEach { category ->
                    val checked = category in enabledSymbolCategories
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = if (checked) Color(0x1FF59E0B) else Color(0x14FFFFFF),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleSymbolCategory(category) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onToggleSymbolCategory(category) },
                            )
                            Spacer(Modifier.width(4.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = category.displayName,
                                    color = Color(0xFFF4F4F5),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = category.previewGlyphs,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFFA1A1AA),
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Cerrar")
            }
        },
    )
}

@Composable
private fun ReadingModeOption(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) Color(0x22F59E0B) else Color(0x18FFFFFF),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Spacer(Modifier.width(4.dp))
            Column {
                Text(
                    text = title,
                    color = Color(0xFFF4F4F5),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Color(0xFFA1A1AA))
            }
        }
    }
}

@Composable
private fun CollapsedToolPill(
    toolState: InkToolState,
    autoRecognizeEnabled: Boolean,
    onClick: () -> Unit,
) {
    val activeIcon = when (toolState.tool) {
        InkTool.PEN -> Icons.Default.Edit
        InkTool.HIGHLIGHTER -> Icons.Default.BorderColor
        InkTool.ERASER -> Icons.Default.AutoFixNormal
    }
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color(0xAA18181B),
    ) {
        Row(
            modifier = Modifier
                .clickable(onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = activeIcon,
                contentDescription = "Mostrar controles",
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(22.dp),
            )
            if (autoRecognizeEnabled && toolState.tool == InkTool.PEN) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = "Auto-símbolos activo",
                    tint = Color(0xFFF59E0B),
                    modifier = Modifier.size(18.dp),
                )
            }
            if (toolState.tool != InkTool.ERASER) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(toolState.activeColorArgb or 0xFF000000.toInt()))
                        .border(1.dp, Color(0x88FFFFFF), CircleShape),
                )
            }
            Icon(
                imageVector = Icons.Default.Tune,
                contentDescription = "Abrir barra",
                tint = Color(0xFFD4D4D8),
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyScoreState(
    errorMessage: String?,
    onOpenLibrary: () -> Unit,
    onOpenPdf: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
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
            text = "Abre un archivo PDF desde tu biblioteca.",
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
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(onClick = onOpenLibrary) {
                Text("Ir a Biblioteca")
            }
            OutlinedButton(onClick = onOpenPdf) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Abrir PDF")
            }
        }
    }
}

@Composable
private fun ProgramNavCapsule(
    currentNumber: Int,
    totalCount: Int,
    canPrevious: Boolean,
    canNext: Boolean,
    isCompact: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onOpenProgramPopup: () -> Unit,
) {
    val btnSize = if (isCompact) 40.dp else 46.dp
    val iconSize = if (isCompact) 24.dp else 28.dp
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = Color(0xE818181B),
        tonalElevation = 6.dp,
        border = BorderStroke(1.dp, Color(0x33FFFFFF)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = if (isCompact) 6.dp else 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(
                onClick = onPrevious,
                enabled = canPrevious,
                modifier = Modifier.size(btnSize),
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = "Archivo anterior",
                    tint = if (canPrevious) Color(0xFFF4F4F5) else Color(0xFF52525B),
                    modifier = Modifier.size(iconSize),
                )
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenProgramPopup)
                    .padding(horizontal = if (isCompact) 10.dp else 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                    contentDescription = "Lista de archivos",
                    tint = Color(0xFFF59E0B),
                    modifier = Modifier.size(if (isCompact) 20.dp else 22.dp),
                )
                Text(
                    text = "$currentNumber / $totalCount",
                    color = Color(0xFFF4F4F5),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
            }
            IconButton(
                onClick = onNext,
                enabled = canNext,
                modifier = Modifier.size(btnSize),
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = "Archivo siguiente",
                    tint = if (canNext) Color(0xFFF4F4F5) else Color(0xFF52525B),
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

@Composable
private fun TopScoreBar(
    title: String,
    driveCanEdit: Boolean?,
    driveSyncStatus: DriveSyncStatus,
    driveSyncMessage: String?,
    cropFitted: Boolean,
    isCompact: Boolean,
    onBackToLibrary: () -> Unit,
    onSyncDriveNow: () -> Unit,
    onToggleAutoCrop: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Surface(
        color = Color(0xDD18181B),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .windowInsetsPadding(
                    WindowInsets.systemBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .padding(horizontal = if (isCompact) 8.dp else 14.dp, vertical = if (isCompact) 8.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 6.dp else 10.dp),
        ) {
            IconButton(onClick = onBackToLibrary, modifier = Modifier.size(if (isCompact) 40.dp else 44.dp)) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Volver a la biblioteca",
                    tint = Color(0xFFF4F4F5),
                    modifier = Modifier.size(if (isCompact) 22.dp else 26.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = Color(0xFFF4F4F5),
                    style = if (isCompact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (driveCanEdit != null) {
                    val subtitle = when {
                        driveSyncStatus == DriveSyncStatus.ERROR && !driveSyncMessage.isNullOrBlank() ->
                            driveSyncMessage
                        !driveSyncMessage.isNullOrBlank() && driveSyncStatus == DriveSyncStatus.SYNCED ->
                            driveSyncMessage
                        driveCanEdit -> "Drive · Editable"
                        else -> "Drive · Solo lectura"
                    }
                    val subtitleColor = when (driveSyncStatus) {
                        DriveSyncStatus.ERROR -> Color(0xFFFCA5A5)
                        DriveSyncStatus.SYNCED -> Color(0xFF4ADE80)
                        else -> if (driveCanEdit) Color(0xFF93C5FD) else Color(0xFFA1A1AA)
                    }
                    Text(
                        text = subtitle,
                        color = subtitleColor,
                        style = if (isCompact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (driveCanEdit != null) {
                DriveSyncStatusIndicator(
                    status = driveSyncStatus,
                    isCompact = isCompact,
                    onRetry = onSyncDriveNow,
                )
            }
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (cropFitted) Color(0x33F59E0B) else Color(0x333F3F46),
            ) {
                Row(
                    modifier = Modifier
                        .clickable(onClick = onToggleAutoCrop)
                        .padding(
                            horizontal = if (isCompact) 10.dp else 14.dp,
                            vertical = 8.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.FitScreen,
                        contentDescription = "Ajustar a la pantalla",
                        tint = if (cropFitted) Color(0xFFF59E0B) else Color(0xFFD4D4D8),
                        modifier = Modifier.size(if (isCompact) 20.dp else 22.dp),
                    )
                    if (!isCompact) {
                        Text(
                            text = "Ajustar",
                            color = if (cropFitted) Color(0xFFF59E0B) else Color(0xFFD4D4D8),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
            IconButton(onClick = onOpenSettings, modifier = Modifier.size(if (isCompact) 40.dp else 44.dp)) {
                Icon(
                    imageVector = Icons.Default.Settings,
                    contentDescription = "Ajustes",
                    tint = Color(0xFFE4E4E7),
                    modifier = Modifier.size(if (isCompact) 22.dp else 26.dp),
                )
            }
        }
    }
}

@Composable
private fun DriveSyncStatusIndicator(
    status: DriveSyncStatus,
    isCompact: Boolean,
    onRetry: () -> Unit,
) {
    val tint = when (status) {
        DriveSyncStatus.SYNCED -> Color(0xFF4ADE80)
        DriveSyncStatus.PENDING, DriveSyncStatus.SYNCING -> Color(0xFFF59E0B)
        DriveSyncStatus.ERROR -> Color(0xFFFCA5A5)
        DriveSyncStatus.IDLE -> Color(0xFFA1A1AA)
    }
    val label = when (status) {
        DriveSyncStatus.SYNCED -> "Guardado"
        DriveSyncStatus.SYNCING -> "Guardando..."
        DriveSyncStatus.PENDING -> "Pendiente"
        DriveSyncStatus.ERROR -> "Reintentar"
        DriveSyncStatus.IDLE -> "Al día"
    }
    val icon = when (status) {
        DriveSyncStatus.SYNCED, DriveSyncStatus.IDLE -> Icons.Default.CloudDone
        DriveSyncStatus.ERROR -> Icons.Default.CloudOff
        else -> Icons.Default.CloudUpload
    }

    val showText = !isCompact || status == DriveSyncStatus.ERROR
    val content: @Composable (Modifier) -> Unit = { rowModifier ->
        Row(
            modifier = rowModifier.padding(
                horizontal = if (status == DriveSyncStatus.ERROR) 10.dp else 6.dp,
                vertical = 6.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (status == DriveSyncStatus.SYNCING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = tint,
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (showText) {
                Text(
                    text = label,
                    color = tint,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }

    if (status == DriveSyncStatus.ERROR) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color(0x33EF4444),
        ) {
            content(Modifier.clickable(onClick = onRetry))
        }
    } else {
        content(Modifier)
    }
}

@Composable
private fun InkToolbar(
    toolState: InkToolState,
    autoRecognizeEnabled: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    hasAnnotations: Boolean,
    activePopover: ActivePopover,
    isCompact: Boolean,
    onToolStateChange: (InkToolState) -> Unit,
    onToggleAutoRecognize: () -> Unit,
    onToggleColorPicker: () -> Unit,
    onToggleSizePicker: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClearPage: () -> Unit,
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
    val normalizedSize = ((toolState.activeSize - sizeRange.start) / (sizeRange.endInclusive - sizeRange.start))
        .coerceIn(0f, 1f)
    val previewDotDp = (5f + normalizedSize * 12f).dp

    val toolBtnSize = if (isCompact) 38.dp else 44.dp
    val actionBtnSize = if (isCompact) 36.dp else 42.dp
    val toolIconSize = if (isCompact) 21.dp else 24.dp

    Surface(
        shape = RoundedCornerShape(if (isCompact) 22.dp else 26.dp),
        color = Color(0xEB18181B),
        tonalElevation = 6.dp,
    ) {
        if (isCompact) {
            // Compact 2-row dock for phone widths (< 600dp) so every control stays reachable without clipping.
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ToolToggleIcon(
                        icon = Icons.Default.Edit,
                        contentDescription = "Lápiz",
                        selected = toolState.tool == InkTool.PEN,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onToolStateChange(toolState.withTool(InkTool.PEN)) },
                    )
                    ToolToggleIcon(
                        icon = Icons.Default.BorderColor,
                        contentDescription = "Subrayador",
                        selected = toolState.tool == InkTool.HIGHLIGHTER,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onToolStateChange(toolState.withTool(InkTool.HIGHLIGHTER)) },
                    )
                    ToolToggleIcon(
                        icon = Icons.Default.AutoFixNormal,
                        contentDescription = "Goma",
                        selected = toolState.tool == InkTool.ERASER,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onToolStateChange(toolState.withTool(InkTool.ERASER)) },
                    )
                    ToolToggleIcon(
                        icon = Icons.Default.AutoAwesome,
                        contentDescription = "Autorreconocimiento de símbolos",
                        selected = autoRecognizeEnabled,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = onToggleAutoRecognize,
                    )

                    ToolbarDivider()

                    IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(actionBtnSize)) {
                        Icon(
                            Icons.AutoMirrored.Filled.Undo,
                            contentDescription = "Deshacer",
                            tint = if (canUndo) Color(0xFFF4F4F5) else Color(0xFF52525B),
                            modifier = Modifier.size(toolIconSize),
                        )
                    }
                    IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.size(actionBtnSize)) {
                        Icon(
                            Icons.AutoMirrored.Filled.Redo,
                            contentDescription = "Rehacer",
                            tint = if (canRedo) Color(0xFFF4F4F5) else Color(0xFF52525B),
                            modifier = Modifier.size(toolIconSize),
                        )
                    }
                    IconButton(onClick = onClearPage, enabled = hasAnnotations, modifier = Modifier.size(actionBtnSize)) {
                        Icon(
                            Icons.Default.DeleteSweep,
                            contentDescription = "Borrar página",
                            tint = if (hasAnnotations) Color(0xFFF87171) else Color(0xFF52525B),
                            modifier = Modifier.size(toolIconSize),
                        )
                    }
                    ToolToggleIcon(
                        icon = Icons.Default.TouchApp,
                        contentDescription = "Permitir dibujar con dedo",
                        selected = toolState.allowFingerDrawing,
                        size = toolBtnSize,
                        iconSize = toolIconSize,
                        onClick = { onToolStateChange(toolState.copy(allowFingerDrawing = !toolState.allowFingerDrawing)) },
                    )
                }

                if (toolState.tool != InkTool.ERASER) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        quickColors.forEach { argb ->
                            ColorDot(
                                color = Color(argb or 0xFF000000.toInt()),
                                selected = (argb and 0x00FFFFFF) == activeRgb,
                                size = 32.dp,
                                onClick = { onToolStateChange(toolState.withActiveColor(argb)) },
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isCustomColor) Color(toolState.activeColorArgb or 0xFF000000.toInt()) else Color(0xFF27272A),
                                )
                                .border(
                                    width = if (activePopover == ActivePopover.COLOR || isCustomColor) 2.5.dp else 1.5.dp,
                                    brush = Brush.sweepGradient(
                                        listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                                    ),
                                    shape = CircleShape,
                                )
                                .clickable(onClick = onToggleColorPicker),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (!isCustomColor) {
                                Icon(
                                    imageVector = Icons.Default.Palette,
                                    contentDescription = "Selector de color",
                                    tint = Color(0xFFE4E4E7),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        ToolbarDivider()

                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(if (activePopover == ActivePopover.SIZE) Color(0x33F59E0B) else Color(0xFF27272A))
                                .border(
                                    width = 1.dp,
                                    color = if (activePopover == ActivePopover.SIZE) Color(0xFFF59E0B) else Color(0xFF3F3F46),
                                    shape = CircleShape,
                                )
                                .clickable(onClick = onToggleSizePicker),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(previewDotDp)
                                    .clip(CircleShape)
                                    .background(Color(toolState.activeColorArgb or 0xFF000000.toInt()))
                                    .border(0.5.dp, Color(0x40FFFFFF), CircleShape),
                            )
                        }
                    }
                }
            }
        } else {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                ToolToggleIcon(
                    icon = Icons.Default.AutoAwesome,
                    contentDescription = "Autorreconocimiento de símbolos",
                    selected = autoRecognizeEnabled,
                    onClick = onToggleAutoRecognize,
                )

                ToolbarDivider()

                quickColors.forEach { argb ->
                    ColorDot(
                        color = Color(argb or 0xFF000000.toInt()),
                        selected = (argb and 0x00FFFFFF) == activeRgb && toolState.tool != InkTool.ERASER,
                        onClick = { onToolStateChange(toolState.withActiveColor(argb)) },
                    )
                }

                // Custom color picker trigger.
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (isCustomColor && toolState.tool != InkTool.ERASER) {
                                Color(toolState.activeColorArgb or 0xFF000000.toInt())
                            } else {
                                Color(0xFF27272A)
                            },
                        )
                        .border(
                            width = if (activePopover == ActivePopover.COLOR || isCustomColor) 2.5.dp else 1.5.dp,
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
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Stroke thickness popover trigger (hidden when erasing).
                if (toolState.tool != InkTool.ERASER) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(if (activePopover == ActivePopover.SIZE) Color(0x33F59E0B) else Color(0xFF27272A))
                            .border(
                                width = 1.dp,
                                color = if (activePopover == ActivePopover.SIZE) Color(0xFFF59E0B) else Color(0xFF3F3F46),
                                shape = CircleShape,
                            )
                            .clickable(onClick = onToggleSizePicker),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(previewDotDp)
                                .clip(CircleShape)
                                .background(Color(toolState.activeColorArgb or 0xFF000000.toInt()))
                                .border(0.5.dp, Color(0x40FFFFFF), CircleShape),
                        )
                    }
                }

                ToolbarDivider()

                IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.size(42.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Undo,
                        contentDescription = "Deshacer",
                        tint = if (canUndo) Color(0xFFF4F4F5) else Color(0xFF52525B),
                        modifier = Modifier.size(24.dp),
                    )
                }
                IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.size(42.dp)) {
                    Icon(
                        Icons.AutoMirrored.Filled.Redo,
                        contentDescription = "Rehacer",
                        tint = if (canRedo) Color(0xFFF4F4F5) else Color(0xFF52525B),
                        modifier = Modifier.size(24.dp),
                    )
                }
                IconButton(onClick = onClearPage, enabled = hasAnnotations, modifier = Modifier.size(42.dp)) {
                    Icon(
                        Icons.Default.DeleteSweep,
                        contentDescription = "Borrar página",
                        tint = if (hasAnnotations) Color(0xFFF87171) else Color(0xFF52525B),
                        modifier = Modifier.size(24.dp),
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
}

@Suppress("DEPRECATION")
@Composable
private fun StrokeSizePopover(
    toolState: InkToolState,
    onSizeChange: (Float) -> Unit,
    onClose: () -> Unit,
) {
    val isHighlighter = toolState.tool == InkTool.HIGHLIGHTER
    val sizeRange = if (isHighlighter) {
        InkToolState.MIN_HIGHLIGHTER_SIZE..InkToolState.MAX_HIGHLIGHTER_SIZE
    } else {
        InkToolState.MIN_PEN_SIZE..InkToolState.MAX_PEN_SIZE
    }
    val normalized = ((toolState.activeSize - sizeRange.start) / (sizeRange.endInclusive - sizeRange.start))
        .coerceIn(0f, 1f)
    val previewDp = (5f + normalized * 18f).dp

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xF518181B),
        tonalElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 260.dp, max = 340.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (isHighlighter) "Grosor subrayador" else "Grosor lápiz",
                    color = Color(0xFFF4F4F5),
                    style = MaterialTheme.typography.labelLarge,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Cerrar", tint = Color(0xFFA1A1AA), modifier = Modifier.size(16.dp))
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier.size(26.dp),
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
                    onValueChange = onSizeChange,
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

@Composable
private fun ColorPickerPopover(
    currentOpaqueArgb: Int,
    isCompact: Boolean,
    onColorSelected: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val initialHsv = remember { argbToHsv(currentOpaqueArgb) }
    var hue by remember { mutableFloatStateOf(initialHsv[0]) }
    var saturation by remember { mutableFloatStateOf(initialHsv[1]) }
    var brightness by remember { mutableFloatStateOf(initialHsv[2]) }

    // Sync sliders when an external preset/toolbar color is chosen, preserving hue/sat on achromatic drags.
    LaunchedEffect(currentOpaqueArgb) {
        if ((hsvToArgb(hue, saturation, brightness) and 0x00FFFFFF) != (currentOpaqueArgb and 0x00FFFFFF)) {
            val hsv = argbToHsv(currentOpaqueArgb)
            if (hsv[1] > 0f) hue = hsv[0]
            if (hsv[2] > 0f) saturation = hsv[1]
            brightness = hsv[2]
        }
    }

    val liveColor = Color(currentOpaqueArgb)
    val lightPreview = isLightColor(currentOpaqueArgb)
    val swatches = listOf(
        InkToolState.COLOR_WHITE,
        0xFF52525B.toInt(),
        InkToolState.COLOR_GRAPHITE,
        InkToolState.COLOR_DIRECTOR_RED,
        0xFFE65100.toInt(),
        0xFFFBC02D.toInt(),
        0xFF2E7D32.toInt(),
        0xFF00838F.toInt(),
        0xFF0288D1.toInt(),
        InkToolState.COLOR_COBALT,
        0xFF6A1B9A.toInt(),
        0xFFC2185B.toInt(),
    )
    val dotSize = if (isCompact) 34.dp else 36.dp

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Color(0xF518181B),
        tonalElevation = 8.dp,
        modifier = Modifier.border(1.dp, Color(0x26FFFFFF), RoundedCornerShape(20.dp)),
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 280.dp, max = if (isCompact) 328.dp else 360.dp)
                .padding(if (isCompact) 12.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (isCompact) 10.dp else 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Color",
                    color = Color(0xFFF4F4F5),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Cerrar",
                        tint = Color(0xFFA1A1AA),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Prominent live preview so the user sees the mixed color immediately without looking at the toolbar.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompact) 38.dp else 42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(liveColor)
                    .border(
                        width = 1.dp,
                        color = if (lightPreview) Color(0x40000000) else Color(0x38FFFFFF),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = formatOpaqueHex(currentOpaqueArgb),
                    color = if (lightPreview) Color(0xCC18181B) else Color(0xE6F4F4F5),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                swatches.chunked(6).forEach { rowSwatches ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        rowSwatches.forEach { argb ->
                            ColorDot(
                                color = Color(argb),
                                selected = (argb and 0x00FFFFFF) == (currentOpaqueArgb and 0x00FFFFFF),
                                size = dotSize,
                                onClick = { onColorSelected(argb) },
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ColorGradientSlider(
                    label = "Tono",
                    value = hue,
                    valueRange = 0f..360f,
                    gradientColors = HUE_GRADIENT_COLORS,
                    thumbColor = Color(hsvToArgb(hue, 1f, 1f)),
                    onValueChange = { nextHue ->
                        val updated = hsvAfterHueDrag(nextHue, saturation, brightness)
                        hue = updated[0]
                        saturation = updated[1]
                        brightness = updated[2]
                        onColorSelected(hsvToArgb(hue, saturation, brightness))
                    },
                )
                ColorGradientSlider(
                    label = "Saturación",
                    value = saturation,
                    valueRange = 0f..1f,
                    gradientColors = listOf(
                        Color(hsvToArgb(hue, 0f, brightness)),
                        Color(hsvToArgb(hue, 1f, brightness)),
                    ),
                    thumbColor = liveColor,
                    onValueChange = { nextSat ->
                        saturation = nextSat
                        onColorSelected(hsvToArgb(hue, saturation, brightness))
                    },
                )
                ColorGradientSlider(
                    label = "Brillo",
                    value = brightness,
                    valueRange = 0f..1f,
                    gradientColors = listOf(
                        Color.Black,
                        Color(hsvToArgb(hue, saturation, 1f)),
                    ),
                    thumbColor = liveColor,
                    onValueChange = { nextVal ->
                        brightness = nextVal
                        onColorSelected(hsvToArgb(hue, saturation, brightness))
                    },
                )
            }
        }
    }
}

private val HUE_GRADIENT_COLORS = listOf(
    Color.Red,
    Color.Yellow,
    Color.Green,
    Color.Cyan,
    Color.Blue,
    Color.Magenta,
    Color.Red,
)

@Composable
private fun ColorGradientSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    gradientColors: List<Color>,
    thumbColor: Color,
    onValueChange: (Float) -> Unit,
) {
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val thumbSize = 22.dp
    val trackHeight = 14.dp
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-5f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            color = Color(0xFFA1A1AA),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.width(62.dp),
        )
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .height(30.dp)
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange)
                    setProgress { target ->
                        latestOnValueChange(target.coerceIn(valueRange.start, valueRange.endInclusive))
                        true
                    }
                }
                .pointerInput(valueRange) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val thumbRadiusPx = thumbSize.toPx() * 0.5f
                        val usableWidth = (size.width - thumbRadiusPx * 2f).coerceAtLeast(1f)
                        fun emitForX(x: Float) {
                            val frac = ((x - thumbRadiusPx) / usableWidth).coerceIn(0f, 1f)
                            latestOnValueChange(valueRange.start + frac * span)
                        }
                        down.consume()
                        emitForX(down.position.x)
                        while (true) {
                            val event = awaitPointerEvent()
                            val active = event.changes.firstOrNull { it.pressed } ?: break
                            active.consume()
                            emitForX(active.position.x)
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val trackShape = RoundedCornerShape(trackHeight / 2)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(trackHeight)
                    .clip(trackShape)
                    .background(Brush.horizontalGradient(gradientColors))
                    .border(1.dp, Color(0x33FFFFFF), trackShape),
            )
            val travelDp = (maxWidth - thumbSize).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier
                    .offset { IntOffset(x = (travelDp * fraction).roundToPx(), y = 0) }
                    .size(thumbSize)
                    .clip(CircleShape)
                    .border(1.dp, Color(0x66000000), CircleShape)
                    .padding(1.dp)
                    .clip(CircleShape)
                    .border(2.dp, Color.White, CircleShape)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(thumbColor),
            )
        }
    }
}

@Composable
private fun ToolToggleIcon(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    size: androidx.compose.ui.unit.Dp = 44.dp,
    iconSize: androidx.compose.ui.unit.Dp = 24.dp,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (selected) Color(0x33F59E0B) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) Color(0xFFF59E0B) else Color(0xFFE4E4E7),
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun ColorDot(
    color: Color,
    selected: Boolean,
    size: androidx.compose.ui.unit.Dp = 34.dp,
    onClick: () -> Unit,
) {
    val innerBorder = if (color.red * 0.299f + color.green * 0.587f + color.blue * 0.114f > 0.62f) {
        Color(0x38000000)
    } else {
        Color(0x33FFFFFF)
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .border(
                width = if (selected) 2.5.dp else 1.dp,
                color = if (selected) Color(0xFFF59E0B) else Color(0xFF52525B),
                shape = CircleShape,
            )
            .padding(4.dp)
            .clip(CircleShape)
            .background(color)
            .border(0.75.dp, innerBorder, CircleShape),
    )
}

@Composable
private fun ToolbarDivider() {
    Box(
        modifier = Modifier
            .padding(horizontal = 2.dp)
            .size(width = 1.dp, height = 28.dp)
            .background(Color(0xFF3F3F46)),
    )
}

internal fun hsvAfterHueDrag(newHue: Float, currentSat: Float, currentVal: Float): FloatArray {
    val sat = if (currentSat < 0.01f) 0.80f else currentSat
    val value = if (currentVal < 0.15f && currentSat < 0.01f) 0.85f else currentVal
    return floatArrayOf(((newHue % 360f) + 360f) % 360f, sat, value)
}

internal fun isLightColor(argb: Int): Boolean {
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    return (0.299f * r + 0.587f * g + 0.114f * b) > 0.62f
}

internal fun formatOpaqueHex(argb: Int): String {
    val hex = (argb and 0x00FFFFFF).toString(16).uppercase().padStart(6, '0')
    return "#$hex"
}

internal fun argbToHsv(argb: Int): FloatArray {
    val r = ((argb ushr 16) and 0xFF) / 255f
    val g = ((argb ushr 8) and 0xFF) / 255f
    val b = (argb and 0xFF) / 255f
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val delta = maxC - minC
    val h = when {
        delta < 1e-5f -> 0f
        maxC == r -> 60f * (((g - b) / delta) % 6f)
        maxC == g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }.let { if (it < 0f) it + 360f else it }
    val s = if (maxC < 1e-5f) 0f else delta / maxC
    return floatArrayOf(h, s, maxC)
}

internal fun hsvToArgb(hue: Float, sat: Float, value: Float): Int {
    val h = ((hue % 360f) + 360f) % 360f
    val s = sat.coerceIn(0f, 1f)
    val v = value.coerceIn(0f, 1f)
    val c = v * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = v - c
    val (rf, gf, bf) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val r = ((rf + m) * 255f).roundToInt().coerceIn(0, 255)
    val g = ((gf + m) * 255f).roundToInt().coerceIn(0, 255)
    val b = ((bf + m) * 255f).roundToInt().coerceIn(0, 255)
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}
