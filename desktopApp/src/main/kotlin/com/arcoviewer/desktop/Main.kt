package com.arcoviewer.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.arcoviewer.app.DesktopAppController
import com.arcoviewer.app.DesktopAppScreen
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.storage.DesktopAppDirs
import com.arcoviewer.app.ui.DesktopNativePickers
import com.arcoviewer.app.ui.DesktopOAuthConfigDialog
import com.arcoviewer.app.ui.DesktopScoreCanvas
import com.arcoviewer.app.ui.LibraryScreen
import com.arcoviewer.app.ui.ScoreViewerScreen
import com.arcoviewer.app.ui.SettingsDialog
import java.io.File
import javax.imageio.ImageIO

private val ArcoDarkColorScheme = darkColorScheme(
    primary = Color(0xFFF59E0B),
    onPrimary = Color(0xFF141416),
    background = Color(0xFF141416),
    surface = Color(0xFF18181B),
    onBackground = Color(0xFFF4F4F5),
    onSurface = Color(0xFFF4F4F5),
)

fun main(args: Array<String>) {
    // Keep sqlite-jdbc native DLL extraction inside our writable AppData cache folder
    // so locked-down TEMP directories never block startup on Windows.
    val sqliteTmp = File(DesktopAppDirs.cacheDir(), "sqlite_tmp").apply { mkdirs() }
    System.setProperty("org.sqlite.tmpdir", sqliteTmp.absolutePath)

    // Allow launching with a PDF file path argument (e.g. Windows "Open with ArcoViewer").
    val initialPdfArg = args.firstOrNull()?.let(::File)?.takeIf {
        it.exists() && it.isFile && it.name.endsWith(".pdf", ignoreCase = true)
    }

    application {
        val controller = remember {
            DesktopAppController().also { ctrl ->
                if (initialPdfArg != null) {
                    ctrl.openSingleLocalPdf(initialPdfArg)
                }
            }
        }
        DisposableEffect(controller) {
            onDispose { controller.close() }
        }

        val windowState = rememberWindowState(width = 1280.dp, height = 860.dp)
        var preFullscreenPlacement by remember { mutableStateOf(WindowPlacement.Floating) }

        val windowTitle = if (controller.activeScreen == DesktopAppScreen.VIEWER && controller.viewerState.title.isNotBlank()) {
            "${controller.viewerState.title} — ArcoViewer"
        } else {
            "ArcoViewer"
        }

        val windowIcon = remember {
            runCatching {
                val cl = Thread.currentThread().contextClassLoader ?: DesktopAppController::class.java.classLoader
                cl?.getResourceAsStream("icon.png")
                    ?.use { ImageIO.read(it)?.toComposeImageBitmap()?.let(::BitmapPainter) }
            }.getOrNull()
        }

        Window(
            onCloseRequest = {
                controller.close()
                exitApplication()
            },
            state = windowState,
            title = windowTitle,
            icon = windowIcon,
            onPreviewKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown) return@Window false

                if (event.key == Key.F11) {
                    if (windowState.placement == WindowPlacement.Fullscreen) {
                        windowState.placement = preFullscreenPlacement
                    } else {
                        preFullscreenPlacement = windowState.placement
                        windowState.placement = WindowPlacement.Fullscreen
                    }
                    return@Window true
                }

                // Never intercept keyboard input while modal dialogs are open.
                if (controller.oauthConfigDialogOpen || controller.viewerState.settingsOpen) {
                    return@Window false
                }

                if (controller.activeScreen != DesktopAppScreen.VIEWER) {
                    return@Window false
                }

                // Viewer keyboard & Bluetooth/USB page-turn pedal shortcuts
                val state = controller.viewerState
                if (event.isCtrlPressed) {
                    when (event.key) {
                        Key.Z -> {
                            controller.applyUndo()
                            return@Window true
                        }
                        Key.Y -> {
                            controller.applyRedo()
                            return@Window true
                        }
                        Key.Equals, Key.NumPadAdd -> {
                            controller.viewportController.zoomIn()
                            return@Window true
                        }
                        Key.Minus, Key.NumPadSubtract -> {
                            controller.viewportController.zoomOut()
                            return@Window true
                        }
                        Key.Zero -> {
                            controller.viewportController.resetZoom()
                            return@Window true
                        }
                    }
                }

                when (event.key) {
                    Key.PageDown, Key.DirectionRight, Key.DirectionDown, Key.Spacebar -> {
                        if (state.readingMode == ReadingMode.CONTINUOUS) {
                            controller.viewportController.scrollContinuousByViewport(+1)
                        } else {
                            controller.stepSinglePage(+1)
                        }
                        true
                    }
                    Key.PageUp, Key.DirectionLeft, Key.DirectionUp -> {
                        if (state.readingMode == ReadingMode.CONTINUOUS) {
                            controller.viewportController.scrollContinuousByViewport(-1)
                        } else {
                            controller.stepSinglePage(-1)
                        }
                        true
                    }
                    Key.P -> {
                        controller.updateToolState(state.toolState.withTool(InkTool.PEN).copy(allowFingerDrawing = true))
                        true
                    }
                    Key.H -> {
                        controller.updateToolState(state.toolState.withTool(InkTool.HIGHLIGHTER).copy(allowFingerDrawing = true))
                        true
                    }
                    Key.E -> {
                        controller.updateToolState(state.toolState.toggleEraser().copy(allowFingerDrawing = true))
                        true
                    }
                    Key.D -> {
                        controller.updateToolState(state.toolState.copy(allowFingerDrawing = !state.toolState.allowFingerDrawing))
                        true
                    }
                    else -> false
                }
            },
            // Bubble phase: dialogs consume Escape first; only unhandled Escape triggers screen navigation.
            onKeyEvent = { event ->
                if (event.type != KeyEventType.KeyDown || event.key != Key.Escape) return@Window false
                if (controller.oauthConfigDialogOpen) return@Window false
                if (controller.viewerState.settingsOpen) {
                    controller.setSettingsOpen(false)
                    return@Window true
                }
                when (controller.activeScreen) {
                    DesktopAppScreen.LIBRARY -> {
                        if (!controller.libraryState.isAtRoot) {
                            controller.navigateUpFolder()
                            true
                        } else {
                            false
                        }
                    }
                    DesktopAppScreen.VIEWER -> {
                        if (controller.viewerState.toolbarVisible) {
                            controller.toggleToolbar()
                        } else {
                            controller.returnToLibrary()
                        }
                        true
                    }
                }
            },
        ) {
            MaterialTheme(colorScheme = ArcoDarkColorScheme) {
                when (controller.activeScreen) {
                    DesktopAppScreen.LIBRARY -> {
                        LibraryScreen(
                            state = controller.libraryState,
                            onConnectDrive = { controller.connectDrive() },
                            onPinDriveUrl = { controller.pinDriveUrl(it) },
                            onAddLocalFolder = {
                                DesktopNativePickers.pickFolder("Seleccionar carpeta de partituras", owner = window)?.let {
                                    controller.addLocalFolder(it)
                                }
                            },
                            onOpenLocalPdf = {
                                DesktopNativePickers.pickFile("Abrir partitura PDF", "pdf", owner = window)?.let {
                                    controller.openSingleLocalPdf(it)
                                }
                            },
                            onOpenSettings = { controller.setSettingsOpen(true) },
                            onOpenFavoriteFolder = { controller.openFavoriteFolder(it) },
                            onSyncFavoriteFolder = { controller.syncFavoriteFolder(it) },
                            onRemoveFavoriteFolder = { controller.removeFavoriteFolder(it) },
                            onOpenDriveFolder = { controller.openDriveFolder(it) },
                            onTogglePinnedDriveFolderFavorite = { controller.togglePinnedDriveFolderFavorite(it) },
                            onSyncDriveFolder = {
                                controller.syncDriveFolderOffline(it.folderId, it.folderId, it.resourceKey)
                            },
                            onRemoveDriveFolder = { controller.unpinDriveFolder(it) },
                            onOpenLocalFolder = { controller.openLocalFolder(it) },
                            onToggleRootLocalFolderFavorite = { controller.toggleRootLocalFolderFavorite(it) },
                            onRemoveLocalFolder = { controller.removeLocalFolder(it) },
                            onNavigateBreadcrumb = { controller.navigateBreadcrumb(it) },
                            onNavigateUpFolder = { controller.navigateUpFolder() },
                            onRefreshCurrentFolder = { controller.refreshCurrentFolder() },
                            onSyncCurrentFolder = { controller.syncCurrentFolder() },
                            onOpenDriveItem = { controller.openDriveItem(it) },
                            onToggleDriveFolderFavorite = { controller.toggleDriveFolderFavorite(it) },
                            onSyncDriveSubfolder = {
                                controller.syncDriveFolderOffline(it.fileId, it.rootFolderId, null)
                            },
                            onOpenLocalItem = { controller.openLocalItem(it) },
                            onToggleLocalFolderFavorite = { controller.toggleLocalFolderFavorite(it) },
                            onCommitCurrentFolderOrder = { controller.commitCurrentFolderOrder(it) },
                            onSelectProgramScoreFromLibrary = { controller.selectProgramScoreFromLibrary(it) },
                            onDismissMessage = { controller.dismissLibraryMessage() },
                        )
                        if (controller.viewerState.settingsOpen) {
                            SettingsDialog(
                                readingMode = controller.viewerState.readingMode,
                                pagesPerView = controller.viewerState.pagesPerView,
                                halfPageTurnEnabled = controller.viewerState.halfPageTurnEnabled,
                                enabledSymbolCategories = controller.viewerState.enabledSymbolCategories,
                                onReadingModeChange = { controller.setReadingMode(it) },
                                onPagesPerViewChange = { controller.setPagesPerView(it) },
                                onHalfPageTurnEnabledChange = { controller.setHalfPageTurnEnabled(it) },
                                onToggleSymbolCategory = { controller.toggleSymbolCategory(it) },
                                onDismiss = { controller.setSettingsOpen(false) },
                            )
                        }
                    }

                    DesktopAppScreen.VIEWER -> {
                        val vState = controller.viewerStateWithAnnotations()
                        ScoreViewerScreen(
                            state = vState,
                            scoreCanvas = { modifier, onDismissPopovers ->
                                DesktopScoreCanvas(
                                    modifier = modifier,
                                    documentKey = vState.documentId,
                                    readingMode = vState.readingMode,
                                    pagesPerViewMode = vState.pagesPerView,
                                    pagesPerView = vState.effectivePagesPerView,
                                    halfTurnStep = vState.halfTurnStep,
                                    pageDimensions = vState.pageDimensions,
                                    singlePageIndex = vState.pageIndex,
                                    renderedPages = controller.renderedPages,
                                    strokesByPage = controller.strokesByPage,
                                    symbolsByPage = vState.symbolsByPage,
                                    toolState = vState.toolState,
                                    cropCommandSeq = vState.cropCommandSeq,
                                    cropCommandValue = vState.cropCommandValue,
                                    symbolRenderer = controller.symbolRenderer,
                                    viewportController = controller.viewportController,
                                    onAnnotationsCommitted = { p, strokes, syms, added ->
                                        controller.commitAnnotations(p, strokes, syms, added)
                                    },
                                    onPreviousPage = { controller.stepSinglePage(-1) },
                                    onNextPage = { controller.stepSinglePage(+1) },
                                    onVisiblePageChanged = { controller.onVisiblePageChanged(it) },
                                    onAutoColumnsChanged = { controller.setEffectivePagesPerView(it) },
                                    onRequestPage = { controller.ensurePageLoaded(it) },
                                    onToggleToolbar = {
                                        onDismissPopovers()
                                        controller.toggleToolbar()
                                    },
                                    onManualViewportAdjusted = { controller.onManualViewportAdjusted() },
                                )
                            },
                            onOpenLibrary = { controller.returnToLibrary() },
                            onOpenPdf = {
                                DesktopNativePickers.pickFile("Abrir partitura PDF", "pdf", owner = window)?.let {
                                    controller.openSingleLocalPdf(it)
                                }
                            },
                            onPreviousScore = { controller.stepProgramScore(-1) },
                            onNextScore = { controller.stepProgramScore(+1) },
                            onSelectProgramScore = { controller.openFromActiveProgram(it) },
                            onCommitProgramOrder = { controller.commitActiveProgramOrder(it) },
                            onToggleToolbar = { controller.toggleToolbar() },
                            onToggleAutoCrop = { controller.toggleAutoCrop() },
                            onSyncDriveNow = {
                                vState.driveFileId?.let { controller.syncDriveFileNow(it, interactive = true) }
                            },
                            onOpenSettings = { controller.setSettingsOpen(true) },
                            onCloseSettings = { controller.setSettingsOpen(false) },
                            onReadingModeChange = { controller.setReadingMode(it) },
                            onPagesPerViewChange = { controller.setPagesPerView(it) },
                            onEffectivePagesPerViewChanged = { controller.setEffectivePagesPerView(it) },
                            onHalfPageTurnEnabledChange = { controller.setHalfPageTurnEnabled(it) },
                            onToggleAutoRecognize = { controller.toggleAutoRecognize() },
                            onToggleSymbolCategory = { controller.toggleSymbolCategory(it) },
                            onToolStateChange = { controller.updateToolState(it) },
                            onUndo = { controller.applyUndo() },
                            onRedo = { controller.applyRedo() },
                            onClearCurrentPage = { controller.clearCurrentPage() },
                        )
                    }
                }

                if (controller.oauthConfigDialogOpen) {
                    DesktopOAuthConfigDialog(
                        configPath = controller.driveAuth.clientConfigFile.absolutePath,
                        initialError = controller.oauthConfigError,
                        onPickJsonFile = {
                            DesktopNativePickers.pickFile("Seleccionar JSON OAuth de Google", "json", owner = window)
                                ?.takeIf { it.exists() && it.length() in 1L..1_000_000L }
                                ?.let { file -> runCatching { file.readText(Charsets.UTF_8) }.getOrNull() }
                        },
                        onSaveJson = { controller.saveOAuthConfigAndConnect(it) },
                        onDismiss = { controller.dismissOAuthConfigDialog() },
                    )
                }
            }
        }
    }
}
