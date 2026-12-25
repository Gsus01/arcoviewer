package com.arcoviewer.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import com.arcoviewer.app.ui.ArcoTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.FavoriteFolderEntity
import com.arcoviewer.app.data.FolderScoreOrderEntity
import com.arcoviewer.app.data.LocalFolderEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import com.arcoviewer.app.drive.DriveApiException
import com.arcoviewer.app.drive.DriveAuthManager
import com.arcoviewer.app.drive.DriveAuthOutcome
import com.arcoviewer.app.drive.DriveRepository
import com.arcoviewer.app.drive.DriveSyncEngine
import com.arcoviewer.app.drive.DriveSyncWorker
import com.arcoviewer.app.drive.PinLinkResult
import com.arcoviewer.app.drive.SyncItemResult
import com.arcoviewer.app.ink.DocumentUndoHistory
import com.arcoviewer.app.ink.InkStroke
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.ScoreAnnotationView
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.MusicSymbolRecognizer
import com.arcoviewer.app.music.StrokeGroupBounds
import com.arcoviewer.app.music.StrokeRasterizer
import com.arcoviewer.app.music.SymbolCategory
import com.arcoviewer.app.pdf.PagesPerView
import com.arcoviewer.app.pdf.PdfDocumentController
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.pdf.RenderedPage
import com.arcoviewer.app.pdf.SpreadNavigation
import com.arcoviewer.app.storage.AnnotationWriter
import com.arcoviewer.app.storage.ArcoStrokeStore
import com.arcoviewer.app.storage.DocumentAnnotations
import com.arcoviewer.app.storage.LocalBrowserItem
import com.arcoviewer.app.storage.LocalFolderBrowser
import com.arcoviewer.app.storage.ScoreOrderManager
import com.arcoviewer.app.storage.uri
import com.arcoviewer.app.ui.DriveSyncStatus
import com.arcoviewer.app.ui.FolderCrumb
import com.arcoviewer.app.ui.LibraryScreen
import com.arcoviewer.app.ui.LibraryUiState
import com.arcoviewer.app.ui.ProgramScoreEntry
import com.arcoviewer.app.ui.ScoreViewerScreen
import com.arcoviewer.app.ui.ScoreViewerUiState
import com.arcoviewer.app.ui.SettingsDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

private enum class AppScreen {
    LIBRARY,
    VIEWER,
}

private data class ActiveFolderProgram(
    val folderKey: String,
    val folderName: String,
    val driveItemsById: Map<String, DriveItemEntity> = emptyMap(),
    val localItemsById: Map<String, LocalBrowserItem> = emptyMap(),
    val entries: List<ProgramScoreEntry> = emptyList(),
)

private data class PageAnnotations(
    val strokes: List<InkStroke> = emptyList(),
    val symbols: List<MusicSymbolAnnotation> = emptyList(),
)

private data class PendingRecognitionGroup(
    val documentId: String,
    val pageIndex: Int,
    val strokes: List<InkStroke>,
    val bounds: StrokeGroupBounds,
    val colorArgb: Int,
    val strokeWidth: Float,
)

class MainActivity : ComponentActivity() {

    private lateinit var strokeStore: ArcoStrokeStore
    private lateinit var annotationWriter: AnnotationWriter
    private lateinit var driveDao: DriveDao
    private lateinit var driveAuth: DriveAuthManager
    private lateinit var driveRepository: DriveRepository
    private lateinit var driveSyncEngine: DriveSyncEngine
    private lateinit var symbolRecognizer: MusicSymbolRecognizer

    private var controller: PdfDocumentController? = null
    private var annotationViewRef: ScoreAnnotationView? = null
    private var openDocumentJob: Job? = null
    private var openDocumentSeq: Long = 0L
    private val pageLoadJobs = mutableListOf<Job>()
    private val inFlightPages = mutableSetOf<String>()
    private var editCount = 0
    private var driveSyncDebounceJob: Job? = null
    private var pendingRecogGroup: PendingRecognitionGroup? = null
    private var recogTimerJob: Job? = null
    private var folderItemsJob: Job? = null
    private val history = DocumentUndoHistory<PageAnnotations>()

    private var lastStylusButtonTimeMs = 0L
    private var lastStylusButtonId = -1
    private var pendingDriveAction: (suspend (String) -> Unit)? = null
    private var activeProgram: ActiveFolderProgram? = null

    private var activeScreen by mutableStateOf(AppScreen.LIBRARY)
    private var uiState by mutableStateOf(ScoreViewerUiState())
    private var androidRenderedPages by mutableStateOf<Map<Int, RenderedPage>>(emptyMap())
    private var androidStrokesByPage by mutableStateOf<Map<Int, List<InkStroke>>>(emptyMap())
    private var libraryState by mutableStateOf(LibraryUiState())

    private fun currentVisiblePageIndices(): List<Int> =
        SpreadNavigation.visiblePages(
            readingMode = uiState.readingMode,
            pageIndex = uiState.pageIndex,
            halfTurnStep = uiState.halfTurnStep,
            columns = uiState.effectivePagesPerView,
            pageCount = uiState.pageCount,
        )

    private fun hasCurrentPageAnnotations(
        strokes: Map<Int, List<InkStroke>> = androidStrokesByPage,
        symbols: Map<Int, List<MusicSymbolAnnotation>> = uiState.symbolsByPage,
    ): Boolean = currentVisiblePageIndices().any { page ->
        strokes[page].orEmpty().isNotEmpty() || symbols[page].orEmpty().isNotEmpty()
    }

    private val openPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            activeProgram = null
            openPdfUri(uri, programEntryId = null)
        }
    }

    private val openLocalFolderLauncher = registerForActivityResult(
        object : ActivityResultContracts.OpenDocumentTree() {
            override fun createIntent(context: android.content.Context, input: Uri?): Intent {
                return super.createIntent(context, input).apply {
                    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                }
            }
        },
    ) { treeUri: Uri? ->
        if (treeUri != null) {
            if (treeUri.authority?.contains("com.google.android.apps.docs", ignoreCase = true) == true) {
                setLibraryError("Para carpetas de Google Drive usa 'Carpeta de Google Drive'.")
                return@registerForActivityResult
            }
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try {
                contentResolver.takePersistableUriPermission(treeUri, flags)
            } catch (_: SecurityException) {
                try {
                    contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: SecurityException) {
                }
            }
            addLocalFolder(treeUri)
        }
    }

    private val driveConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            driveAuth.parseConsentResult(result.data)
                .onSuccess { token ->
                    libraryState = libraryState.copy(
                        isDriveConnected = true,
                        statusMessage = "Conectado a Google Drive.",
                        isErrorStatus = false,
                    )
                    DriveSyncWorker.enqueue(this)
                    val action = pendingDriveAction
                    pendingDriveAction = null
                    if (action != null) {
                        lifecycleScope.launch { runCatchingDriveAction(token, action) }
                    }
                }
                .onFailure { err ->
                    pendingDriveAction = null
                    setLibraryError(err.message ?: "No se pudo completar el acceso a Google Drive.")
                }
        } else {
            pendingDriveAction = null
            setLibraryError("Inicio de sesión con Google Drive cancelado.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as ArcoApplication
        strokeStore = app.strokeStore
        annotationWriter = app.annotationWriter
        driveAuth = app.driveAuth
        driveDao = app.driveDao
        driveRepository = app.driveRepository
        driveSyncEngine = app.driveSyncEngine
        symbolRecognizer = MusicSymbolRecognizer(this)

        val prefs = getPreferences(MODE_PRIVATE)
        val savedModeName = prefs.getString(PREF_READING_MODE, ReadingMode.CONTINUOUS.name)
        val savedMode = ReadingMode.entries.firstOrNull { it.name == savedModeName } ?: ReadingMode.CONTINUOUS
        val savedPagesPerViewName = prefs.getString(PREF_PAGES_PER_VIEW, PagesPerView.AUTO.name)
        val savedPagesPerView = PagesPerView.entries.firstOrNull { it.name == savedPagesPerViewName } ?: PagesPerView.AUTO
        val savedHalfPageTurn = prefs.getBoolean(PREF_HALF_PAGE_TURN, false)
        val savedAutoRecognize = prefs.getBoolean(PREF_AUTO_RECOGNIZE, false)
        val savedCategoriesRaw = prefs.getStringSet(PREF_ENABLED_SYMBOL_CATEGORIES, null)
        val savedCategories = if (savedCategoriesRaw == null) {
            SymbolCategory.DEFAULT_ENABLED
        } else {
            savedCategoriesRaw.mapNotNull { name ->
                SymbolCategory.entries.firstOrNull { it.name == name }
            }.toSet()
        }
        uiState = uiState.copy(
            readingMode = savedMode,
            pagesPerView = savedPagesPerView,
            halfPageTurnEnabled = savedHalfPageTurn,
            autoRecognizeEnabled = savedAutoRecognize,
            enabledSymbolCategories = savedCategories,
        )

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        updateSystemBars()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (uiState.settingsOpen) {
                        uiState = uiState.copy(settingsOpen = false)
                        return
                    }
                    when (activeScreen) {
                        AppScreen.VIEWER -> {
                            flushPendingDriveSyncIfNeeded()
                            activeScreen = AppScreen.LIBRARY
                        }
                        AppScreen.LIBRARY -> {
                            if (libraryState.folderStack.isNotEmpty()) {
                                navigateUpFolder()
                            } else {
                                finish()
                            }
                        }
                    }
                }
            },
        )

        lifecycleScope.launch {
            driveSyncEngine.results.collect { (fileId, result) -> handleSyncResult(fileId, result) }
        }

        lifecycleScope.launch {
            driveDao.observePendingSyncItems().collect { pending ->
                libraryState = libraryState.copy(pendingUploads = pending)
            }
        }

        lifecycleScope.launch {
            driveDao.observeFavoriteFolders().collect { favs ->
                libraryState = libraryState.copy(favoriteFolders = favs)
            }
        }

        lifecycleScope.launch {
            driveRepository.observePinnedFolders().collect { folders ->
                libraryState = libraryState.copy(pinnedDriveFolders = folders)
            }
        }

        lifecycleScope.launch {
            driveDao.observeLocalFolders().collect { folders ->
                libraryState = libraryState.copy(localFolders = folders)
            }
        }

        lifecycleScope.launch {
            if (driveAuth.authorize() is DriveAuthOutcome.Authorized) {
                libraryState = libraryState.copy(isDriveConnected = true)
                DriveSyncWorker.enqueue(this@MainActivity)
            }
        }

        setContent {
            LaunchedEffect(activeScreen) {
                updateSystemBars()
            }
            ArcoTheme {
                when (activeScreen) {
                    AppScreen.LIBRARY -> {
                        LibraryScreen(
                            state = libraryState,
                            onConnectDrive = {
                                runWithDriveAuth(forceRefresh = true) {
                                    libraryState = libraryState.copy(
                                        isDriveConnected = true,
                                        statusMessage = "Google Drive conectado.",
                                        isErrorStatus = false,
                                    )
                                }
                            },
                            onPinDriveUrl = { rawUrl -> pinDriveUrl(rawUrl) },
                            onAddLocalFolder = { openLocalFolderLauncher.launch(null) },
                            onOpenLocalPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                            onOpenSettings = { uiState = uiState.copy(settingsOpen = true) },
                            onOpenFavoriteFolder = { fav -> openFavoriteFolder(fav) },
                            onSyncFavoriteFolder = { fav ->
                                if (fav.isDrive) {
                                    syncFolderTree(fav.folderId, fav.rootId, fav.resourceKey)
                                }
                            },
                            onRemoveFavoriteFolder = { fav -> removeFavoriteFolder(fav) },
                            onOpenDriveFolder = { folder -> openPinnedDriveFolder(folder) },
                            onTogglePinnedDriveFolderFavorite = { folder -> togglePinnedDriveFolderFavorite(folder) },
                            onSyncDriveFolder = { folder ->
                                syncFolderTree(folder.folderId, folder.folderId, folder.resourceKey)
                            },
                            onRemoveDriveFolder = { folder -> unpinDriveFolder(folder) },
                            onOpenLocalFolder = { folder -> openLocalFolder(folder) },
                            onToggleRootLocalFolderFavorite = { folder -> toggleRootLocalFolderFavorite(folder) },
                            onRemoveLocalFolder = { folder -> removeLocalFolder(folder) },
                            onNavigateBreadcrumb = { index -> navigateBreadcrumb(index) },
                            onNavigateUpFolder = { navigateUpFolder() },
                            onRefreshCurrentFolder = { refreshCurrentFolder() },
                            onSyncCurrentFolder = {
                                (libraryState.currentFolder as? FolderCrumb.Drive)?.let { crumb ->
                                    syncFolderTree(crumb.folderId, crumb.rootFolderId, crumb.resourceKey)
                                }
                            },
                            onOpenDriveItem = { item -> handleOpenDriveItem(item) },
                            onToggleDriveFolderFavorite = { item -> toggleDriveFolderFavorite(item) },
                            onSyncDriveSubfolder = { item ->
                                if (item.isFolder) {
                                    syncFolderTree(item.fileId, item.rootFolderId, null)
                                }
                            },
                            onOpenLocalItem = { item -> handleOpenLocalItem(item) },
                            onToggleLocalFolderFavorite = { item -> toggleLocalFolderFavorite(item) },
                            onCommitCurrentFolderOrder = { orderedIds ->
                                libraryState.currentFolder?.let { crumb ->
                                    saveFolderOrder(crumb.folderKey, orderedIds)
                                }
                            },
                            onSelectProgramScoreFromLibrary = { entry -> openProgramEntryFromCurrentFolder(entry) },
                            onDismissMessage = { libraryState = libraryState.copy(statusMessage = null) },
                            onUploadPending = { uploadPending() },
                        )

                        if (uiState.settingsOpen) {
                            SettingsDialog(
                                readingMode = uiState.readingMode,
                                pagesPerView = uiState.pagesPerView,
                                halfPageTurnEnabled = uiState.halfPageTurnEnabled,
                                enabledSymbolCategories = uiState.enabledSymbolCategories,
                                onReadingModeChange = { mode -> changeReadingMode(mode) },
                                onPagesPerViewChange = { mode -> setPagesPerView(mode) },
                                onHalfPageTurnEnabledChange = { enabled -> setHalfPageTurnEnabled(enabled) },
                                onToggleSymbolCategory = { category -> toggleSymbolCategory(category) },
                                onDismiss = { uiState = uiState.copy(settingsOpen = false) },
                            )
                        }
                    }

                    AppScreen.VIEWER -> ScoreViewerScreen(
                        state = uiState.copy(hasCurrentPageAnnotations = hasCurrentPageAnnotations()),
                        scoreCanvas = { modifier, onDismissPopovers ->
                            AndroidView(
                                modifier = modifier,
                                factory = { ctx ->
                                    ScoreAnnotationView(ctx).apply {
                                        tag = 0
                                        annotationViewRef = this
                                    }
                                },
                                update = { view ->
                                    view.onStrokeDrawn = { documentId, page, stroke ->
                                        editPage(documentId, page, added = PageAnnotations(strokes = listOf(stroke)))
                                    }
                                    view.onErased = { documentId, page, strokes, symbols ->
                                        editPage(documentId, page, removed = PageAnnotations(strokes, symbols))
                                    }
                                    view.onPreviousPage = { stepSinglePage(-1) }
                                    view.onNextPage = { stepSinglePage(+1) }
                                    view.onVisiblePageChanged = { visibleIdx ->
                                        if (uiState.pageIndex != visibleIdx) {
                                            uiState = uiState.copy(pageIndex = visibleIdx)
                                            preloadAroundCurrentPage()
                                        }
                                    }
                                    view.onAutoColumnsChanged = { cols -> setEffectivePagesPerView(cols) }
                                    view.onRequestPage = { ensurePageLoaded(it) }
                                    view.onManualViewportAdjusted = {
                                        if (uiState.cropFitted) {
                                            uiState = uiState.copy(cropFitted = false)
                                        }
                                    }
                                    view.onToggleToolbar = {
                                        onDismissPopovers()
                                        uiState = uiState.copy(toolbarVisible = !uiState.toolbarVisible)
                                    }
                                    view.updateState(
                                        documentKey = uiState.documentId,
                                        readingMode = uiState.readingMode,
                                        pagesPerViewMode = uiState.pagesPerView,
                                        pagesPerView = uiState.effectivePagesPerView,
                                        halfTurnStep = uiState.halfTurnStep,
                                        pageDimensions = uiState.pageDimensions,
                                        singlePageIndex = uiState.pageIndex,
                                        renderedPages = androidRenderedPages,
                                        strokesByPage = androidStrokesByPage,
                                        symbolsByPage = uiState.symbolsByPage,
                                        toolState = uiState.toolState,
                                        cropAxisLocked = uiState.cropFitted,
                                    )
                                    val appliedSeq = (view.tag as? Int) ?: 0
                                    if (appliedSeq != uiState.cropCommandSeq) {
                                        view.tag = uiState.cropCommandSeq
                                        view.applyCropFit(uiState.cropCommandValue)
                                    }
                                },
                            )
                        },
                        onOpenLibrary = {
                            flushPendingRecognitionNow()
                            flushPendingDriveSyncIfNeeded()
                            activeScreen = AppScreen.LIBRARY
                        },
                        onOpenPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                        onPreviousScore = { stepProgramScore(-1) },
                        onNextScore = { stepProgramScore(+1) },
                        onSelectProgramScore = { entry -> openFromActiveProgram(entry) },
                        onCommitProgramOrder = { orderedIds ->
                            activeProgram?.let { prog -> saveFolderOrder(prog.folderKey, orderedIds) }
                        },
                        onToggleToolbar = { uiState = uiState.copy(toolbarVisible = !uiState.toolbarVisible) },
                        onToggleAutoCrop = {
                            val nextCrop = !uiState.cropFitted
                            uiState = uiState.copy(
                                cropFitted = nextCrop,
                                cropCommandSeq = uiState.cropCommandSeq + 1,
                                cropCommandValue = nextCrop,
                            )
                        },
                        onSyncDriveNow = {
                            uiState.driveFileId?.let { fileId ->
                                syncDriveFileNow(fileId, interactiveAuth = true)
                            }
                        },
                        onOpenSettings = { uiState = uiState.copy(settingsOpen = true) },
                        onCloseSettings = { uiState = uiState.copy(settingsOpen = false) },
                        onReadingModeChange = { mode -> changeReadingMode(mode) },
                        onPagesPerViewChange = { mode -> setPagesPerView(mode) },
                        onEffectivePagesPerViewChanged = { cols -> setEffectivePagesPerView(cols) },
                        onHalfPageTurnEnabledChange = { enabled -> setHalfPageTurnEnabled(enabled) },
                        onToggleAutoRecognize = { toggleAutoRecognize() },
                        onToggleSymbolCategory = { category -> toggleSymbolCategory(category) },
                        onToolStateChange = { uiState = uiState.copy(toolState = it) },
                        onUndo = { applyUndo() },
                        onRedo = { applyRedo() },
                        onClearCurrentPage = { clearCurrentPage() },
                    )
                }
            }
        }

        val incomingUri = intent?.data
        if (incomingUri != null && intent.action == Intent.ACTION_VIEW) {
            activeProgram = null
            openPdfUri(incomingUri, programEntryId = null)
        }
    }

    private fun changeReadingMode(mode: ReadingMode) {
        getPreferences(MODE_PRIVATE).edit().putString(PREF_READING_MODE, mode.name).apply()
        val keepCrop = uiState.cropFitted
        uiState = uiState.copy(
            readingMode = mode,
            halfTurnStep = 0,
            cropFitted = keepCrop,
            cropCommandSeq = uiState.cropCommandSeq + 1,
            cropCommandValue = keepCrop,
        )
        preloadAroundCurrentPage()
    }

    private fun setPagesPerView(mode: PagesPerView) {
        getPreferences(MODE_PRIVATE).edit().putString(PREF_PAGES_PER_VIEW, mode.name).apply()
        uiState = uiState.copy(
            pagesPerView = mode,
            halfTurnStep = 0,
        )
    }

    private fun setEffectivePagesPerView(columns: Int) {
        val safeCols = columns.coerceAtLeast(1)
        if (uiState.effectivePagesPerView != safeCols) {
            uiState = uiState.copy(
                effectivePagesPerView = safeCols,
                halfTurnStep = 0,
            )
            preloadAroundCurrentPage()
        }
    }

    private fun setHalfPageTurnEnabled(enabled: Boolean) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_HALF_PAGE_TURN, enabled).apply()
        uiState = uiState.copy(
            halfPageTurnEnabled = enabled,
            halfTurnStep = if (enabled) uiState.halfTurnStep else 0,
        )
    }

    private fun clearCurrentPage() {
        cancelPendingRecognition()
        for (page in currentVisiblePageIndices()) {
            val shown = PageAnnotations(
                strokes = androidStrokesByPage[page].orEmpty(),
                symbols = uiState.symbolsByPage[page].orEmpty(),
            )
            if (shown.strokes.isNotEmpty() || shown.symbols.isNotEmpty()) {
                editPage(uiState.documentId, page, removed = shown)
            }
        }
    }

    private fun toggleAutoRecognize() {
        val next = !uiState.autoRecognizeEnabled
        getPreferences(MODE_PRIVATE).edit().putBoolean(PREF_AUTO_RECOGNIZE, next).apply()
        if (!next) cancelPendingRecognition()
        uiState = uiState.copy(
            autoRecognizeEnabled = next,
            toolState = if (next && uiState.toolState.tool != InkTool.PEN) {
                uiState.toolState.withTool(InkTool.PEN)
            } else {
                uiState.toolState
            },
        )
    }

    private fun toggleSymbolCategory(category: SymbolCategory) {
        val current = uiState.enabledSymbolCategories
        val updated = if (category in current) current - category else current + category
        getPreferences(MODE_PRIVATE).edit()
            .putStringSet(PREF_ENABLED_SYMBOL_CATEGORIES, updated.map { it.name }.toSet())
            .apply()
        uiState = uiState.copy(enabledSymbolCategories = updated)
    }

    // ---- Favorites & per-folder concert program order ----

    private fun openFavoriteFolder(fav: FavoriteFolderEntity) {
        if (fav.isDrive) {
            val crumb = FolderCrumb.Drive(
                folderId = fav.folderId,
                rootFolderId = fav.rootId,
                name = fav.name,
                resourceKey = fav.resourceKey,
            )
            setFolderStack(listOf(crumb))
            trySilentRefresh(crumb)
        } else {
            val crumb = FolderCrumb.Local(
                treeUri = fav.rootId,
                documentId = fav.folderId,
                name = fav.name,
            )
            setFolderStack(listOf(crumb))
        }
    }

    private fun toggleDriveFolderFavorite(item: DriveItemEntity) {
        if (!item.isFolder) return
        val key = FavoriteFolderEntity.driveKey(item.fileId)
        val parentName = libraryState.folderStack.firstOrNull()?.name.orEmpty()
        lifecycleScope.launch {
            if (libraryState.favoriteKeys.contains(key)) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitada de favoritas")
            } else {
                driveDao.upsertFavoriteFolder(
                    FavoriteFolderEntity(
                        key = key,
                        isDrive = true,
                        folderId = item.fileId,
                        rootId = item.rootFolderId,
                        name = item.name,
                        parentName = parentName,
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                showLibraryInfo("Añadida a favoritas")
            }
        }
    }

    private fun togglePinnedDriveFolderFavorite(folder: PinnedFolderEntity) {
        val key = FavoriteFolderEntity.driveKey(folder.folderId)
        lifecycleScope.launch {
            if (libraryState.favoriteKeys.contains(key)) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitada de favoritas")
            } else {
                driveDao.upsertFavoriteFolder(
                    FavoriteFolderEntity(
                        key = key,
                        isDrive = true,
                        folderId = folder.folderId,
                        rootId = folder.folderId,
                        name = folder.name,
                        parentName = "",
                        resourceKey = folder.resourceKey,
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                showLibraryInfo("Añadida a favoritas")
            }
        }
    }

    private fun toggleLocalFolderFavorite(item: LocalBrowserItem) {
        val current = libraryState.currentFolder as? FolderCrumb.Local ?: return
        if (!item.isFolder) return
        val key = FavoriteFolderEntity.localKey(current.treeUri, item.documentId)
        val parentName = libraryState.folderStack.firstOrNull()?.name.orEmpty()
        lifecycleScope.launch {
            if (libraryState.favoriteKeys.contains(key)) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitada de favoritas")
            } else {
                driveDao.upsertFavoriteFolder(
                    FavoriteFolderEntity(
                        key = key,
                        isDrive = false,
                        folderId = item.documentId,
                        rootId = current.treeUri,
                        name = item.name,
                        parentName = parentName,
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                showLibraryInfo("Añadida a favoritas")
            }
        }
    }

    private fun toggleRootLocalFolderFavorite(folder: LocalFolderEntity) {
        val key = FavoriteFolderEntity.localRootKey(folder.treeUri)
        lifecycleScope.launch {
            if (libraryState.favoriteKeys.contains(key)) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitada de favoritas")
            } else {
                val rootDocId = runCatching { LocalFolderBrowser.rootDocumentId(Uri.parse(folder.treeUri)) }
                    .onFailure {
                        setLibraryError("No se puede acceder a la carpeta local (permiso revocado o URI inválida).")
                    }
                    .getOrNull() ?: return@launch
                driveDao.upsertFavoriteFolder(
                    FavoriteFolderEntity(
                        key = key,
                        isDrive = false,
                        folderId = rootDocId,
                        rootId = folder.treeUri,
                        name = folder.name,
                        parentName = "",
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                showLibraryInfo("Añadida a favoritas")
            }
        }
    }

    private fun removeFavoriteFolder(fav: FavoriteFolderEntity) {
        lifecycleScope.launch {
            driveDao.deleteFavoriteFolder(fav.key)
            showLibraryInfo("Quitada de favoritas")
        }
    }

    private fun saveFolderOrder(folderKey: String, orderedIds: List<String>) {
        val jsonStr = Json.encodeToString(orderedIds)
        lifecycleScope.launch {
            driveDao.upsertFolderScoreOrder(FolderScoreOrderEntity(folderKey, jsonStr))
        }

        // Apply immediately to active viewer program so prev/next & popup update without lag.
        activeProgram?.takeIf { it.folderKey == folderKey }?.let { prog ->
            val reordered = ScoreOrderManager.applyOrder(
                items = prog.entries,
                savedOrderIds = orderedIds,
                idOf = { it.id },
                fallbackNameOf = { it.title },
            )
            activeProgram = prog.copy(entries = reordered)
            uiState = uiState.copy(programEntries = reordered)
        }
    }

    private fun decodeOrderIds(entity: FolderScoreOrderEntity?): List<String> {
        if (entity == null) return emptyList()
        return runCatching { Json.decodeFromString<List<String>>(entity.orderedIdsJson) }.getOrDefault(emptyList())
    }

    private fun stepProgramScore(delta: Int) {
        val prog = activeProgram ?: return
        val currentIdx = prog.entries.indexOfFirst { it.id == uiState.activeProgramEntryId }
        if (currentIdx < 0) return
        val target = prog.entries.getOrNull(currentIdx + delta) ?: return
        openFromActiveProgram(target)
    }

    private fun openProgramEntryFromCurrentFolder(entry: ProgramScoreEntry) {
        when (libraryState.currentFolder) {
            is FolderCrumb.Drive -> {
                libraryState.currentDriveItems.firstOrNull { it.fileId == entry.id }?.let { handleOpenDriveItem(it) }
            }
            is FolderCrumb.Local -> {
                libraryState.currentLocalItems.firstOrNull { it.documentId == entry.id }?.let { handleOpenLocalItem(it) }
            }
            null -> Unit
        }
    }

    private fun openFromActiveProgram(entry: ProgramScoreEntry) {
        val prog = activeProgram ?: return
        prog.driveItemsById[entry.id]?.let { driveItem ->
            openDrivePdf(driveItem, preserveActiveProgram = true)
            return
        }
        prog.localItemsById[entry.id]?.let { localItem ->
            openPdfUri(localItem.uri, programEntryId = localItem.documentId)
        }
    }

    // ---- Local folder browser ----

    private fun addLocalFolder(treeUri: Uri) {
        lifecycleScope.launch {
            val name = withContext(Dispatchers.IO) { LocalFolderBrowser.resolveFolderName(this@MainActivity, treeUri) }
            val entity = LocalFolderEntity(
                treeUri = treeUri.toString(),
                name = name,
                addedAtMs = System.currentTimeMillis(),
            )
            driveDao.upsertLocalFolder(entity)
            showLibraryInfo("Carpeta \"$name\" añadida")
            openLocalFolder(entity)
        }
    }

    private fun openLocalFolder(folder: LocalFolderEntity) {
        val uri = Uri.parse(folder.treeUri)
        val rootDocId = runCatching { LocalFolderBrowser.rootDocumentId(uri) }
            .onFailure {
                setLibraryError("No se puede acceder a la carpeta local (permiso revocado o URI inválida).")
            }
            .getOrNull() ?: return
        val crumb = FolderCrumb.Local(
            treeUri = folder.treeUri,
            documentId = rootDocId,
            name = folder.name,
        )
        setFolderStack(listOf(crumb))
    }

    private fun handleOpenLocalItem(item: LocalBrowserItem) {
        val current = libraryState.currentFolder as? FolderCrumb.Local ?: return
        if (item.isFolder) {
            val crumb = FolderCrumb.Local(
                treeUri = current.treeUri,
                documentId = item.documentId,
                name = item.name,
            )
            setFolderStack(libraryState.folderStack + crumb)
        } else {
            val pdfs = libraryState.currentLocalItems.filterNot { it.isFolder }
            activeProgram = ActiveFolderProgram(
                folderKey = current.folderKey,
                folderName = current.name,
                localItemsById = pdfs.associateBy { it.documentId },
                entries = libraryState.currentProgramEntries,
            )
            openPdfUri(item.uri, programEntryId = item.documentId)
        }
    }

    private fun removeLocalFolder(folder: LocalFolderEntity) {
        lifecycleScope.launch {
            driveDao.deleteLocalFavoritesByRoot(folder.treeUri)
            driveDao.deleteLocalFolder(folder.treeUri)
            showLibraryInfo("Carpeta eliminada")
        }
    }

    // ---- Google Drive actions ----

    private fun runWithDriveAuth(
        forceRefresh: Boolean = false,
        action: suspend (String) -> Unit,
    ) {
        lifecycleScope.launch {
            when (val outcome = driveAuth.authorize(forceRefresh)) {
                is DriveAuthOutcome.Authorized -> {
                    libraryState = libraryState.copy(isDriveConnected = true)
                    runCatchingDriveAction(outcome.accessToken, action)
                }
                is DriveAuthOutcome.NeedsConsent -> {
                    pendingDriveAction = action
                    driveConsentLauncher.launch(IntentSenderRequest.Builder(outcome.intentSender).build())
                }
                is DriveAuthOutcome.Failed -> {
                    setLibraryError(outcome.message)
                }
            }
        }
    }

    private suspend fun runCatchingDriveAction(
        token: String,
        action: suspend (String) -> Unit,
    ) {
        try {
            action(token)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: DriveApiException) {
            Log.e("ArcoDrive", "Drive API error HTTP ${err.httpCode}: ${err.message}", err)
            if (err.httpCode == 401) {
                driveAuth.clearCachedToken()
                libraryState = libraryState.copy(isDriveConnected = false)
            }
            setLibraryError(err.message)
        } catch (err: IOException) {
            Log.e("ArcoDrive", "Drive network IOException", err)
            setLibraryError("Error de red (${err.javaClass.simpleName}): ${err.message ?: "sin conexión"}")
        } catch (err: Exception) {
            Log.e("ArcoDrive", "Drive unexpected error", err)
            setLibraryError(err.message ?: "Error operando con Google Drive.")
        }
    }

    private fun pinDriveUrl(rawUrl: String) {
        runWithDriveAuth { token ->
            libraryState = libraryState.copy(isLoading = true, statusMessage = null)
            try {
                when (val result = driveRepository.pinFromUrl(token, rawUrl)) {
                    is PinLinkResult.PinnedFolder -> {
                        libraryState = libraryState.copy(isLoading = false)
                        showLibraryInfo("Carpeta \"${result.folder.name}\" añadida.")
                        openPinnedDriveFolder(result.folder)
                    }
                    is PinLinkResult.DirectPdf -> {
                        libraryState = libraryState.copy(isLoading = false)
                        activeProgram = null
                        openDriveFileInViewer(result.item, result.localFile, programEntryId = null)
                    }
                }
            } finally {
                libraryState = libraryState.copy(isLoading = false)
            }
        }
    }

    private fun openPinnedDriveFolder(folder: PinnedFolderEntity) {
        val crumb = FolderCrumb.Drive(
            folderId = folder.folderId,
            rootFolderId = folder.folderId,
            name = folder.name,
            resourceKey = folder.resourceKey,
        )
        setFolderStack(listOf(crumb))
        trySilentRefresh(crumb)
    }

    private fun navigateBreadcrumb(index: Int) {
        if (index < 0) {
            setFolderStack(emptyList())
            return
        }
        val next = libraryState.folderStack.take(index + 1)
        setFolderStack(next)
        (next.lastOrNull() as? FolderCrumb.Drive)?.let { trySilentRefresh(it) }
    }

    private fun navigateUpFolder() {
        val current = libraryState.folderStack
        if (current.size <= 1) {
            setFolderStack(emptyList())
        } else {
            val next = current.dropLast(1)
            setFolderStack(next)
            (next.lastOrNull() as? FolderCrumb.Drive)?.let { trySilentRefresh(it) }
        }
    }

    private fun setFolderStack(stack: List<FolderCrumb>) {
        folderItemsJob?.cancel()
        libraryState = libraryState.copy(
            folderStack = stack,
            currentDriveItems = emptyList(),
            currentLocalItems = emptyList(),
            currentProgramEntries = emptyList(),
        )
        val target = stack.lastOrNull() ?: return
        folderItemsJob = lifecycleScope.launch {
            when (target) {
                is FolderCrumb.Drive -> {
                    combine(
                        driveRepository.observeFolderItems(target.folderId),
                        driveDao.observeFolderScoreOrder(target.folderKey),
                    ) { items, orderEntity ->
                        val savedIds = decodeOrderIds(orderEntity)
                        val folders = items.filter { it.isFolder }.sortedBy { it.name.lowercase() }
                        val orderedPdfs = ScoreOrderManager.applyOrder(
                            items = items.filter { it.isPdf },
                            savedOrderIds = savedIds,
                            idOf = { it.fileId },
                            fallbackNameOf = { it.name },
                        )
                        val programEntries = orderedPdfs.map {
                            ProgramScoreEntry(it.fileId, cleanPdfTitle(it.name))
                        }
                        Triple(folders + orderedPdfs, orderedPdfs, programEntries)
                    }.collect { (combinedItems, orderedPdfs, programEntries) ->
                        libraryState = libraryState.copy(
                            currentDriveItems = combinedItems,
                            currentProgramEntries = programEntries,
                        )
                        activeProgram?.takeIf { it.folderKey == target.folderKey }?.let { prog ->
                            activeProgram = prog.copy(
                                driveItemsById = orderedPdfs.associateBy { it.fileId },
                                entries = programEntries,
                            )
                            uiState = uiState.copy(programEntries = programEntries)
                        }
                    }
                }

                is FolderCrumb.Local -> {
                    libraryState = libraryState.copy(isLoading = true)
                    val loaded = runCatching {
                        LocalFolderBrowser.listChildren(
                            this@MainActivity,
                            Uri.parse(target.treeUri),
                            target.documentId,
                        )
                    }
                    loaded.onFailure { err ->
                        setLibraryError(err.message ?: "No se pudo leer la carpeta local.")
                        return@launch
                    }
                    val rawItems = loaded.getOrDefault(emptyList())
                    libraryState = libraryState.copy(isLoading = false)
                    driveDao.observeFolderScoreOrder(target.folderKey).collect { orderEntity ->
                        val savedIds = decodeOrderIds(orderEntity)
                        val folders = rawItems.filter { it.isFolder }.sortedBy { it.name.lowercase() }
                        val orderedPdfs = ScoreOrderManager.applyOrder(
                            items = rawItems.filterNot { it.isFolder },
                            savedOrderIds = savedIds,
                            idOf = { it.documentId },
                            fallbackNameOf = { it.name },
                        )
                        val programEntries = orderedPdfs.map {
                            ProgramScoreEntry(it.documentId, cleanPdfTitle(it.name))
                        }
                        libraryState = libraryState.copy(
                            currentLocalItems = folders + orderedPdfs,
                            currentProgramEntries = programEntries,
                        )
                        activeProgram?.takeIf { it.folderKey == target.folderKey }?.let { prog ->
                            activeProgram = prog.copy(
                                localItemsById = orderedPdfs.associateBy { it.documentId },
                                entries = programEntries,
                            )
                            uiState = uiState.copy(programEntries = programEntries)
                        }
                    }
                }
            }
        }
    }

    private fun trySilentRefresh(crumb: FolderCrumb.Drive) {
        lifecycleScope.launch {
            val outcome = driveAuth.authorize()
            if (outcome is DriveAuthOutcome.Authorized) {
                libraryState = libraryState.copy(isDriveConnected = true, isLoading = true)
                try {
                    driveRepository.refreshFolder(outcome.accessToken, crumb.folderId, crumb.rootFolderId, crumb.resourceKey)
                } catch (_: IOException) {
                    showLibraryInfo("Sin conexión · caché local")
                } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: DriveApiException) {
                    setLibraryError(err.message)
                } finally {
                    libraryState = libraryState.copy(isLoading = false)
                }
            }
        }
    }

    private fun refreshCurrentFolder() {
        val crumb = libraryState.currentFolder as? FolderCrumb.Drive ?: return
        runWithDriveAuth { token ->
            libraryState = libraryState.copy(isLoading = true, statusMessage = null)
            try {
                driveRepository.refreshFolder(token, crumb.folderId, crumb.rootFolderId, crumb.resourceKey)
            } finally {
                libraryState = libraryState.copy(isLoading = false)
            }
        }
    }

    private fun syncFolderTree(folderId: String, rootFolderId: String, resourceKey: String?) {
        runWithDriveAuth { token ->
            libraryState = libraryState.copy(statusMessage = null)
            try {
                annotationWriter.awaitIdle()
                val summary = driveRepository.syncFolderTreeOffline(
                    accessToken = token,
                    folderId = folderId,
                    rootFolderId = rootFolderId,
                    resourceKey = resourceKey,
                ) { progress ->
                    libraryState = libraryState.copy(syncProgress = progress)
                }
                if (summary.isAuthError) driveAuth.clearCachedToken()
                if (summary.failedNames.isEmpty()) {
                    showLibraryInfo(summary.message())
                } else {
                    DriveSyncWorker.enqueue(this)
                    setLibraryError(summary.message())
                }
            } finally {
                libraryState = libraryState.copy(syncProgress = null)
            }
        }
    }

    private fun uploadPending() {
        runWithDriveAuth { token ->
            libraryState = libraryState.copy(isLoading = true)
            try {
                annotationWriter.awaitIdle()
                for (item in driveDao.getPendingSyncItems()) driveSyncEngine.syncItem(token, item.fileId)
            } finally {
                libraryState = libraryState.copy(isLoading = false)
            }
            // Whatever is left keeps its reason in the banner and is retried in the background.
            DriveSyncWorker.enqueue(this, RETRY_DELAY_S)
        }
    }

    private fun handleOpenDriveItem(item: DriveItemEntity) {
        if (item.isFolder) {
            val crumb = FolderCrumb.Drive(
                folderId = item.fileId,
                rootFolderId = item.rootFolderId,
                name = item.name,
            )
            setFolderStack(libraryState.folderStack + crumb)
            trySilentRefresh(crumb)
            return
        }

        val current = libraryState.currentFolder as? FolderCrumb.Drive
        if (current != null) {
            val pdfs = libraryState.currentDriveItems.filter { it.isPdf }
            activeProgram = ActiveFolderProgram(
                folderKey = current.folderKey,
                folderName = current.name,
                driveItemsById = pdfs.associateBy { it.fileId },
                entries = libraryState.currentProgramEntries,
            )
        }
        openDrivePdf(item, preserveActiveProgram = true)
    }

    private fun openDrivePdf(item: DriveItemEntity, preserveActiveProgram: Boolean) {
        val programEntryId = if (preserveActiveProgram) item.fileId else null
        openDocumentJob?.cancel()
        val seq = ++openDocumentSeq
        openDocumentJob = lifecycleScope.launch {
            libraryState = libraryState.copy(openingFileId = item.fileId, statusMessage = null)
            try {
                val latest = driveDao.getItem(item.fileId) ?: item
                // A score that is already here opens without waiting for the network, not even for the session.
                val token = if (latest.localPath?.let { File(it).length() > 0L } == true) {
                    null
                } else {
                    when (val auth = driveAuth.authorize()) {
                        is DriveAuthOutcome.Authorized -> auth.accessToken
                        is DriveAuthOutcome.NeedsConsent -> {
                            pendingDriveAction = { t ->
                                val file = driveRepository.ensureFileDownloaded(t, latest)
                                openDriveFileInViewer(latest, file, programEntryId)
                            }
                            driveConsentLauncher.launch(IntentSenderRequest.Builder(auth.intentSender).build())
                            return@launch
                        }
                        is DriveAuthOutcome.Failed -> error(auth.message)
                    }
                }
                val localFile = driveRepository.ensureFileDownloaded(token, latest)
                if (seq != openDocumentSeq) return@launch
                openDriveFileInViewerSuspend(latest, localFile, programEntryId, seq)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Exception) {
                if (seq == openDocumentSeq) {
                    setLibraryError(err.message ?: "No se pudo abrir la partitura.")
                }
            } finally {
                if (seq == openDocumentSeq && libraryState.openingFileId == item.fileId) {
                    libraryState = libraryState.copy(openingFileId = null)
                }
            }
        }
    }

    private fun openDriveFileInViewer(item: DriveItemEntity, file: File, programEntryId: String?) {
        openDocumentJob?.cancel()
        val seq = ++openDocumentSeq
        openDocumentJob = lifecycleScope.launch {
            openDriveFileInViewerSuspend(item, file, programEntryId, seq)
        }
    }

    private suspend fun openDriveFileInViewerSuspend(
        item: DriveItemEntity,
        file: File,
        programEntryId: String?,
        seq: Long,
    ) {
        val latestItem = driveDao.getItem(item.fileId) ?: item
        suspend fun open() = withContext(Dispatchers.IO) {
            PdfDocumentController.openFile(
                file = file,
                title = cleanPdfTitle(latestItem.name),
                documentId = AnnotationWriter.DRIVE_PREFIX + latestItem.fileId,
            )
        }
        try {
            val doc = try {
                open()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Exception) {
                // A damaged copy is only replaced once a good one is here; it may be all there is offline.
                val auth = driveAuth.authorize() as? DriveAuthOutcome.Authorized ?: throw err
                driveSyncEngine.download(auth.accessToken, latestItem.fileId)
                open()
            }
            val annotations = loadSavedAnnotations(doc.documentId)
            // Discard stale open if the user already switched to another score while opening on IO.
            if (seq != openDocumentSeq || isDestroyed || isFinishing) {
                doc.close()
                return
            }
            attachDocument(
                newController = doc,
                annotations = annotations,
                driveFileId = latestItem.fileId,
                driveCanEdit = latestItem.canEdit,
                driveHasPendingSync = latestItem.hasPendingSync,
                programEntryId = programEntryId,
            )
            activeScreen = AppScreen.VIEWER
            syncDriveFileNow(latestItem.fileId, interactiveAuth = false)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Exception) {
            if (seq == openDocumentSeq) {
                setLibraryError(err.message ?: "PDF dañado o inaccesible.")
            }
        }
    }

    private class LoadedAnnotations(
        val strokes: Map<Int, List<InkStroke>>,
        val symbols: Map<Int, List<MusicSymbolAnnotation>>,
    )

    /** Everything saved for a score. All of it, so that no page can be drawn on before its ink is known. */
    private suspend fun loadSavedAnnotations(documentId: String): LoadedAnnotations {
        annotationWriter.awaitIdle()
        val shown = androidStrokesByPage.takeIf { uiState.documentId == documentId }.orEmpty()
        return withContext(Dispatchers.Default) {
            val saved = strokeStore.loadDocument(documentId)
            LoadedAnnotations(
                strokes = saved.strokes.mapValues { (page, strokes) ->
                    val known = shown[page].orEmpty().associateBy { DocumentAnnotations.strokeId(page, it.data) }
                    strokes.map { data ->
                        known[DocumentAnnotations.strokeId(page, data)] ?: InkStroke(data).also { it.ink }
                    }
                },
                symbols = saved.symbols,
            )
        }
    }

    /** Shows what a sync merged into the open score. */
    private suspend fun reloadAnnotations(documentId: String) {
        while (uiState.documentId == documentId) {
            val editsBefore = editCount
            val annotations = loadSavedAnnotations(documentId)
            if (uiState.documentId != documentId) return
            // Something was drawn while reading: what we read may lack it, so read again.
            if (editCount != editsBefore) continue
            androidStrokesByPage = annotations.strokes
            uiState = uiState.copy(symbolsByPage = annotations.symbols)
            return
        }
    }

    private fun scheduleDebouncedDriveSync(fileId: String) {
        driveSyncDebounceJob?.cancel()
        driveSyncDebounceJob = lifecycleScope.launch {
            delay(DRIVE_SYNC_DEBOUNCE_MS)
            syncDriveFileNow(fileId, interactiveAuth = false)
        }
    }

    private fun flushPendingDriveSyncIfNeeded() {
        val fileId = uiState.driveFileId ?: return
        if (uiState.driveSyncStatus == DriveSyncStatus.PENDING) {
            driveSyncDebounceJob?.cancel()
            syncDriveFileNow(fileId, interactiveAuth = false)
        }
    }

    private fun syncDriveFileNow(fileId: String, interactiveAuth: Boolean) {
        lifecycleScope.launch {
            annotationWriter.awaitIdle()
            if (uiState.driveFileId == fileId) {
                uiState = uiState.copy(
                    driveSyncStatus = DriveSyncStatus.SYNCING,
                    driveSyncMessage = null,
                )
            }

            when (val auth = driveAuth.authorize()) {
                is DriveAuthOutcome.Authorized -> {
                    libraryState = libraryState.copy(isDriveConnected = true)
                    performDriveSyncWithToken(fileId, auth.accessToken)
                }
                is DriveAuthOutcome.NeedsConsent -> {
                    if (interactiveAuth) {
                        pendingDriveAction = { token -> performDriveSyncWithToken(fileId, token) }
                        driveConsentLauncher.launch(IntentSenderRequest.Builder(auth.intentSender).build())
                    } else {
                        showUnsentStatus(fileId, DriveSyncStatus.ERROR, "Pulsa Reintentar para renovar permiso de Drive")
                    }
                }
                is DriveAuthOutcome.Failed -> {
                    DriveSyncWorker.enqueue(this@MainActivity)
                    showUnsentStatus(fileId, DriveSyncStatus.PENDING, "Sin conexión · pendiente de subir")
                }
            }
        }
    }

    private suspend fun performDriveSyncWithToken(fileId: String, accessToken: String) {
        val result = driveSyncEngine.syncItem(accessToken, fileId)
        if (result is SyncItemResult.Failed && result.isAuthError) {
            driveAuth.clearCachedToken()
            (driveAuth.authorize() as? DriveAuthOutcome.Authorized)?.let {
                driveSyncEngine.syncItem(it.accessToken, fileId)
            }
        }
        if (driveDao.getItem(fileId)?.hasPendingSync == true) DriveSyncWorker.enqueue(this, RETRY_DELAY_S)
    }

    /** Shows [status] only if there is something to send; otherwise being offline is nothing to worry about. */
    private suspend fun showUnsentStatus(fileId: String, status: DriveSyncStatus, message: String) {
        val isPending = driveDao.getItem(fileId)?.hasPendingSync == true
        if (uiState.driveFileId != fileId) return
        uiState = uiState.copy(
            driveSyncStatus = if (isPending) status else DriveSyncStatus.IDLE,
            driveSyncMessage = message.takeIf { isPending },
        )
    }

    /** Reacts to every sync of the open score, also those made by the background worker. */
    private suspend fun handleSyncResult(fileId: String, result: SyncItemResult) {
        if (uiState.driveFileId != fileId) return
        when (result) {
            is SyncItemResult.Synced -> {
                if (result.baseChanged) reloadCurrentDrivePdfBase(fileId)
                if (result.annotationsChanged) reloadAnnotations(AnnotationWriter.DRIVE_PREFIX + fileId)
                annotationWriter.awaitIdle()
                val isPending = driveDao.getItem(fileId)?.hasPendingSync == true
                if (uiState.driveFileId != fileId) return
                uiState = uiState.copy(
                    driveSyncStatus = if (isPending) DriveSyncStatus.PENDING else DriveSyncStatus.SYNCED,
                    driveSyncMessage = result.message.takeIf { !isPending },
                )
            }
            is SyncItemResult.Failed -> showUnsentStatus(
                fileId,
                if (result.isTransientNetwork) DriveSyncStatus.PENDING else DriveSyncStatus.ERROR,
                result.message,
            )
            SyncItemResult.Skipped -> showUnsentStatus(fileId, DriveSyncStatus.PENDING, "Pendiente de subir")
        }
    }

    private suspend fun reloadCurrentDrivePdfBase(fileId: String) {
        val currentDoc = controller ?: return
        if (currentDoc.documentId != "drive_$fileId") return
        val expectedSeq = openDocumentSeq
        val baseFile = driveSyncEngine.localCacheFile(fileId)
        if (!baseFile.exists()) return
        val reopened = withContext(Dispatchers.IO) {
            runCatching {
                PdfDocumentController.openFile(
                    file = baseFile,
                    title = currentDoc.title,
                    documentId = currentDoc.documentId,
                )
            }.getOrNull()
        } ?: return

        // Drawn before the switch so the page never goes blank in front of whoever is playing.
        val visiblePages = currentVisiblePageIndices().filter { it < reopened.pageCount }
            .mapNotNull { page -> reopened.renderPage(page, pageRenderWidth())?.let { page to it } }.toMap()
        if (expectedSeq != openDocumentSeq || controller !== currentDoc || isDestroyed || isFinishing) {
            reopened.close()
            return
        }
        cancelPageLoadJobs()
        controller?.close()
        controller = reopened
        val clampedPage = uiState.pageIndex.coerceIn(0, (reopened.pageCount - 1).coerceAtLeast(0))
        androidRenderedPages = visiblePages
        uiState = uiState.copy(
            pageIndex = clampedPage,
            pageCount = reopened.pageCount,
            pageDimensions = reopened.pageDimensions,
        )
        preloadAroundCurrentPage()
    }

    private fun unpinDriveFolder(folder: PinnedFolderEntity) {
        lifecycleScope.launch {
            driveDao.deleteDriveFavoritesByRoot(folder.folderId)
            driveRepository.unpinFolder(folder.folderId)
            showLibraryInfo("Carpeta eliminada")
        }
    }

    private fun showLibraryInfo(message: String) {
        libraryState = libraryState.copy(
            statusMessage = message,
            isErrorStatus = false,
        )
    }

    private fun setLibraryError(message: String) {
        libraryState = libraryState.copy(
            isLoading = false,
            syncProgress = null,
            openingFileId = null,
            statusMessage = message,
            isErrorStatus = true,
        )
    }

    // ---- Window, Stylus & Viewer ----

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) updateSystemBars()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (activeScreen != AppScreen.VIEWER) {
            return super.dispatchKeyEvent(event)
        }

        val deviceName = event.device?.name.orEmpty()
        val isStylusDevice = deviceName.contains("Pen", ignoreCase = true) ||
            deviceName.contains("Stylus", ignoreCase = true)

        val stylusButton = when {
            event.keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_PRIMARY -> 1
            event.keyCode == KeyEvent.KEYCODE_STYLUS_BUTTON_SECONDARY -> 2
            isStylusDevice && (event.scanCode == SCAN_STYLUS_BTN_1 || event.keyCode == KeyEvent.KEYCODE_PAGE_UP || event.keyCode == KeyEvent.KEYCODE_F19) -> 1
            isStylusDevice && (event.scanCode == SCAN_STYLUS_BTN_2 || event.keyCode == KeyEvent.KEYCODE_PAGE_DOWN || event.keyCode == KeyEvent.KEYCODE_F20) -> 2
            else -> 0
        }

        if (stylusButton != 0) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val now = SystemClock.uptimeMillis()
                if (stylusButton != lastStylusButtonId || now - lastStylusButtonTimeMs > STYLUS_DEBOUNCE_MS) {
                    lastStylusButtonId = stylusButton
                    lastStylusButtonTimeMs = now
                    val nextTools = if (stylusButton == 1) {
                        uiState.toolState.toggleEraser()
                    } else {
                        uiState.toolState.togglePenHighlighter()
                    }
                    uiState = uiState.copy(toolState = nextTools)
                }
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_PAGE_DOWN,
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (uiState.readingMode == ReadingMode.CONTINUOUS) {
                        annotationViewRef?.scrollContinuousByScreenFraction(0.85f)
                    } else {
                        stepSinglePage(+1)
                    }
                    return true
                }
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (uiState.readingMode == ReadingMode.CONTINUOUS) {
                        annotationViewRef?.scrollContinuousByScreenFraction(-0.85f)
                    } else {
                        stepSinglePage(-1)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun updateSystemBars(immersive: Boolean = activeScreen == AppScreen.VIEWER) {
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false
        if (immersive) {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            insetsController.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun openPdfUri(uri: Uri, programEntryId: String?) {
        openDocumentJob?.cancel()
        val seq = ++openDocumentSeq
        openDocumentJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { PdfDocumentController.openUri(this@MainActivity, uri) }
            }
            result.onSuccess { opened ->
                if (seq != openDocumentSeq || isDestroyed || isFinishing) {
                    opened.close()
                    return@launch
                }
                val annotations = loadSavedAnnotations(opened.documentId)
                if (seq != openDocumentSeq || isDestroyed || isFinishing) {
                    opened.close()
                    return@launch
                }
                attachDocument(
                    newController = opened,
                    annotations = annotations,
                    driveFileId = null,
                    driveCanEdit = null,
                    driveHasPendingSync = false,
                    programEntryId = programEntryId,
                )
                activeScreen = AppScreen.VIEWER
            }.onFailure { err ->
                if (err is CancellationException) throw err
                if (seq == openDocumentSeq) {
                    setLibraryError(err.message ?: "No se pudo abrir el archivo PDF")
                }
            }
        }
    }

    private fun cancelPageLoadJobs() {
        pageLoadJobs.forEach { it.cancel() }
        pageLoadJobs.clear()
        inFlightPages.clear()
    }

    private fun attachDocument(
        newController: PdfDocumentController,
        annotations: LoadedAnnotations,
        driveFileId: String?,
        driveCanEdit: Boolean?,
        driveHasPendingSync: Boolean,
        programEntryId: String?,
    ) {
        flushPendingRecognitionNow()
        flushPendingDriveSyncIfNeeded()
        cancelPageLoadJobs()
        history.clear()
        controller?.close()
        controller = newController

        val prog = if (programEntryId != null) activeProgram else null
        androidRenderedPages = emptyMap()
        androidStrokesByPage = annotations.strokes
        uiState = uiState.copy(
            documentId = newController.documentId,
            title = cleanPdfTitle(newController.title),
            driveFileId = driveFileId,
            driveCanEdit = driveCanEdit,
            driveSyncStatus = if (driveHasPendingSync) DriveSyncStatus.PENDING else DriveSyncStatus.IDLE,
            driveSyncMessage = null,
            programFolderName = prog?.folderName,
            programEntries = prog?.entries.orEmpty(),
            activeProgramEntryId = programEntryId,
            pageIndex = 0,
            halfTurnStep = 0,
            pageCount = newController.pageCount,
            pageDimensions = newController.pageDimensions,
            symbolsByPage = annotations.symbols,
            canUndo = false,
            canRedo = false,
            cropFitted = false,
            cropCommandSeq = uiState.cropCommandSeq + 1,
            cropCommandValue = false,
            errorMessage = null,
        )
        preloadAroundCurrentPage()
    }

    private fun preloadAroundCurrentPage() {
        val doc = controller ?: return
        SpreadNavigation.pagesToPreload(
            pageIndex = uiState.pageIndex,
            halfTurnStep = if (uiState.readingMode == ReadingMode.SINGLE_PAGE) uiState.halfTurnStep else 0,
            columns = uiState.effectivePagesPerView,
            pageCount = doc.pageCount,
        ).forEach(::ensurePageLoaded)
    }

    private fun stepSinglePage(delta: Int) {
        val doc = controller ?: return
        val next = SpreadNavigation.step(
            currentPageIndex = uiState.pageIndex,
            currentHalfTurnStep = uiState.halfTurnStep,
            delta = delta,
            columns = uiState.effectivePagesPerView,
            pageCount = doc.pageCount,
            halfPageTurnEnabled = uiState.readingMode == ReadingMode.SINGLE_PAGE && uiState.halfPageTurnEnabled,
        )
        if (next.pageIndex == uiState.pageIndex && next.halfTurnStep == uiState.halfTurnStep) return
        uiState = uiState.copy(pageIndex = next.pageIndex, halfTurnStep = next.halfTurnStep)
        preloadAroundCurrentPage()
    }

    private fun goToPage(target: Int) {
        val doc = controller ?: return
        val clamped = target.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        if (clamped == uiState.pageIndex && uiState.halfTurnStep == 0 && androidRenderedPages[clamped] != null) return
        uiState = uiState.copy(pageIndex = clamped, halfTurnStep = 0)
        preloadAroundCurrentPage()
    }

    private fun ensurePageLoaded(pageIndex: Int) {
        val doc = controller ?: return
        if (pageIndex !in 0 until doc.pageCount) return
        if (androidRenderedPages.containsKey(pageIndex)) return
        val docId = doc.documentId
        val flightKey = "$docId:$pageIndex"
        if (!inFlightPages.add(flightKey)) return

        val job = lifecycleScope.launch {
            try {
                val rendered = doc.renderPage(pageIndex, pageRenderWidth())
                if (controller !== doc || rendered == null) return@launch
                androidRenderedPages = prunePageCache(androidRenderedPages + (pageIndex to rendered), uiState.pageIndex)
            } finally {
                inFlightPages.remove(flightKey)
            }
        }
        pageLoadJobs.add(job)
        job.invokeOnCompletion { pageLoadJobs.remove(job) }
    }

    private fun pageRenderWidth(): Int =
        (resources.displayMetrics.widthPixels / uiState.effectivePagesPerView.coerceAtLeast(1)).coerceIn(900, 1800)

    private fun prunePageCache(
        pages: Map<Int, com.arcoviewer.app.pdf.RenderedPage>,
        centerPage: Int,
    ): Map<Int, com.arcoviewer.app.pdf.RenderedPage> {
        val cap = maxOf(MAX_RESIDENT_BITMAPS, uiState.effectivePagesPerView * 6)
        if (pages.size <= cap) return pages
        return pages.entries
            .sortedBy { kotlin.math.abs(it.key - centerPage) }
            .take(cap)
            .associate { it.key to it.value }
    }

    /** Every change to a page goes through here: drawing, erasing, undo, clear and recognised symbols. */
    private fun editPage(
        documentId: String,
        pageIndex: Int,
        removed: PageAnnotations = PageAnnotations(),
        added: PageAnnotations = PageAnnotations(),
        recordHistory: Boolean = true,
    ) {
        editCount++
        val isDriveScore = documentId.startsWith(AnnotationWriter.DRIVE_PREFIX)
        annotationWriter.submit(
            documentId = documentId,
            pageIndex = pageIndex,
            removedStrokes = removed.strokes.map { it.data },
            addedStrokes = added.strokes.map { it.data },
            removedSymbols = removed.symbols,
            addedSymbols = added.symbols,
            onSaved = { if (isDriveScore) DriveSyncWorker.enqueue(this, WORKER_DELAY_S) },
            onFailed = {
                runOnUiThread {
                    uiState = uiState.copy(errorMessage = "No se pudieron guardar las anotaciones: ${it.message}")
                }
            },
        )
        // The score was switched with the pen still down: saved where it was drawn, nothing to show here.
        if (documentId != uiState.documentId) return

        if (recordHistory) history.record(pageIndex, before = removed, after = added)
        val goneStrokes = removed.strokes.mapTo(HashSet()) { DocumentAnnotations.strokeId(pageIndex, it.data) }
        val goneSymbols = removed.symbols.mapTo(HashSet()) { it.id }
        val strokes = androidStrokesByPage[pageIndex].orEmpty()
            .filterNot { goneStrokes.isNotEmpty() && DocumentAnnotations.strokeId(pageIndex, it.data) in goneStrokes }
        val symbols = uiState.symbolsByPage[pageIndex].orEmpty().filterNot { it.id in goneSymbols }
        androidStrokesByPage = androidStrokesByPage + (pageIndex to strokes + added.strokes)
        uiState = uiState.copy(
            symbolsByPage = uiState.symbolsByPage + (pageIndex to symbols + added.symbols),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
            driveSyncStatus = if (isDriveScore) DriveSyncStatus.PENDING else uiState.driveSyncStatus,
            driveSyncMessage = null,
        )
        uiState.driveFileId?.let(::scheduleDebouncedDriveSync)

        if (recordHistory &&
            uiState.autoRecognizeEnabled &&
            uiState.toolState.tool == InkTool.PEN &&
            added.strokes.isNotEmpty() &&
            uiState.enabledSymbolCategories.isNotEmpty()
        ) {
            enqueueStrokesForRecognition(pageIndex, added.strokes)
        }
    }

    private fun enqueueStrokesForRecognition(pageIndex: Int, newlyAddedStrokes: List<InkStroke>) {
        val docId = controller?.documentId ?: return
        val newPolys = newlyAddedStrokes.map { it.data.toPolyline() }.filter { it.isNotEmpty() }
        val newBounds = StrokeRasterizer.computeBounds(newPolys) ?: return
        val colorArgb = newlyAddedStrokes.last().data.colorArgb
        val strokeWidth = newlyAddedStrokes.last().data.size

        val existing = pendingRecogGroup
        if (existing != null &&
            existing.documentId == docId &&
            existing.pageIndex == pageIndex &&
            existing.colorArgb == colorArgb &&
            existing.strokes.size + newlyAddedStrokes.size <= 5 &&
            StrokeRasterizer.isSpatiallyClose(existing.bounds, newBounds)
        ) {
            val mergedBounds = StrokeGroupBounds(
                minX = minOf(existing.bounds.minX, newBounds.minX),
                minY = minOf(existing.bounds.minY, newBounds.minY),
                maxX = maxOf(existing.bounds.maxX, newBounds.maxX),
                maxY = maxOf(existing.bounds.maxY, newBounds.maxY),
            )
            pendingRecogGroup = existing.copy(
                strokes = existing.strokes + newlyAddedStrokes,
                bounds = mergedBounds,
            )
        } else {
            // Immediately finalize previous group when musician moves to another spot on the score.
            if (existing != null) {
                recogTimerJob?.cancel()
                pendingRecogGroup = null
                runRecognitionForGroup(existing)
            }
            pendingRecogGroup = PendingRecognitionGroup(
                documentId = docId,
                pageIndex = pageIndex,
                strokes = newlyAddedStrokes,
                bounds = newBounds,
                colorArgb = colorArgb,
                strokeWidth = strokeWidth,
            )
        }

        recogTimerJob?.cancel()
        recogTimerJob = lifecycleScope.launch {
            delay(RECOGNITION_GROUP_TIMEOUT_MS)
            val group = pendingRecogGroup ?: return@launch
            pendingRecogGroup = null
            runRecognitionForGroup(group)
        }
    }

    private fun flushPendingRecognitionNow() {
        recogTimerJob?.cancel()
        val group = pendingRecogGroup ?: return
        pendingRecogGroup = null
        runRecognitionForGroup(group)
    }

    private fun cancelPendingRecognition() {
        recogTimerJob?.cancel()
        pendingRecogGroup = null
    }

    private fun runRecognitionForGroup(group: PendingRecognitionGroup) {
        val categories = uiState.enabledSymbolCategories
        if (categories.isEmpty()) return
        lifecycleScope.launch {
            val outcome = symbolRecognizer.recognize(
                strokes = group.strokes.mapNotNull { it.ink },
                enabledCategories = categories,
                colorArgb = group.colorArgb,
                strokeWidth = group.strokeWidth,
            ) ?: return@launch

            if (controller?.documentId != group.documentId) return@launch
            // Only swap if every stroke in the group is still present (not undone or erased).
            val present = androidStrokesByPage[group.pageIndex].orEmpty()
            if (group.strokes.any { target -> present.none { it === target } }) return@launch
            editPage(
                documentId = group.documentId,
                pageIndex = group.pageIndex,
                removed = PageAnnotations(strokes = group.strokes),
                added = PageAnnotations(symbols = listOf(outcome.symbol)),
            )
        }
    }

    private fun applyUndo() {
        cancelPendingRecognition()
        val edit = history.undo() ?: return
        editPage(uiState.documentId, edit.pageIndex, removed = edit.after, added = edit.before, recordHistory = false)
    }

    private fun applyRedo() {
        cancelPendingRecognition()
        val edit = history.redo() ?: return
        editPage(uiState.documentId, edit.pageIndex, removed = edit.before, added = edit.after, recordHistory = false)
    }

    private fun cleanPdfTitle(name: String): String =
        name.removeSuffix(".pdf").removeSuffix(".PDF")

    override fun onStop() {
        super.onStop()
        // The process may not live much longer; WorkManager finishes the job even if it does not.
        DriveSyncWorker.enqueue(this)
    }

    override fun onDestroy() {
        openDocumentJob?.cancel()
        openDocumentJob = null
        cancelPageLoadJobs()
        cancelPendingRecognition()
        symbolRecognizer.close()
        controller?.close()
        controller = null
        super.onDestroy()
    }

    companion object {
        private const val PREF_READING_MODE = "reading_mode"
        private const val PREF_PAGES_PER_VIEW = "pages_per_view"
        private const val PREF_HALF_PAGE_TURN = "half_page_turn"
        private const val PREF_AUTO_RECOGNIZE = "auto_recognize"
        private const val PREF_ENABLED_SYMBOL_CATEGORIES = "enabled_symbol_categories"
        private const val MAX_RESIDENT_BITMAPS = 10
        private const val SCAN_STYLUS_BTN_1 = 104
        private const val SCAN_STYLUS_BTN_2 = 109
        private const val STYLUS_DEBOUNCE_MS = 250L
        private const val DRIVE_SYNC_DEBOUNCE_MS = 2500L

        // Safety net behind the sync this screen does itself.
        private const val WORKER_DELAY_S = 10L
        private const val RETRY_DELAY_S = 30L
        private const val RECOGNITION_GROUP_TIMEOUT_MS = 520L
    }
}
