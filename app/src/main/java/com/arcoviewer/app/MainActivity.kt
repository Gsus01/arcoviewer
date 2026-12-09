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
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.ink.strokes.Stroke
import androidx.lifecycle.lifecycleScope
import com.arcoviewer.app.data.ArcoDatabase
import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.LocalFolderEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import com.arcoviewer.app.drive.DriveApiException
import com.arcoviewer.app.drive.DriveAuthManager
import com.arcoviewer.app.drive.DriveAuthOutcome
import com.arcoviewer.app.drive.DriveRepository
import com.arcoviewer.app.drive.OfflineStatus
import com.arcoviewer.app.drive.PinLinkResult
import com.arcoviewer.app.ink.DocumentUndoHistory
import com.arcoviewer.app.ink.ScoreAnnotationView
import com.arcoviewer.app.pdf.PdfDocumentController
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.pdf.SampleScoreGenerator
import com.arcoviewer.app.storage.LocalBrowserItem
import com.arcoviewer.app.storage.LocalFolderBrowser
import com.arcoviewer.app.storage.StrokeStore
import com.arcoviewer.app.ui.FolderCrumb
import com.arcoviewer.app.ui.LibraryScreen
import com.arcoviewer.app.ui.LibraryUiState
import com.arcoviewer.app.ui.ScoreViewerScreen
import com.arcoviewer.app.ui.ScoreViewerUiState
import com.arcoviewer.app.ui.SettingsDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private enum class AppScreen {
    LIBRARY,
    VIEWER,
}

class MainActivity : ComponentActivity() {

    private lateinit var strokeStore: StrokeStore
    private lateinit var driveDao: DriveDao
    private lateinit var driveAuth: DriveAuthManager
    private lateinit var driveRepository: DriveRepository

    private var controller: PdfDocumentController? = null
    private var annotationViewRef: ScoreAnnotationView? = null
    private val inFlightPages = mutableSetOf<Int>()
    private val saveJobs = mutableMapOf<Int, Job>()
    private var folderItemsJob: Job? = null
    private val history = DocumentUndoHistory<List<Stroke>>()

    private var lastStylusButtonTimeMs = 0L
    private var lastStylusButtonId = -1
    private var pendingDriveAction: (suspend (String) -> Unit)? = null

    private var activeScreen by mutableStateOf(AppScreen.LIBRARY)
    private var uiState by mutableStateOf(ScoreViewerUiState())
    private var libraryState by mutableStateOf(LibraryUiState())

    private val openPdfLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
            openPdfUri(uri)
        }
    }

    private val openLocalFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri: Uri? ->
        if (treeUri != null) {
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
        strokeStore = StrokeStore(this)
        driveAuth = DriveAuthManager(this)
        driveDao = ArcoDatabase.getInstance(this).driveDao()
        driveRepository = DriveRepository(this, driveDao)

        val savedModeName = getPreferences(MODE_PRIVATE).getString(PREF_READING_MODE, ReadingMode.CONTINUOUS.name)
        val savedMode = ReadingMode.entries.firstOrNull { it.name == savedModeName } ?: ReadingMode.CONTINUOUS
        uiState = uiState.copy(readingMode = savedMode)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        configureImmersiveMode()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (uiState.settingsOpen) {
                        uiState = uiState.copy(settingsOpen = false)
                        return
                    }
                    when (activeScreen) {
                        AppScreen.VIEWER -> activeScreen = AppScreen.LIBRARY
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
            }
        }

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                when (activeScreen) {
                    AppScreen.LIBRARY -> {
                        LibraryScreen(
                            state = libraryState,
                            activeScoreTitle = uiState.title.takeIf { uiState.pageCount > 0 },
                            onResumeActiveScore = { activeScreen = AppScreen.VIEWER },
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
                            onOpenSampleScore = {
                                openSampleScore()
                                activeScreen = AppScreen.VIEWER
                            },
                            onOpenSettings = { uiState = uiState.copy(settingsOpen = true) },
                            onOpenDriveFolder = { folder -> openPinnedDriveFolder(folder) },
                            onSyncDriveFolder = { folder ->
                                syncFolderTree(folder.folderId, folder.folderId, folder.resourceKey)
                            },
                            onRemoveDriveFolder = { folder -> unpinDriveFolder(folder) },
                            onOpenLocalFolder = { folder -> openLocalFolder(folder) },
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
                            onOpenLocalItem = { item -> handleOpenLocalItem(item) },
                            onDismissMessage = { libraryState = libraryState.copy(statusMessage = null) },
                        )

                        if (uiState.settingsOpen) {
                            SettingsDialog(
                                readingMode = uiState.readingMode,
                                onReadingModeChange = { mode -> changeReadingMode(mode) },
                                onOpenSampleScore = {
                                    uiState = uiState.copy(settingsOpen = false)
                                    openSampleScore()
                                    activeScreen = AppScreen.VIEWER
                                },
                                onDismiss = { uiState = uiState.copy(settingsOpen = false) },
                            )
                        }
                    }

                    AppScreen.VIEWER -> ScoreViewerScreen(
                        state = uiState,
                        onViewCreated = { annotationViewRef = it },
                        onOpenLibrary = { activeScreen = AppScreen.LIBRARY },
                        onOpenPdf = { openPdfLauncher.launch(arrayOf("application/pdf")) },
                        onOpenSampleScore = { openSampleScore() },
                        onPreviousPage = { goToPage(uiState.pageIndex - 1) },
                        onNextPage = { goToPage(uiState.pageIndex + 1) },
                        onVisiblePageChanged = { visibleIdx ->
                            if (uiState.pageIndex != visibleIdx) {
                                uiState = uiState.copy(pageIndex = visibleIdx)
                                ensurePageLoaded(visibleIdx)
                                ensurePageLoaded(visibleIdx + 1)
                                ensurePageLoaded(visibleIdx - 1)
                            }
                        },
                        onRequestPage = { ensurePageLoaded(it) },
                        onToggleToolbar = { uiState = uiState.copy(toolbarVisible = !uiState.toolbarVisible) },
                        onToggleAutoCrop = {
                            val nextCrop = !uiState.cropFitted
                            uiState = uiState.copy(
                                cropFitted = nextCrop,
                                cropCommandSeq = uiState.cropCommandSeq + 1,
                                cropCommandValue = nextCrop,
                            )
                        },
                        onManualViewportAdjusted = {
                            if (uiState.cropFitted) {
                                uiState = uiState.copy(cropFitted = false)
                            }
                        },
                        onOpenSettings = { uiState = uiState.copy(settingsOpen = true) },
                        onCloseSettings = { uiState = uiState.copy(settingsOpen = false) },
                        onReadingModeChange = { mode -> changeReadingMode(mode) },
                        onToolStateChange = { uiState = uiState.copy(toolState = it) },
                        onStrokesCommitted = { pageIdx, strokes -> commitStrokes(pageIdx, strokes) },
                        onUndo = { applyUndo() },
                        onRedo = { applyRedo() },
                        onClearCurrentPage = { commitStrokes(uiState.pageIndex, emptyList()) },
                    )
                }
            }
        }

        val incomingUri = intent?.data
        if (incomingUri != null && intent.action == Intent.ACTION_VIEW) {
            openPdfUri(incomingUri)
        } else {
            // Preload last Drive PDF in background so the "Continuar leyendo" card is ready immediately.
            val lastDriveFileId = getPreferences(MODE_PRIVATE).getString(PREF_LAST_DRIVE_FILE_ID, null)
            if (lastDriveFileId != null) {
                lifecycleScope.launch {
                    val item = driveRepository.getItem(lastDriveFileId)
                    val file = item?.localPath?.let { File(it) }
                    if (item != null && file != null && file.exists() && file.length() > 0L) {
                        preloadDriveFile(item, file)
                    }
                }
            }
        }
    }

    private fun changeReadingMode(mode: ReadingMode) {
        getPreferences(MODE_PRIVATE).edit().putString(PREF_READING_MODE, mode.name).apply()
        uiState = uiState.copy(
            readingMode = mode,
            cropFitted = true,
            cropCommandSeq = uiState.cropCommandSeq + 1,
            cropCommandValue = true,
        )
        if (uiState.pageCount > 0) {
            ensurePageLoaded(uiState.pageIndex)
            ensurePageLoaded(uiState.pageIndex + 1)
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
            libraryState = libraryState.copy(
                statusMessage = "Carpeta local \"$name\" añadida.",
                isErrorStatus = false,
            )
            openLocalFolder(entity)
        }
    }

    private fun openLocalFolder(folder: LocalFolderEntity) {
        val uri = Uri.parse(folder.treeUri)
        val rootDocId = LocalFolderBrowser.rootDocumentId(uri)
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
            openPdfUri(item.uri)
        }
    }

    private fun removeLocalFolder(folder: LocalFolderEntity) {
        lifecycleScope.launch {
            driveDao.deleteLocalFolder(folder.treeUri)
            libraryState = libraryState.copy(
                statusMessage = "Carpeta \"${folder.name}\" quitada de la biblioteca.",
                isErrorStatus = false,
            )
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
                        libraryState = libraryState.copy(
                            isLoading = false,
                            statusMessage = "Carpeta \"${result.folder.name}\" añadida.",
                            isErrorStatus = false,
                        )
                        openPinnedDriveFolder(result.folder)
                    }
                    is PinLinkResult.DirectPdf -> {
                        libraryState = libraryState.copy(isLoading = false)
                        openDriveFileInViewer(result.item, result.localFile)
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
        )
        val target = stack.lastOrNull() ?: return
        folderItemsJob = lifecycleScope.launch {
            when (target) {
                is FolderCrumb.Drive -> {
                    driveRepository.observeFolderItems(target.folderId).collect { items ->
                        libraryState = libraryState.copy(currentDriveItems = items)
                    }
                }
                is FolderCrumb.Local -> {
                    libraryState = libraryState.copy(isLoading = true)
                    runCatching {
                        LocalFolderBrowser.listChildren(
                            this@MainActivity,
                            Uri.parse(target.treeUri),
                            target.documentId,
                        )
                    }.onSuccess { items ->
                        libraryState = libraryState.copy(currentLocalItems = items, isLoading = false)
                    }.onFailure { err ->
                        setLibraryError(err.message ?: "No se pudo leer la carpeta local.")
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
                    libraryState = libraryState.copy(
                        statusMessage = "Modo sin conexión: mostrando caché local.",
                        isErrorStatus = false,
                    )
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
                val downloaded = driveRepository.syncFolderTreeOffline(
                    accessToken = token,
                    folderId = folderId,
                    rootFolderId = rootFolderId,
                    resourceKey = resourceKey,
                ) { progress ->
                    libraryState = libraryState.copy(syncProgress = progress)
                }
                val summary = if (downloaded == 0) {
                    "Todo ya estaba al día para uso sin conexión."
                } else {
                    "Sincronización completada ($downloaded partituras descargadas)."
                }
                libraryState = libraryState.copy(
                    syncProgress = null,
                    statusMessage = summary,
                    isErrorStatus = false,
                )
            } finally {
                libraryState = libraryState.copy(syncProgress = null)
            }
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

        val cachedFile = item.localPath?.let { File(it) }
        val hasLocal = cachedFile != null && cachedFile.exists() && cachedFile.length() > 0L
        if (hasLocal && item.offlineStatus() == OfflineStatus.UP_TO_DATE) {
            openDriveFileInViewer(item, cachedFile)
            return
        }

        lifecycleScope.launch {
            libraryState = libraryState.copy(openingFileId = item.fileId, statusMessage = null)
            try {
                val token = when (val auth = driveAuth.authorize()) {
                    is DriveAuthOutcome.Authorized -> auth.accessToken
                    is DriveAuthOutcome.NeedsConsent -> {
                        if (hasLocal) {
                            null
                        } else {
                            libraryState = libraryState.copy(openingFileId = null)
                            pendingDriveAction = { t ->
                                val file = driveRepository.ensureFileDownloaded(t, item)
                                openDriveFileInViewer(item, file)
                            }
                            driveConsentLauncher.launch(IntentSenderRequest.Builder(auth.intentSender).build())
                            return@launch
                        }
                    }
                    is DriveAuthOutcome.Failed -> if (hasLocal) null else throw IllegalStateException(auth.message)
                }
                val localFile = try {
                    driveRepository.ensureFileDownloaded(token, item)
                } catch (io: IOException) {
                    if (hasLocal) cachedFile else throw io
                }
                openDriveFileInViewer(item, localFile)
            } catch (err: Exception) {
                setLibraryError(err.message ?: "No se pudo abrir la partitura.")
            } finally {
                libraryState = libraryState.copy(openingFileId = null)
            }
        }
    }

    private fun openDriveFileInViewer(item: DriveItemEntity, file: File) {
        lifecycleScope.launch {
            val opened = withContext(Dispatchers.IO) {
                runCatching {
                    PdfDocumentController.openFile(
                        file = file,
                        title = item.name.removeSuffix(".pdf").removeSuffix(".PDF"),
                        documentId = "drive_${item.fileId}",
                    )
                }
            }
            opened.onSuccess { doc ->
                getPreferences(MODE_PRIVATE).edit().putString(PREF_LAST_DRIVE_FILE_ID, item.fileId).apply()
                attachDocument(doc, driveCanEdit = item.canEdit)
                activeScreen = AppScreen.VIEWER
            }.onFailure { err ->
                setLibraryError(err.message ?: "No se pudo renderizar el PDF descargado.")
            }
        }
    }

    private fun preloadDriveFile(item: DriveItemEntity, file: File) {
        lifecycleScope.launch {
            val opened = withContext(Dispatchers.IO) {
                runCatching {
                    PdfDocumentController.openFile(
                        file = file,
                        title = item.name.removeSuffix(".pdf").removeSuffix(".PDF"),
                        documentId = "drive_${item.fileId}",
                    )
                }
            }
            opened.onSuccess { doc -> attachDocument(doc, driveCanEdit = item.canEdit) }
        }
    }

    private fun unpinDriveFolder(folder: PinnedFolderEntity) {
        lifecycleScope.launch {
            driveRepository.unpinFolder(folder.folderId)
            libraryState = libraryState.copy(
                statusMessage = "Carpeta \"${folder.name}\" quitada de la biblioteca.",
                isErrorStatus = false,
            )
        }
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
        if (hasFocus) configureImmersiveMode()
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
                        goToPage(uiState.pageIndex + 1)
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
                        goToPage(uiState.pageIndex - 1)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun configureImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insetsController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun openSampleScore() {
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) { SampleScoreGenerator.ensureSampleScore(this@MainActivity) }
            runCatching {
                PdfDocumentController.openFile(file, "Partitura de prueba")
            }.onSuccess { opened ->
                attachDocument(opened, driveCanEdit = null)
            }.onFailure { err ->
                uiState = uiState.copy(errorMessage = err.message ?: "Error al crear la partitura de prueba")
            }
        }
    }

    private fun openPdfUri(uri: Uri) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { PdfDocumentController.openUri(this@MainActivity, uri) }
            }
            result.onSuccess { opened ->
                attachDocument(opened, driveCanEdit = null)
                activeScreen = AppScreen.VIEWER
            }.onFailure { err ->
                setLibraryError(err.message ?: "No se pudo abrir el archivo PDF")
            }
        }
    }

    private fun attachDocument(newController: PdfDocumentController, driveCanEdit: Boolean?) {
        inFlightPages.clear()
        saveJobs.values.forEach { it.cancel() }
        saveJobs.clear()
        history.clear()
        controller?.close()
        controller = newController

        uiState = uiState.copy(
            documentId = newController.documentId,
            title = newController.title,
            driveCanEdit = driveCanEdit,
            pageIndex = 0,
            pageCount = newController.pageCount,
            pageDimensions = newController.pageDimensions,
            renderedPages = emptyMap(),
            strokesByPage = emptyMap(),
            canUndo = false,
            canRedo = false,
            cropFitted = true,
            cropCommandSeq = uiState.cropCommandSeq + 1,
            cropCommandValue = true,
            errorMessage = null,
        )
        ensurePageLoaded(0)
        ensurePageLoaded(1)
    }

    private fun goToPage(target: Int) {
        val doc = controller ?: return
        val clamped = target.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        if (clamped == uiState.pageIndex && uiState.renderedPages[clamped] != null) return
        uiState = uiState.copy(pageIndex = clamped)
        ensurePageLoaded(clamped)
        ensurePageLoaded(clamped + 1)
        ensurePageLoaded(clamped - 1)
    }

    private fun ensurePageLoaded(pageIndex: Int) {
        val doc = controller ?: return
        if (pageIndex !in 0 until doc.pageCount) return
        val hasBitmap = uiState.renderedPages.containsKey(pageIndex)
        val hasStrokes = uiState.strokesByPage.containsKey(pageIndex)
        if (hasBitmap && hasStrokes) return
        if (!inFlightPages.add(pageIndex)) return

        val docId = doc.documentId
        lifecycleScope.launch {
            try {
                val targetWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1200)
                val rendered = if (hasBitmap) uiState.renderedPages[pageIndex] else doc.renderPage(pageIndex, targetWidth)
                val strokes = if (hasStrokes) {
                    uiState.strokesByPage[pageIndex].orEmpty()
                } else {
                    strokeStore.loadPage(docId, pageIndex)
                }

                if (controller?.documentId != docId) return@launch

                val updatedPages = if (rendered != null) {
                    prunePageCache(uiState.renderedPages + (pageIndex to rendered), uiState.pageIndex)
                } else {
                    uiState.renderedPages
                }
                val updatedStrokes = if (!uiState.strokesByPage.containsKey(pageIndex)) {
                    uiState.strokesByPage + (pageIndex to strokes)
                } else {
                    uiState.strokesByPage
                }
                uiState = uiState.copy(
                    renderedPages = updatedPages,
                    strokesByPage = updatedStrokes,
                )
            } finally {
                inFlightPages.remove(pageIndex)
            }
        }
    }

    private fun prunePageCache(
        pages: Map<Int, com.arcoviewer.app.pdf.RenderedPage>,
        centerPage: Int,
    ): Map<Int, com.arcoviewer.app.pdf.RenderedPage> {
        if (pages.size <= MAX_RESIDENT_BITMAPS) return pages
        return pages.entries
            .sortedBy { kotlin.math.abs(it.key - centerPage) }
            .take(MAX_RESIDENT_BITMAPS)
            .associate { it.key to it.value }
    }

    private fun commitStrokes(pageIndex: Int, newStrokes: List<Stroke>) {
        val previous = uiState.strokesByPage[pageIndex].orEmpty()
        history.record(pageIndex, previous, newStrokes)
        uiState = uiState.copy(
            strokesByPage = uiState.strokesByPage + (pageIndex to newStrokes),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(pageIndex, newStrokes)
    }

    private fun applyUndo() {
        val edit = history.undo() ?: return
        uiState = uiState.copy(
            strokesByPage = uiState.strokesByPage + (edit.pageIndex to edit.before),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(edit.pageIndex, edit.before)
    }

    private fun applyRedo() {
        val edit = history.redo() ?: return
        uiState = uiState.copy(
            strokesByPage = uiState.strokesByPage + (edit.pageIndex to edit.after),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(edit.pageIndex, edit.after)
    }

    private fun persistPage(pageIndex: Int, strokes: List<Stroke>) {
        val doc = controller ?: return
        val docId = doc.documentId
        saveJobs[pageIndex]?.cancel()
        saveJobs[pageIndex] = lifecycleScope.launch {
            strokeStore.savePage(docId, pageIndex, strokes)
        }
    }

    override fun onDestroy() {
        controller?.close()
        controller = null
        super.onDestroy()
    }

    companion object {
        private const val PREF_READING_MODE = "reading_mode"
        private const val PREF_LAST_DRIVE_FILE_ID = "last_drive_file_id"
        private const val MAX_RESIDENT_BITMAPS = 6
        private const val SCAN_STYLUS_BTN_1 = 104
        private const val SCAN_STYLUS_BTN_2 = 109
        private const val STYLUS_DEBOUNCE_MS = 250L
    }
}
