package com.arcoviewer.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.arcoviewer.app.data.ArcoDatabase
import com.arcoviewer.app.data.DesktopArcoDatabase
import com.arcoviewer.app.data.DriveDao
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.FavoriteFolderEntity
import com.arcoviewer.app.data.FolderScoreOrderEntity
import com.arcoviewer.app.data.LocalFolderEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import com.arcoviewer.app.drive.DesktopAuthOutcome
import com.arcoviewer.app.drive.DesktopDriveAuthManager
import com.arcoviewer.app.drive.DesktopDriveSyncScheduler
import com.arcoviewer.app.drive.DriveApiClient
import com.arcoviewer.app.drive.DriveRepository
import com.arcoviewer.app.drive.DriveSyncEngine
import com.arcoviewer.app.drive.PinLinkResult
import com.arcoviewer.app.drive.SyncItemResult
import com.arcoviewer.app.ink.ArcoStroke
import com.arcoviewer.app.ink.DocumentUndoHistory
import com.arcoviewer.app.ink.InkTool
import com.arcoviewer.app.ink.InkToolState
import com.arcoviewer.app.music.DesktopMusicSymbolRecognizer
import com.arcoviewer.app.music.DesktopMusicSymbolRenderer
import com.arcoviewer.app.music.MusicSymbolAnnotation
import com.arcoviewer.app.music.StrokeGroupBounds
import com.arcoviewer.app.music.StrokeGrouping
import com.arcoviewer.app.music.SymbolCategory
import com.arcoviewer.app.pdf.DesktopPdfAnnotationBackend
import com.arcoviewer.app.pdf.DesktopPdfDocumentController
import com.arcoviewer.app.pdf.DesktopRenderedPage
import com.arcoviewer.app.pdf.PagesPerView
import com.arcoviewer.app.pdf.ReadingMode
import com.arcoviewer.app.pdf.SpreadNavigation
import com.arcoviewer.app.storage.ArcoStrokeStore
import com.arcoviewer.app.storage.AtomicFileIO
import com.arcoviewer.app.storage.DesktopAppDirs
import com.arcoviewer.app.storage.DesktopLocalFolderBrowser
import com.arcoviewer.app.storage.LocalBrowserItem
import com.arcoviewer.app.storage.ScoreOrderManager
import com.arcoviewer.app.ui.DesktopCanvasViewportController
import com.arcoviewer.app.ui.DriveSyncStatus
import com.arcoviewer.app.ui.FolderCrumb
import com.arcoviewer.app.ui.LibraryUiState
import com.arcoviewer.app.ui.ProgramScoreEntry
import com.arcoviewer.app.ui.ScoreViewerUiState
import com.arcoviewer.app.util.ArcoLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

enum class DesktopAppScreen {
    LIBRARY,
    VIEWER,
}

@Serializable
private data class DesktopPrefs(
    val readingMode: ReadingMode = ReadingMode.CONTINUOUS,
    val pagesPerView: PagesPerView = PagesPerView.AUTO,
    val halfPageTurnEnabled: Boolean = false,
    val autoRecognizeEnabled: Boolean = false,
    val enabledSymbolCategories: Set<SymbolCategory> = SymbolCategory.DEFAULT_ENABLED,
)

private data class DesktopActiveProgram(
    val folderKey: String,
    val folderName: String,
    val driveItemsById: Map<String, DriveItemEntity> = emptyMap(),
    val localItemsById: Map<String, LocalBrowserItem> = emptyMap(),
    val entries: List<ProgramScoreEntry> = emptyList(),
)

private data class DesktopPageAnnotations(
    val strokes: List<ArcoStroke> = emptyList(),
    val symbols: List<MusicSymbolAnnotation> = emptyList(),
)

private data class DesktopPendingRecogGroup(
    val documentId: String,
    val pageIndex: Int,
    val strokes: List<ArcoStroke>,
    val bounds: StrokeGroupBounds,
    val colorArgb: Int,
    val strokeWidth: Float,
)

/**
 * Full Desktop application state controller with functional parity to Android's `MainActivity`:
 * Library, Drive offline sync, bidirectional annotation sync, local folders, program order,
 * PDF rendering/caching, Bravura symbol recognition, undo/redo, and preferences persistence.
 */
class DesktopAppController(
    val dataDir: File = DesktopAppDirs.dataDir(),
    val cacheDir: File = DesktopAppDirs.cacheDir(),
    uiDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Main,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + uiDispatcher)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val prefsFile = File(dataDir, "prefs.json")

    private val database: ArcoDatabase = DesktopArcoDatabase.open(File(dataDir, ArcoDatabase.DB_NAME))
    private val driveDao: DriveDao = database.driveDao()
    val strokeStore: ArcoStrokeStore = ArcoStrokeStore(dataDir)
    val symbolRenderer: DesktopMusicSymbolRenderer = DesktopMusicSymbolRenderer()
    private val pdfBackend = DesktopPdfAnnotationBackend(symbolRenderer)
    private val driveApi = DriveApiClient()
    val driveAuth: DesktopDriveAuthManager = DesktopDriveAuthManager(dataDir)
    private val driveRepository = DriveRepository(dataDir, driveDao, strokeStore, pdfBackend, driveApi)
    private val driveSyncEngine = DriveSyncEngine(dataDir, cacheDir, driveDao, strokeStore, pdfBackend, driveApi)
    private val syncScheduler = DesktopDriveSyncScheduler(
        scope = scope,
        dao = driveDao,
        auth = driveAuth,
        syncEngine = driveSyncEngine,
        onSyncResult = ::handleBackgroundSyncResult,
    )
    private val symbolRecognizer = DesktopMusicSymbolRecognizer()
    val viewportController = DesktopCanvasViewportController()

    private var pdfController: DesktopPdfDocumentController? = null
    private var openDocumentJob: Job? = null
    private var openDocumentSeq = 0L
    private val pageLoadJobs = mutableListOf<Job>()
    private val inFlightPages = mutableSetOf<String>()
    private val saveJobs = ConcurrentHashMap<String, Job>()
    private val saveMutexes = ConcurrentHashMap<String, Mutex>()
    private val closed = AtomicBoolean(false)
    private val prefsMutex = Mutex()
    private var prefsSaveJob: Job? = null
    private var pendingRecogGroup: DesktopPendingRecogGroup? = null
    private var recogTimerJob: Job? = null
    private var folderItemsJob: Job? = null
    private val history = DocumentUndoHistory<DesktopPageAnnotations>()
    private var activeProgram: DesktopActiveProgram? = null
    private var pendingDriveAction: (suspend (String) -> Unit)? = null

    var activeScreen by mutableStateOf(DesktopAppScreen.LIBRARY)
        private set
    var libraryState by mutableStateOf(LibraryUiState())
        private set
    var viewerState by mutableStateOf(ScoreViewerUiState())
        private set
    var renderedPages by mutableStateOf<Map<Int, DesktopRenderedPage>>(emptyMap())
        private set
    var strokesByPage by mutableStateOf<Map<Int, List<ArcoStroke>>>(emptyMap())
        private set
    var oauthConfigDialogOpen by mutableStateOf(false)
        private set
    var oauthConfigError by mutableStateOf<String?>(null)
        private set

    init {
        val prefs = loadPrefs()
        viewerState = viewerState.copy(
            readingMode = prefs.readingMode,
            pagesPerView = prefs.pagesPerView,
            halfPageTurnEnabled = prefs.halfPageTurnEnabled,
            autoRecognizeEnabled = prefs.autoRecognizeEnabled,
            enabledSymbolCategories = prefs.enabledSymbolCategories,
            // Navigation/pan is default; selecting any drawing tool or pressing D enables mouse drawing.
            toolState = InkToolState(allowFingerDrawing = false),
        )
        observeLibraryData()
        attemptSilentDriveSignIn()
    }

    private fun currentVisiblePageIndices(): List<Int> =
        SpreadNavigation.visiblePages(
            readingMode = viewerState.readingMode,
            pageIndex = viewerState.pageIndex,
            halfTurnStep = viewerState.halfTurnStep,
            columns = viewerState.effectivePagesPerView,
            pageCount = viewerState.pageCount,
        )

    fun viewerStateWithAnnotations(): ScoreViewerUiState {
        val visible = currentVisiblePageIndices()
        val hasAnns = visible.any { page ->
            strokesByPage[page].orEmpty().isNotEmpty() ||
                viewerState.symbolsByPage[page].orEmpty().isNotEmpty()
        }
        return viewerState.copy(hasCurrentPageAnnotations = hasAnns)
    }

    private fun loadPrefs(): DesktopPrefs = runCatching {
        if (prefsFile.exists() && prefsFile.length() > 0L) {
            json.decodeFromString<DesktopPrefs>(prefsFile.readText(Charsets.UTF_8))
        } else {
            DesktopPrefs()
        }
    }.getOrDefault(DesktopPrefs())

    private fun savePrefs() {
        val snapshot = DesktopPrefs(
            readingMode = viewerState.readingMode,
            pagesPerView = viewerState.pagesPerView,
            halfPageTurnEnabled = viewerState.halfPageTurnEnabled,
            autoRecognizeEnabled = viewerState.autoRecognizeEnabled,
            enabledSymbolCategories = viewerState.enabledSymbolCategories,
        )
        val prev = prefsSaveJob
        prefsSaveJob = scope.launch(Dispatchers.IO) {
            prev?.join()
            prefsMutex.withLock {
                try {
                    AtomicFileIO.writeBytesAtomic(prefsFile, json.encodeToString(snapshot).toByteArray(Charsets.UTF_8))
                } catch (err: Exception) {
                    ArcoLog.w("ArcoPrefs", "Failed saving desktop preferences: ${err.message}")
                }
            }
        }
    }

    private fun observeLibraryData() {
        scope.launch {
            driveRepository.observePinnedFolders().collect { folders ->
                libraryState = libraryState.copy(pinnedDriveFolders = folders)
            }
        }
        scope.launch {
            driveDao.observeLocalFolders().collect { locals ->
                libraryState = libraryState.copy(localFolders = locals)
            }
        }
        scope.launch {
            driveDao.observeFavoriteFolders().collect { favs ->
                libraryState = libraryState.copy(favoriteFolders = favs)
            }
        }
    }

    private fun attemptSilentDriveSignIn() {
        if (!driveAuth.hasStoredSession()) return
        scope.launch {
            when (driveAuth.authorizeSilently()) {
                is DesktopAuthOutcome.Authorized -> {
                    libraryState = libraryState.copy(isDriveConnected = true)
                    syncScheduler.scheduleUpload(delayMs = 2_000L)
                }
                else -> Unit
            }
        }
    }

    // -------------------------------------------------------------------------
    // Google Drive OAuth & Library Actions
    // -------------------------------------------------------------------------

    fun connectDrive() {
        withDriveToken {
            showLibraryInfo("Conectado a Google Drive")
            syncScheduler.scheduleUpload(delayMs = 500L)
        }
    }

    fun dismissOAuthConfigDialog() {
        oauthConfigDialogOpen = false
        oauthConfigError = null
        pendingDriveAction = null
    }

    fun saveOAuthConfigAndConnect(rawJson: String) {
        try {
            driveAuth.saveClientConfigFromJson(rawJson)
            oauthConfigDialogOpen = false
            oauthConfigError = null
            val action = pendingDriveAction
            pendingDriveAction = null
            if (action != null) {
                withDriveToken(action)
            } else {
                connectDrive()
            }
        } catch (err: Exception) {
            oauthConfigError = err.message ?: "JSON OAuth no válido."
        }
    }

    private fun withDriveToken(action: suspend (String) -> Unit) {
        scope.launch {
            libraryState = libraryState.copy(isLoading = true, statusMessage = null, isErrorStatus = false)
            when (val outcome = driveAuth.authorizeInteractive(
                onAuthUrlReady = {
                    showLibraryInfo("Se ha abierto el navegador para autorizar Google Drive...")
                },
            )) {
                is DesktopAuthOutcome.Authorized -> {
                    libraryState = libraryState.copy(isDriveConnected = true, isLoading = false)
                    runDriveActionSafely(outcome.accessToken, action)
                }
                is DesktopAuthOutcome.NeedsClientConfig -> {
                    pendingDriveAction = action
                    libraryState = libraryState.copy(isLoading = false)
                    oauthConfigError = null
                    oauthConfigDialogOpen = true
                }
                is DesktopAuthOutcome.Failed -> {
                    libraryState = libraryState.copy(isLoading = false)
                    setLibraryError(outcome.message)
                }
            }
        }
    }

    private suspend fun runDriveActionSafely(token: String, action: suspend (String) -> Unit) {
        try {
            action(token)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            setLibraryError(err.message ?: "Error al comunicarse con Google Drive.")
        } finally {
            libraryState = libraryState.copy(isLoading = false, openingFileId = null)
        }
    }

    fun pinDriveUrl(rawUrl: String) {
        withDriveToken { token ->
            libraryState = libraryState.copy(isLoading = true, statusMessage = "Añadiendo enlace de Google Drive...")
            when (val result = driveRepository.pinFromUrl(token, rawUrl)) {
                is PinLinkResult.PinnedFolder -> {
                    showLibraryInfo("Carpeta añadida: ${result.folder.name}")
                    enterDriveFolder(
                        FolderCrumb.Drive(
                            folderId = result.folder.folderId,
                            rootFolderId = result.folder.folderId,
                            name = result.folder.name,
                            resourceKey = result.folder.resourceKey,
                        ),
                        resetStack = true,
                    )
                }
                is PinLinkResult.DirectPdf -> {
                    openDrivePdfFile(result.item, result.localFile, programEntryId = null)
                }
            }
        }
    }

    fun addLocalFolder(folder: File) {
        if (!folder.exists() || !folder.isDirectory) {
            setLibraryError("La carpeta seleccionada no existe.")
            return
        }
        scope.launch {
            val path = folder.absolutePath
            val name = DesktopLocalFolderBrowser.resolveFolderName(folder)
            driveDao.upsertLocalFolder(
                LocalFolderEntity(
                    treeUri = path,
                    name = name,
                    addedAtMs = System.currentTimeMillis(),
                ),
            )
            showLibraryInfo("Carpeta local añadida: $name")
            enterLocalFolder(FolderCrumb.Local(path, path, name), resetStack = true)
        }
    }

    fun removeLocalFolder(folder: LocalFolderEntity) {
        scope.launch {
            driveDao.deleteLocalFavoritesByRoot(folder.treeUri)
            driveDao.deleteLocalFolder(folder.treeUri)
            showLibraryInfo("Carpeta local quitada")
        }
    }

    fun openLocalFolder(folder: LocalFolderEntity) {
        enterLocalFolder(FolderCrumb.Local(folder.treeUri, folder.treeUri, folder.name), resetStack = true)
    }

    fun openDriveFolder(folder: PinnedFolderEntity) {
        enterDriveFolder(
            FolderCrumb.Drive(folder.folderId, folder.folderId, folder.name, folder.resourceKey),
            resetStack = true,
        )
    }

    fun unpinDriveFolder(folder: PinnedFolderEntity) {
        scope.launch {
            driveDao.deleteDriveFavoritesByRoot(folder.folderId)
            driveRepository.unpinFolder(folder.folderId)
            showLibraryInfo("Carpeta eliminada")
        }
    }

    fun openFavoriteFolder(fav: FavoriteFolderEntity) {
        if (fav.isDrive) {
            enterDriveFolder(
                FolderCrumb.Drive(fav.folderId, fav.rootId, fav.name, fav.resourceKey),
                resetStack = true,
            )
        } else {
            enterLocalFolder(
                FolderCrumb.Local(fav.rootId, fav.folderId, fav.name),
                resetStack = true,
            )
        }
    }

    fun removeFavoriteFolder(fav: FavoriteFolderEntity) {
        scope.launch {
            driveDao.deleteFavoriteFolder(fav.key)
            showLibraryInfo("Quitado de favoritos")
        }
    }

    fun toggleDriveFolderFavorite(item: DriveItemEntity) {
        if (!item.isFolder) return
        val key = FavoriteFolderEntity.driveKey(item.fileId)
        scope.launch {
            if (key in libraryState.favoriteKeys) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitado de favoritos")
            } else {
                val parentName = libraryState.currentFolder?.name ?: "Google Drive"
                driveDao.upsertFavoriteFolder(
                    FavoriteFolderEntity(
                        key = key,
                        isDrive = true,
                        folderId = item.fileId,
                        rootId = item.rootFolderId,
                        name = item.name,
                        parentName = parentName,
                        resourceKey = null,
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                showLibraryInfo("Añadido a favoritos: ${item.name}")
            }
        }
    }

    fun togglePinnedDriveFolderFavorite(folder: PinnedFolderEntity) {
        val key = FavoriteFolderEntity.driveKey(folder.folderId)
        scope.launch {
            if (key in libraryState.favoriteKeys) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitado de favoritos")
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
                showLibraryInfo("Añadido a favoritos: ${folder.name}")
            }
        }
    }

    fun toggleLocalFolderFavorite(item: LocalBrowserItem) {
        if (!item.isFolder) return
        val crumb = libraryState.currentFolder as? FolderCrumb.Local ?: return
        val key = FavoriteFolderEntity.localKey(crumb.treeUri, item.documentId)
        scope.launch {
            if (key in libraryState.favoriteKeys) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitado de favoritos")
            } else {
                driveDao.upsertFavoriteFolder(
                    FavoriteFolderEntity(
                        key = key,
                        isDrive = false,
                        folderId = item.documentId,
                        rootId = crumb.treeUri,
                        name = item.name,
                        parentName = crumb.name,
                        resourceKey = null,
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                showLibraryInfo("Añadido a favoritos: ${item.name}")
            }
        }
    }

    fun toggleRootLocalFolderFavorite(folder: LocalFolderEntity) {
        val key = FavoriteFolderEntity.localRootKey(folder.treeUri)
        scope.launch {
            if (key in libraryState.favoriteKeys) {
                driveDao.deleteFavoriteFolder(key)
                showLibraryInfo("Quitado de favoritos")
            } else {
                driveDao.upsertFavoriteFolder(
                    FavoriteFolderEntity(
                        key = key,
                        isDrive = false,
                        folderId = folder.treeUri,
                        rootId = folder.treeUri,
                        name = folder.name,
                        parentName = "",
                        resourceKey = null,
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                showLibraryInfo("Añadido a favoritos: ${folder.name}")
            }
        }
    }

    fun navigateBreadcrumb(index: Int) {
        if (index < 0) {
            folderItemsJob?.cancel()
            libraryState = libraryState.copy(
                folderStack = emptyList(),
                currentDriveItems = emptyList(),
                currentLocalItems = emptyList(),
                currentProgramEntries = emptyList(),
            )
            return
        }
        val stack = libraryState.folderStack
        if (index !in stack.indices) return
        val target = stack[index]
        val trimmed = stack.take(index + 1)
        when (target) {
            is FolderCrumb.Drive -> enterDriveFolder(target, customStack = trimmed)
            is FolderCrumb.Local -> enterLocalFolder(target, customStack = trimmed)
        }
    }

    fun navigateUpFolder() {
        val stack = libraryState.folderStack
        if (stack.size <= 1) {
            navigateBreadcrumb(-1)
        } else {
            navigateBreadcrumb(stack.lastIndex - 1)
        }
    }

    private fun enterDriveFolder(
        crumb: FolderCrumb.Drive,
        resetStack: Boolean = false,
        customStack: List<FolderCrumb>? = null,
    ) {
        val newStack = customStack ?: if (resetStack) listOf(crumb) else libraryState.folderStack + crumb
        libraryState = libraryState.copy(
            folderStack = newStack,
            currentLocalItems = emptyList(),
            currentProgramEntries = emptyList(),
        )
        folderItemsJob?.cancel()
        folderItemsJob = scope.launch {
            combine(
                driveRepository.observeFolderItems(crumb.folderId),
                driveDao.observeFolderScoreOrder(crumb.folderKey),
            ) { items, orderEntity ->
                items to parseOrderIds(orderEntity?.orderedIdsJson)
            }.collect { (items, savedOrder) ->
                val folders = items.filter { it.isFolder }
                val pdfs = ScoreOrderManager.applyOrder(
                    items = items.filter { it.isPdf },
                    savedOrderIds = savedOrder,
                    idOf = { it.fileId },
                    fallbackNameOf = { it.name },
                )
                val entries = pdfs.map { ProgramScoreEntry(it.fileId, cleanPdfTitle(it.name)) }
                libraryState = libraryState.copy(
                    currentDriveItems = folders + pdfs,
                    currentProgramEntries = entries,
                )
                if (activeProgram?.folderKey == crumb.folderKey) {
                    activeProgram = DesktopActiveProgram(
                        folderKey = crumb.folderKey,
                        folderName = crumb.name,
                        driveItemsById = pdfs.associateBy { it.fileId },
                        entries = entries,
                    )
                    viewerState = viewerState.copy(programEntries = entries)
                }
            }
        }
        // Silently refresh folder metadata if we have a valid token.
        scope.launch {
            val auth = driveAuth.authorizeSilently() as? DesktopAuthOutcome.Authorized ?: return@launch
            libraryState = libraryState.copy(isDriveConnected = true)
            try {
                driveRepository.refreshFolder(auth.accessToken, crumb.folderId, crumb.rootFolderId, crumb.resourceKey)
            } catch (_: Exception) {
            }
        }
    }

    private fun enterLocalFolder(
        crumb: FolderCrumb.Local,
        resetStack: Boolean = false,
        customStack: List<FolderCrumb>? = null,
    ) {
        val newStack = customStack ?: if (resetStack) listOf(crumb) else libraryState.folderStack + crumb
        libraryState = libraryState.copy(
            folderStack = newStack,
            currentDriveItems = emptyList(),
            currentProgramEntries = emptyList(),
            isLoading = true,
        )
        folderItemsJob?.cancel()
        folderItemsJob = scope.launch {
            val rawItems = DesktopLocalFolderBrowser.listChildren(File(crumb.documentId))
            libraryState = libraryState.copy(isLoading = false)
            driveDao.observeFolderScoreOrder(crumb.folderKey).collect { orderEntity ->
                val savedOrder = parseOrderIds(orderEntity?.orderedIdsJson)
                val folders = rawItems.filter { it.isFolder }
                val pdfs = ScoreOrderManager.applyOrder(
                    items = rawItems.filter { !it.isFolder },
                    savedOrderIds = savedOrder,
                    idOf = { it.documentId },
                    fallbackNameOf = { it.name },
                )
                val entries = pdfs.map { ProgramScoreEntry(it.documentId, cleanPdfTitle(it.name)) }
                libraryState = libraryState.copy(
                    currentLocalItems = folders + pdfs,
                    currentProgramEntries = entries,
                )
                if (activeProgram?.folderKey == crumb.folderKey) {
                    activeProgram = DesktopActiveProgram(
                        folderKey = crumb.folderKey,
                        folderName = crumb.name,
                        localItemsById = pdfs.associateBy { it.documentId },
                        entries = entries,
                    )
                    viewerState = viewerState.copy(programEntries = entries)
                }
            }
        }
    }

    fun refreshCurrentFolder() {
        val crumb = libraryState.currentFolder ?: return
        when (crumb) {
            is FolderCrumb.Drive -> withDriveToken { token ->
                libraryState = libraryState.copy(isLoading = true)
                driveRepository.refreshFolder(token, crumb.folderId, crumb.rootFolderId, crumb.resourceKey)
                showLibraryInfo("Carpeta actualizada")
            }
            is FolderCrumb.Local -> enterLocalFolder(crumb, customStack = libraryState.folderStack)
        }
    }

    fun syncDriveFolderOffline(folderId: String, rootFolderId: String, resourceKey: String? = null) {
        withDriveToken { token ->
            saveJobs.values.toList().forEach { it.join() }
            val pendingItems = driveDao.getPendingSyncItems()
            var uploadedCount = 0
            for (pending in pendingItems) {
                val res = driveSyncEngine.syncItem(token, pending.fileId)
                handleBackgroundSyncResult(pending.fileId, res)
                if (res is SyncItemResult.SyncedPdf ||
                    res is SyncItemResult.ConflictMergedPdf ||
                    res is SyncItemResult.SyncedReadOnlyBackup
                ) {
                    uploadedCount++
                }
            }
            val downloaded = driveRepository.syncFolderTreeOffline(
                accessToken = token,
                folderId = folderId,
                rootFolderId = rootFolderId,
                resourceKey = resourceKey,
            ) { progress ->
                libraryState = libraryState.copy(syncProgress = progress)
            }
            libraryState = libraryState.copy(syncProgress = null)
            showLibraryInfo(
                when {
                    uploadedCount > 0 && downloaded > 0 ->
                        "Subidas $uploadedCount anotaciones y descargadas $downloaded partituras"
                    uploadedCount > 0 ->
                        "Subidas $uploadedCount partituras con anotaciones"
                    downloaded > 0 ->
                        "Descargadas $downloaded partituras para uso offline"
                    else ->
                        "Todo actualizado para uso offline"
                },
            )
        }
    }

    fun syncCurrentFolder() {
        val crumb = libraryState.currentFolder as? FolderCrumb.Drive ?: return
        syncDriveFolderOffline(crumb.folderId, crumb.rootFolderId, crumb.resourceKey)
    }

    fun syncFavoriteFolder(fav: FavoriteFolderEntity) {
        if (!fav.isDrive) return
        syncDriveFolderOffline(fav.folderId, fav.rootId, fav.resourceKey)
    }

    fun commitCurrentFolderOrder(orderedIds: List<String>) {
        val crumb = libraryState.currentFolder ?: return
        saveFolderOrder(crumb.folderKey, orderedIds)
    }

    fun commitActiveProgramOrder(orderedIds: List<String>) {
        val prog = activeProgram ?: return
        saveFolderOrder(prog.folderKey, orderedIds)
    }

    private fun saveFolderOrder(folderKey: String, orderedIds: List<String>) {
        val prog = activeProgram
        if (prog != null && prog.folderKey == folderKey) {
            val reorderedEntries = ScoreOrderManager.applyOrder(
                items = prog.entries,
                savedOrderIds = orderedIds,
                idOf = { it.id },
                fallbackNameOf = { it.title },
            )
            activeProgram = prog.copy(entries = reorderedEntries)
            viewerState = viewerState.copy(programEntries = reorderedEntries)
        }
        scope.launch {
            driveDao.upsertFolderScoreOrder(
                FolderScoreOrderEntity(folderKey, json.encodeToString(orderedIds)),
            )
        }
    }

    private fun parseOrderIds(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<String>>(raw) }.getOrDefault(emptyList())
    }

    fun openDriveItem(item: DriveItemEntity) {
        if (item.isFolder) {
            enterDriveFolder(FolderCrumb.Drive(item.fileId, item.rootFolderId, item.name))
            return
        }
        val crumb = libraryState.currentFolder as? FolderCrumb.Drive
        if (crumb != null) {
            val pdfs = libraryState.currentDriveItems.filter { it.isPdf }
            activeProgram = DesktopActiveProgram(
                folderKey = crumb.folderKey,
                folderName = crumb.name,
                driveItemsById = pdfs.associateBy { it.fileId },
                entries = libraryState.currentProgramEntries,
            )
        }
        openDriveScore(item, programEntryId = if (crumb != null) item.fileId else null)
    }

    fun openLocalItem(item: LocalBrowserItem) {
        val crumb = libraryState.currentFolder as? FolderCrumb.Local ?: return
        if (item.isFolder) {
            enterLocalFolder(FolderCrumb.Local(crumb.treeUri, item.documentId, item.name))
            return
        }
        val pdfs = libraryState.currentLocalItems.filter { !it.isFolder }
        activeProgram = DesktopActiveProgram(
            folderKey = crumb.folderKey,
            folderName = crumb.name,
            localItemsById = pdfs.associateBy { it.documentId },
            entries = libraryState.currentProgramEntries,
        )
        openLocalPdfFile(File(item.pathOrUri), programEntryId = item.documentId)
    }

    fun selectProgramScoreFromLibrary(entry: ProgramScoreEntry) {
        val crumb = libraryState.currentFolder ?: return
        when (crumb) {
            is FolderCrumb.Drive -> {
                val item = libraryState.currentDriveItems.firstOrNull { it.fileId == entry.id } ?: return
                openDriveItem(item)
            }
            is FolderCrumb.Local -> {
                val item = libraryState.currentLocalItems.firstOrNull { it.documentId == entry.id } ?: return
                openLocalItem(item)
            }
        }
    }

    fun openFromActiveProgram(entry: ProgramScoreEntry) {
        val prog = activeProgram ?: return
        prog.driveItemsById[entry.id]?.let {
            openDriveScore(it, programEntryId = entry.id)
            return
        }
        prog.localItemsById[entry.id]?.let {
            openLocalPdfFile(File(it.pathOrUri), programEntryId = entry.id)
        }
    }

    fun stepProgramScore(delta: Int) {
        val prog = activeProgram ?: return
        val idx = prog.entries.indexOfFirst { it.id == viewerState.activeProgramEntryId }
        val target = idx + delta
        if (target in prog.entries.indices) {
            openFromActiveProgram(prog.entries[target])
        }
    }

    fun openSingleLocalPdf(file: File) {
        activeProgram = null
        openLocalPdfFile(file, programEntryId = null)
    }

    // -------------------------------------------------------------------------
    // Viewer Opening, Rendering, Annotations, ML Recognition & Sync
    // -------------------------------------------------------------------------

    private fun openDriveScore(item: DriveItemEntity, programEntryId: String?) {
        scope.launch {
            libraryState = libraryState.copy(openingFileId = item.fileId)
            val silentToken = (driveAuth.authorizeSilently() as? DesktopAuthOutcome.Authorized)?.accessToken
            try {
                val file = driveRepository.ensureFileDownloaded(silentToken, item)
                libraryState = libraryState.copy(openingFileId = null)
                openDrivePdfFile(item, file, programEntryId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: IllegalStateException) {
                libraryState = libraryState.copy(openingFileId = null)
                withDriveToken { token ->
                    val file = driveRepository.ensureFileDownloaded(token, item)
                    openDrivePdfFile(item, file, programEntryId)
                }
            } catch (err: Exception) {
                libraryState = libraryState.copy(openingFileId = null)
                setLibraryError(err.message ?: "No se pudo abrir la partitura.")
            }
        }
    }

    private fun openLocalPdfFile(file: File, programEntryId: String?) {
        val seq = ++openDocumentSeq
        openDocumentJob?.cancel()
        openDocumentJob = scope.launch {
            try {
                val ctrl = DesktopPdfDocumentController.openFile(file)
                if (seq != openDocumentSeq) {
                    ctrl.close()
                    return@launch
                }
                activateController(ctrl, driveFileId = null, driveCanEdit = null, driveHasPendingSync = false, programEntryId = programEntryId)
                activeScreen = DesktopAppScreen.VIEWER
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (seq == openDocumentSeq) {
                    setLibraryError(err.message ?: "No se pudo abrir el PDF.")
                }
            }
        }
    }

    private fun openDrivePdfFile(item: DriveItemEntity, file: File, programEntryId: String?) {
        val seq = ++openDocumentSeq
        openDocumentJob?.cancel()
        openDocumentJob = scope.launch {
            val latestItem = driveDao.getItem(item.fileId) ?: item
            try {
                val ctrl = DesktopPdfDocumentController.openFile(
                    file = file,
                    documentIdOverride = "drive_${latestItem.fileId}",
                    titleOverride = latestItem.name,
                )
                if (seq != openDocumentSeq) {
                    ctrl.close()
                    return@launch
                }
                activateController(
                    newController = ctrl,
                    driveFileId = latestItem.fileId,
                    driveCanEdit = latestItem.canEdit,
                    driveHasPendingSync = latestItem.hasPendingSync,
                    programEntryId = programEntryId,
                )
                activeScreen = DesktopAppScreen.VIEWER
                if (!latestItem.canEdit) {
                    tryRestoreAnnotationBackup(latestItem.fileId, isEditable = false)
                } else if (latestItem.hasPendingSync) {
                    syncDriveFileNow(latestItem.fileId, interactive = false)
                } else {
                    tryRestoreAnnotationBackup(latestItem.fileId, isEditable = true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                if (err is IOException) {
                    withContext(Dispatchers.IO) {
                        if (file.exists()) file.delete()
                        driveDao.updateLocalCache(latestItem.fileId, null, null, 0L)
                    }
                }
                if (seq == openDocumentSeq) {
                    setLibraryError(err.message ?: "PDF dañado; vuelve a pulsar para re-descargar.")
                }
            }
        }
    }

    private fun tryRestoreAnnotationBackup(fileId: String, isEditable: Boolean) {
        scope.launch {
            val auth = driveAuth.authorizeSilently() as? DesktopAuthOutcome.Authorized ?: return@launch
            val restored = driveSyncEngine.restoreAnnotationBackupIfNeeded(auth.accessToken, fileId)
            if (restored && viewerState.driveFileId == fileId) {
                if (isEditable) {
                    reloadCurrentDrivePdfBase(fileId)
                }
                val allStrokes = strokeStore.loadAllPages("drive_$fileId")
                val allSymbols = strokeStore.loadAllPageSymbols("drive_$fileId")
                if (viewerState.driveFileId == fileId && (allStrokes.isNotEmpty() || allSymbols.isNotEmpty())) {
                    strokesByPage = strokesByPage + allStrokes
                    viewerState = viewerState.copy(
                        symbolsByPage = viewerState.symbolsByPage + allSymbols,
                        driveSyncStatus = DriveSyncStatus.SYNCED,
                        driveSyncMessage = if (isEditable) "Anotaciones sincronizadas" else "Anotaciones privadas restauradas",
                    )
                }
            }
        }
    }

    private suspend fun reloadCurrentDrivePdfBase(fileId: String) {
        val baseFile = driveRepository.localCacheFile(fileId)
        if (!baseFile.exists() || baseFile.length() == 0L || viewerState.driveFileId != fileId) return
        val reopened = runCatching {
            DesktopPdfDocumentController.openFile(
                file = baseFile,
                documentIdOverride = "drive_$fileId",
                titleOverride = viewerState.title,
            )
        }.getOrNull() ?: return
        if (viewerState.driveFileId != fileId) {
            reopened.close()
            return
        }
        cancelPageLoadJobs()
        pdfController?.close()
        pdfController = reopened
        val clamped = viewerState.pageIndex.coerceIn(0, (reopened.pageCount - 1).coerceAtLeast(0))
        renderedPages = emptyMap()
        viewerState = viewerState.copy(
            pageIndex = clamped,
            halfTurnStep = 0,
            pageCount = reopened.pageCount,
            pageDimensions = reopened.pageDimensions,
        )
        preloadAroundCurrentPage()
    }

    private fun activateController(
        newController: DesktopPdfDocumentController,
        driveFileId: String?,
        driveCanEdit: Boolean?,
        driveHasPendingSync: Boolean,
        programEntryId: String?,
    ) {
        flushPendingRecognitionNow()
        cancelPageLoadJobs()
        history.clear()
        pdfController?.close()
        pdfController = newController

        val prog = if (programEntryId != null) activeProgram else null
        renderedPages = emptyMap()
        strokesByPage = emptyMap()
        viewerState = viewerState.copy(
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
            symbolsByPage = emptyMap(),
            canUndo = false,
            canRedo = false,
            cropFitted = false,
            cropCommandSeq = viewerState.cropCommandSeq + 1,
            cropCommandValue = false,
            errorMessage = null,
        )
        preloadAroundCurrentPage()
    }

    private fun preloadAroundCurrentPage() {
        val doc = pdfController ?: return
        SpreadNavigation.pagesToPreload(
            pageIndex = viewerState.pageIndex,
            halfTurnStep = if (viewerState.readingMode == ReadingMode.SINGLE_PAGE) viewerState.halfTurnStep else 0,
            columns = viewerState.effectivePagesPerView,
            pageCount = doc.pageCount,
        ).forEach(::ensurePageLoaded)
    }

    fun returnToLibrary() {
        flushPendingRecognitionNow()
        viewerState.driveFileId?.let { syncScheduler.scheduleUpload(delayMs = 500L) }
        activeScreen = DesktopAppScreen.LIBRARY
    }

    fun stepSinglePage(delta: Int) {
        val doc = pdfController ?: return
        val next = SpreadNavigation.step(
            currentPageIndex = viewerState.pageIndex,
            currentHalfTurnStep = viewerState.halfTurnStep,
            delta = delta,
            columns = viewerState.effectivePagesPerView,
            pageCount = doc.pageCount,
            halfPageTurnEnabled = viewerState.readingMode == ReadingMode.SINGLE_PAGE && viewerState.halfPageTurnEnabled,
        )
        if (next.pageIndex == viewerState.pageIndex && next.halfTurnStep == viewerState.halfTurnStep) return
        viewerState = viewerState.copy(pageIndex = next.pageIndex, halfTurnStep = next.halfTurnStep)
        preloadAroundCurrentPage()
    }

    fun goToPage(target: Int) {
        val doc = pdfController ?: return
        val clamped = target.coerceIn(0, (doc.pageCount - 1).coerceAtLeast(0))
        if (clamped == viewerState.pageIndex && viewerState.halfTurnStep == 0 && renderedPages[clamped] != null) return
        viewerState = viewerState.copy(pageIndex = clamped, halfTurnStep = 0)
        preloadAroundCurrentPage()
    }

    fun onVisiblePageChanged(visibleIdx: Int) {
        if (viewerState.pageIndex != visibleIdx) {
            viewerState = viewerState.copy(pageIndex = visibleIdx)
            preloadAroundCurrentPage()
        }
    }

    fun ensurePageLoaded(pageIndex: Int) {
        val doc = pdfController ?: return
        if (pageIndex !in 0 until doc.pageCount) return
        val hasBitmap = renderedPages.containsKey(pageIndex)
        val hasStrokes = strokesByPage.containsKey(pageIndex)
        val hasSymbols = viewerState.symbolsByPage.containsKey(pageIndex)
        if (hasBitmap && hasStrokes && hasSymbols) return
        val docId = doc.documentId
        val flightKey = "$docId:$pageIndex"
        if (!inFlightPages.add(flightKey)) return

        val job = scope.launch {
            try {
                val rendered = if (hasBitmap) renderedPages[pageIndex] else doc.renderPage(pageIndex, RENDER_WIDTH_PX)
                val strokes = if (hasStrokes) strokesByPage[pageIndex].orEmpty() else strokeStore.loadPage(docId, pageIndex)
                val symbols = if (hasSymbols) viewerState.symbolsByPage[pageIndex].orEmpty() else strokeStore.loadPageSymbols(docId, pageIndex)

                if (pdfController !== doc) return@launch

                if (rendered != null) {
                    renderedPages = prunePageCache(renderedPages + (pageIndex to rendered), viewerState.pageIndex)
                }
                if (!strokesByPage.containsKey(pageIndex)) {
                    strokesByPage = strokesByPage + (pageIndex to strokes)
                }
                if (!viewerState.symbolsByPage.containsKey(pageIndex)) {
                    viewerState = viewerState.copy(symbolsByPage = viewerState.symbolsByPage + (pageIndex to symbols))
                }
            } finally {
                inFlightPages.remove(flightKey)
            }
        }
        pageLoadJobs.add(job)
        job.invokeOnCompletion { pageLoadJobs.remove(job) }
    }

    private fun prunePageCache(
        pages: Map<Int, DesktopRenderedPage>,
        centerPage: Int,
    ): Map<Int, DesktopRenderedPage> {
        val cap = maxOf(MAX_RESIDENT_PAGES, viewerState.effectivePagesPerView * 6)
        if (pages.size <= cap) return pages
        return pages.entries
            .sortedBy { abs(it.key - centerPage) }
            .take(cap)
            .associate { it.key to it.value }
    }

    fun commitAnnotations(
        pageIndex: Int,
        newStrokes: List<ArcoStroke>,
        newSymbols: List<MusicSymbolAnnotation>,
        newlyAddedStrokes: List<ArcoStroke>,
    ) {
        val prev = DesktopPageAnnotations(
            strokes = strokesByPage[pageIndex].orEmpty(),
            symbols = viewerState.symbolsByPage[pageIndex].orEmpty(),
        )
        val next = DesktopPageAnnotations(strokes = newStrokes, symbols = newSymbols)
        history.record(pageIndex, prev, next)
        strokesByPage = strokesByPage + (pageIndex to newStrokes)
        viewerState = viewerState.copy(
            symbolsByPage = viewerState.symbolsByPage + (pageIndex to newSymbols),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(pageIndex, newStrokes, newSymbols)

        if (viewerState.autoRecognizeEnabled &&
            viewerState.toolState.tool == InkTool.PEN &&
            newlyAddedStrokes.isNotEmpty() &&
            viewerState.enabledSymbolCategories.isNotEmpty()
        ) {
            enqueueStrokesForRecognition(pageIndex, newlyAddedStrokes)
        }
    }

    private fun enqueueStrokesForRecognition(pageIndex: Int, newlyAddedStrokes: List<ArcoStroke>) {
        val docId = pdfController?.documentId ?: return
        val newPolylines = newlyAddedStrokes.map { it.toPolyline() }.filter { it.isNotEmpty() }
        val newBounds = StrokeGrouping.computeBounds(newPolylines) ?: return
        val strokeColor = newlyAddedStrokes.last().colorArgb
        val strokeWidth = newlyAddedStrokes.last().size

        val existing = pendingRecogGroup
        if (existing != null &&
            existing.documentId == docId &&
            existing.pageIndex == pageIndex &&
            existing.colorArgb == strokeColor &&
            existing.strokes.size + newlyAddedStrokes.size <= 5 &&
            StrokeGrouping.isSpatiallyClose(existing.bounds, newBounds)
        ) {
            val merged = existing.strokes + newlyAddedStrokes
            val mergedBounds = StrokeGrouping.computeBounds(merged.map { it.toPolyline() }) ?: newBounds
            pendingRecogGroup = existing.copy(strokes = merged, bounds = mergedBounds)
        } else {
            if (existing != null) {
                recogTimerJob?.cancel()
                pendingRecogGroup = null
                runRecognitionForGroup(existing)
            }
            pendingRecogGroup = DesktopPendingRecogGroup(
                documentId = docId,
                pageIndex = pageIndex,
                strokes = newlyAddedStrokes,
                bounds = newBounds,
                colorArgb = strokeColor,
                strokeWidth = strokeWidth,
            )
        }

        recogTimerJob?.cancel()
        recogTimerJob = scope.launch {
            delay(SYMBOL_GROUP_TIMEOUT_MS)
            val group = pendingRecogGroup ?: return@launch
            pendingRecogGroup = null
            runRecognitionForGroup(group)
        }
    }

    private fun flushPendingRecognitionNow() {
        recogTimerJob?.cancel()
        recogTimerJob = null
        val group = pendingRecogGroup ?: return
        pendingRecogGroup = null
        runRecognitionForGroup(group)
    }

    private fun cancelPendingRecognition() {
        recogTimerJob?.cancel()
        recogTimerJob = null
        pendingRecogGroup = null
    }

    private fun runRecognitionForGroup(group: DesktopPendingRecogGroup) {
        val categories = viewerState.enabledSymbolCategories
        if (categories.isEmpty()) return
        scope.launch {
            val outcome = symbolRecognizer.recognize(
                strokes = group.strokes,
                enabledCategories = categories,
                colorArgb = group.colorArgb,
                strokeWidth = group.strokeWidth,
            ) ?: return@launch

            if (pdfController?.documentId != group.documentId) return@launch
            val currentStrokes = strokesByPage[group.pageIndex].orEmpty()
            val allStillPresent = group.strokes.all { target -> currentStrokes.any { it === target } }
            if (!allStillPresent) return@launch

            val remainingStrokes = currentStrokes.filterNot { candidate ->
                group.strokes.any { it === candidate }
            }
            val updatedSymbols = viewerState.symbolsByPage[group.pageIndex].orEmpty() + outcome.symbol
            commitAnnotations(
                pageIndex = group.pageIndex,
                newStrokes = remainingStrokes,
                newSymbols = updatedSymbols,
                newlyAddedStrokes = emptyList(),
            )
        }
    }

    fun applyUndo() {
        cancelPendingRecognition()
        val edit = history.undo() ?: return
        strokesByPage = strokesByPage + (edit.pageIndex to edit.before.strokes)
        viewerState = viewerState.copy(
            symbolsByPage = viewerState.symbolsByPage + (edit.pageIndex to edit.before.symbols),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(edit.pageIndex, edit.before.strokes, edit.before.symbols)
    }

    fun applyRedo() {
        cancelPendingRecognition()
        val edit = history.redo() ?: return
        strokesByPage = strokesByPage + (edit.pageIndex to edit.after.strokes)
        viewerState = viewerState.copy(
            symbolsByPage = viewerState.symbolsByPage + (edit.pageIndex to edit.after.symbols),
            canUndo = history.canUndo,
            canRedo = history.canRedo,
        )
        persistPage(edit.pageIndex, edit.after.strokes, edit.after.symbols)
    }

    fun clearCurrentPage() {
        cancelPendingRecognition()
        val pagesToClear = currentVisiblePageIndices().filter { page ->
            strokesByPage[page].orEmpty().isNotEmpty() ||
                viewerState.symbolsByPage[page].orEmpty().isNotEmpty()
        }
        if (pagesToClear.isEmpty()) return
        pagesToClear.forEach { page ->
            commitAnnotations(page, emptyList(), emptyList(), emptyList())
        }
    }

    private fun persistPage(
        pageIndex: Int,
        strokes: List<ArcoStroke>,
        symbols: List<MusicSymbolAnnotation>,
    ) {
        val doc = pdfController ?: return
        val docId = doc.documentId
        val driveFileId = if (docId.startsWith("drive_")) docId.removePrefix("drive_") else null
        if (driveFileId != null) {
            DriveSyncEngine.notifyLocalEdit(driveFileId)
            if (viewerState.driveFileId == driveFileId) {
                viewerState = viewerState.copy(driveSyncStatus = DriveSyncStatus.PENDING, driveSyncMessage = null)
            }
        }

        val jobKey = "$docId:$pageIndex"
        val prevSave = saveJobs[jobKey]
        val mutex = saveMutexes.computeIfAbsent(jobKey) { Mutex() }
        // Launch on Dispatchers.IO so close() joining from the Swing EDT never deadlocks.
        val job = scope.launch(Dispatchers.IO) {
            prevSave?.join()
            mutex.withLock {
                strokeStore.savePage(docId, pageIndex, strokes)
                strokeStore.savePageSymbols(docId, pageIndex, symbols)
                if (driveFileId != null) {
                    driveDao.markPendingSync(driveFileId, pending = true, error = null)
                    syncScheduler.scheduleUpload()
                }
            }
        }
        saveJobs[jobKey] = job
        job.invokeOnCompletion { saveJobs.remove(jobKey, job) }
    }

    private suspend fun awaitPendingSavesForDriveFile(fileId: String) {
        val prefix = "drive_${fileId}:"
        saveJobs.entries
            .filter { it.key.startsWith(prefix) }
            .map { it.value }
            .forEach { it.join() }
    }

    fun syncDriveFileNow(fileId: String, interactive: Boolean) {
        scope.launch {
            if (viewerState.driveFileId == fileId) {
                viewerState = viewerState.copy(driveSyncStatus = DriveSyncStatus.SYNCING, driveSyncMessage = null)
            }
            val outcome = if (interactive) driveAuth.authorizeInteractive() else driveAuth.authorizeSilently()
            when (outcome) {
                is DesktopAuthOutcome.Authorized -> {
                    libraryState = libraryState.copy(isDriveConnected = true)
                    awaitPendingSavesForDriveFile(fileId)
                    val res = driveSyncEngine.syncItem(outcome.accessToken, fileId)
                    handleBackgroundSyncResult(fileId, res)
                }
                is DesktopAuthOutcome.NeedsClientConfig -> {
                    if (interactive) {
                        pendingDriveAction = { token ->
                            awaitPendingSavesForDriveFile(fileId)
                            val res = driveSyncEngine.syncItem(token, fileId)
                            handleBackgroundSyncResult(fileId, res)
                        }
                        oauthConfigDialogOpen = true
                    }
                }
                is DesktopAuthOutcome.Failed -> {
                    if (viewerState.driveFileId == fileId) {
                        viewerState = viewerState.copy(
                            driveSyncStatus = DriveSyncStatus.ERROR,
                            driveSyncMessage = outcome.message,
                        )
                    }
                }
            }
        }
    }

    private fun handleBackgroundSyncResult(fileId: String, result: SyncItemResult) {
        if (viewerState.driveFileId != fileId) return
        when (result) {
            is SyncItemResult.SyncedPdf,
            is SyncItemResult.ConflictMergedPdf,
            is SyncItemResult.SyncedReadOnlyBackup,
            -> {
                if (result is SyncItemResult.ConflictMergedPdf) {
                    scope.launch { reloadCurrentDrivePdfBase(fileId) }
                }
                val syncedMessage = when (result) {
                    is SyncItemResult.SyncedPdf -> "Sincronizado en Google Drive"
                    is SyncItemResult.ConflictMergedPdf -> "Fusionado con cambios recientes"
                    is SyncItemResult.SyncedReadOnlyBackup -> "Copia privada guardada en Drive"
                }
                scope.launch {
                    val stillPending = saveJobs.keys.any { it.startsWith("drive_${fileId}:") } ||
                        driveDao.getItem(fileId)?.hasPendingSync == true
                    if (viewerState.driveFileId != fileId) return@launch
                    viewerState = if (stillPending) {
                        viewerState.copy(driveSyncStatus = DriveSyncStatus.PENDING, driveSyncMessage = null)
                    } else {
                        viewerState.copy(driveSyncStatus = DriveSyncStatus.SYNCED, driveSyncMessage = syncedMessage)
                    }
                }
            }
            is SyncItemResult.Skipped -> Unit
            is SyncItemResult.Failed -> {
                viewerState = viewerState.copy(
                    driveSyncStatus = if (result.isTransientNetwork) DriveSyncStatus.PENDING else DriveSyncStatus.ERROR,
                    driveSyncMessage = result.message,
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // Viewer UI & Settings toggles
    // -------------------------------------------------------------------------

    fun toggleToolbar() {
        viewerState = viewerState.copy(toolbarVisible = !viewerState.toolbarVisible)
    }

    fun toggleAutoCrop() {
        val next = !viewerState.cropFitted
        viewerState = viewerState.copy(
            cropFitted = next,
            cropCommandSeq = viewerState.cropCommandSeq + 1,
            cropCommandValue = next,
        )
    }

    fun onManualViewportAdjusted() {
        if (viewerState.cropFitted) {
            viewerState = viewerState.copy(cropFitted = false)
        }
    }

    fun setSettingsOpen(open: Boolean) {
        viewerState = viewerState.copy(settingsOpen = open)
    }

    fun setReadingMode(mode: ReadingMode) {
        viewerState = viewerState.copy(readingMode = mode, halfTurnStep = 0)
        savePrefs()
    }

    fun setPagesPerView(mode: PagesPerView) {
        viewerState = viewerState.copy(pagesPerView = mode, halfTurnStep = 0)
        savePrefs()
    }

    fun setEffectivePagesPerView(columns: Int) {
        val safeCols = columns.coerceAtLeast(1)
        if (viewerState.effectivePagesPerView != safeCols) {
            viewerState = viewerState.copy(effectivePagesPerView = safeCols, halfTurnStep = 0)
            preloadAroundCurrentPage()
        }
    }

    fun setHalfPageTurnEnabled(enabled: Boolean) {
        viewerState = viewerState.copy(halfPageTurnEnabled = enabled, halfTurnStep = 0)
        savePrefs()
    }

    fun toggleAutoRecognize() {
        val next = !viewerState.autoRecognizeEnabled
        if (!next) {
            cancelPendingRecognition()
        }
        viewerState = viewerState.copy(
            autoRecognizeEnabled = next,
            toolState = if (next) {
                viewerState.toolState.withTool(InkTool.PEN).copy(allowFingerDrawing = true)
            } else {
                viewerState.toolState
            },
        )
        savePrefs()
    }

    fun toggleSymbolCategory(category: SymbolCategory) {
        val updated = viewerState.enabledSymbolCategories.toMutableSet().apply {
            if (!add(category)) remove(category)
        }
        viewerState = viewerState.copy(enabledSymbolCategories = updated)
        savePrefs()
    }

    fun updateToolState(next: InkToolState) {
        val prev = viewerState.toolState
        // Any toolbar tool/color/size click keeps allowFingerDrawing unchanged; enable mouse drawing on Desktop.
        val resolved = if (next.allowFingerDrawing == prev.allowFingerDrawing) {
            next.copy(allowFingerDrawing = true)
        } else {
            next
        }
        viewerState = viewerState.copy(toolState = resolved)
    }

    fun dismissLibraryMessage() {
        libraryState = libraryState.copy(statusMessage = null, isErrorStatus = false)
    }

    private fun showLibraryInfo(message: String) {
        libraryState = libraryState.copy(statusMessage = message, isErrorStatus = false)
    }

    private fun setLibraryError(message: String) {
        libraryState = libraryState.copy(statusMessage = message, isErrorStatus = true)
    }

    private fun cancelPageLoadJobs() {
        pageLoadJobs.toList().forEach { it.cancel() }
        pageLoadJobs.clear()
        inFlightPages.clear()
    }

    private fun cleanPdfTitle(raw: String): String =
        raw.removeSuffix(".pdf").removeSuffix(".PDF")

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelPendingRecognition()
        syncScheduler.stop()
        // Wait briefly for in-flight IO writes before tearing down; bounded so exit never hangs.
        try {
            runBlocking {
                withTimeoutOrNull(3_000L) {
                    saveJobs.values.toList().forEach { it.join() }
                    prefsSaveJob?.join()
                }
            }
        } catch (_: Throwable) {
        }
        cancelPageLoadJobs()
        openDocumentJob?.cancel()
        folderItemsJob?.cancel()
        pdfController?.close()
        symbolRecognizer.close()
        database.close()
        scope.cancel()
    }

    companion object {
        private const val RENDER_WIDTH_PX = 1600
        private const val MAX_RESIDENT_PAGES = 14
        private const val SYMBOL_GROUP_TIMEOUT_MS = 750L
    }
}
