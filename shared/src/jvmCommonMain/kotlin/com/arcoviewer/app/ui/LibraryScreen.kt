package com.arcoviewer.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Update
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.FavoriteFolderEntity
import com.arcoviewer.app.data.LocalFolderEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import com.arcoviewer.app.drive.OfflineStatus
import com.arcoviewer.app.drive.SyncProgress
import com.arcoviewer.app.storage.LocalBrowserItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface FolderCrumb {
    val name: String
    val folderKey: String

    data class Drive(
        val folderId: String,
        val rootFolderId: String,
        override val name: String,
        val resourceKey: String? = null,
    ) : FolderCrumb {
        override val folderKey: String get() = "drive_$folderId"
    }

    data class Local(
        val treeUri: String,
        val documentId: String,
        override val name: String,
    ) : FolderCrumb {
        override val folderKey: String get() = "local_${treeUri}|$documentId"
    }
}

data class LibraryUiState(
    val isDriveConnected: Boolean = false,
    val favoriteFolders: List<FavoriteFolderEntity> = emptyList(),
    val pinnedDriveFolders: List<PinnedFolderEntity> = emptyList(),
    val localFolders: List<LocalFolderEntity> = emptyList(),
    val folderStack: List<FolderCrumb> = emptyList(),
    val currentDriveItems: List<DriveItemEntity> = emptyList(),
    val currentLocalItems: List<LocalBrowserItem> = emptyList(),
    val currentProgramEntries: List<ProgramScoreEntry> = emptyList(),
    val isLoading: Boolean = false,
    val syncProgress: SyncProgress? = null,
    val openingFileId: String? = null,
    val statusMessage: String? = null,
    val isErrorStatus: Boolean = false,
    /** Scores with annotations that only exist on this device. */
    val pendingUploads: List<DriveItemEntity> = emptyList(),
) {
    val currentFolder: FolderCrumb? get() = folderStack.lastOrNull()
    val isAtRoot: Boolean get() = folderStack.isEmpty()
    val favoriteKeys: Set<String> get() = favoriteFolders.mapTo(HashSet()) { it.key }
}

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    onConnectDrive: () -> Unit,
    onPinDriveUrl: (String) -> Unit,
    onAddLocalFolder: () -> Unit,
    onOpenLocalPdf: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenFavoriteFolder: (FavoriteFolderEntity) -> Unit,
    onSyncFavoriteFolder: (FavoriteFolderEntity) -> Unit,
    onRemoveFavoriteFolder: (FavoriteFolderEntity) -> Unit,
    onOpenDriveFolder: (PinnedFolderEntity) -> Unit,
    onTogglePinnedDriveFolderFavorite: (PinnedFolderEntity) -> Unit,
    onSyncDriveFolder: (PinnedFolderEntity) -> Unit,
    onRemoveDriveFolder: (PinnedFolderEntity) -> Unit,
    onOpenLocalFolder: (LocalFolderEntity) -> Unit,
    onToggleRootLocalFolderFavorite: (LocalFolderEntity) -> Unit,
    onRemoveLocalFolder: (LocalFolderEntity) -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUpFolder: () -> Unit,
    onRefreshCurrentFolder: () -> Unit,
    onSyncCurrentFolder: () -> Unit,
    onOpenDriveItem: (DriveItemEntity) -> Unit,
    onToggleDriveFolderFavorite: (DriveItemEntity) -> Unit,
    onSyncDriveSubfolder: (DriveItemEntity) -> Unit,
    onOpenLocalItem: (LocalBrowserItem) -> Unit,
    onToggleLocalFolderFavorite: (LocalBrowserItem) -> Unit,
    onCommitCurrentFolderOrder: (List<String>) -> Unit,
    onSelectProgramScoreFromLibrary: (ProgramScoreEntry) -> Unit,
    onDismissMessage: () -> Unit,
    onUploadPending: () -> Unit,
) {
    var addUrlDialogOpen by remember { mutableStateOf(false) }
    var orderPopupOpen by remember { mutableStateOf(false) }
    var pendingDeleteDriveFolder by remember { mutableStateOf<PinnedFolderEntity?>(null) }
    var pendingDeleteLocalFolder by remember { mutableStateOf<LocalFolderEntity?>(null) }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF141416)),
    ) {
        val isCompact = maxWidth < 600.dp
        val safeBarInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        Column(modifier = Modifier.fillMaxSize()) {
        LibraryTopBar(
            title = state.currentFolder?.name ?: "ArcoViewer",
            showBack = !state.isAtRoot,
            isDriveConnected = state.isDriveConnected,
            isCompact = isCompact,
            onBack = onNavigateUpFolder,
            onConnectDrive = onConnectDrive,
            onAddDriveUrl = { addUrlDialogOpen = true },
            onAddLocalFolder = onAddLocalFolder,
            onOpenSinglePdf = onOpenLocalPdf,
            onOpenSettings = onOpenSettings,
        )

        if (!state.isAtRoot) {
            val isDrive = state.currentFolder is FolderCrumb.Drive
            FolderActionStrip(
                breadcrumbs = state.folderStack,
                showDriveActions = isDrive,
                canReorderScores = state.currentProgramEntries.size > 1,
                isBusy = state.isLoading || state.syncProgress != null,
                isCompact = isCompact,
                onNavigateRoot = { onNavigateBreadcrumb(-1) },
                onNavigateCrumb = onNavigateBreadcrumb,
                onOpenOrderPopup = { orderPopupOpen = true },
                onRefresh = onRefreshCurrentFolder,
                onSyncOffline = onSyncCurrentFolder,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .windowInsetsPadding(safeBarInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
        ) {
        state.syncProgress?.let { progress ->
            SyncProgressBanner(progress)
        }

        if (state.isLoading && state.syncProgress == null) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFFF59E0B),
                trackColor = Color(0xFF27272A),
            )
        }

        state.statusMessage?.let { msg ->
            StatusBanner(
                message = msg,
                isError = state.isErrorStatus,
                onDismiss = onDismissMessage,
            )
        }

        if (state.pendingUploads.isNotEmpty() && state.syncProgress == null) {
            PendingUploadsBanner(state.pendingUploads, onUploadPending)
        }

        when (val folder = state.currentFolder) {
            null -> LibraryHomeContent(
                favorites = state.favoriteFolders,
                favoriteKeys = state.favoriteKeys,
                driveFolders = state.pinnedDriveFolders,
                localFolders = state.localFolders,
                isDriveConnected = state.isDriveConnected,
                isSyncing = state.syncProgress != null,
                isCompact = isCompact,
                onConnectDrive = onConnectDrive,
                onAddDriveUrl = { addUrlDialogOpen = true },
                onAddLocalFolder = onAddLocalFolder,
                onOpenFavoriteFolder = onOpenFavoriteFolder,
                onSyncFavoriteFolder = onSyncFavoriteFolder,
                onRemoveFavoriteFolder = onRemoveFavoriteFolder,
                onOpenDriveFolder = onOpenDriveFolder,
                onToggleDriveFolderFavorite = onTogglePinnedDriveFolderFavorite,
                onSyncDriveFolder = onSyncDriveFolder,
                onRemoveDriveFolder = { pendingDeleteDriveFolder = it },
                onOpenLocalFolder = onOpenLocalFolder,
                onToggleLocalFolderFavorite = onToggleRootLocalFolderFavorite,
                onRemoveLocalFolder = { pendingDeleteLocalFolder = it },
            )

            is FolderCrumb.Drive -> DriveFolderItemsContent(
                items = state.currentDriveItems,
                favoriteKeys = state.favoriteKeys,
                openingFileId = state.openingFileId,
                isSyncing = state.syncProgress != null,
                onOpenItem = onOpenDriveItem,
                onToggleFavorite = onToggleDriveFolderFavorite,
                onSyncFolder = onSyncDriveSubfolder,
            )

            is FolderCrumb.Local -> LocalFolderItemsContent(
                treeUri = folder.treeUri,
                items = state.currentLocalItems,
                favoriteKeys = state.favoriteKeys,
                onOpenItem = onOpenLocalItem,
                onToggleFavorite = onToggleLocalFolderFavorite,
            )
        }
        }
    }

    if (addUrlDialogOpen) {
        AddDriveUrlDialog(
            onConfirm = { url ->
                addUrlDialogOpen = false
                onPinDriveUrl(url)
            },
            onDismiss = { addUrlDialogOpen = false },
        )
    }

    val orderFolder = state.currentFolder
    if (orderPopupOpen && orderFolder != null && state.currentProgramEntries.isNotEmpty()) {
        ProgramOrderPopup(
            folderName = orderFolder.name,
            entries = state.currentProgramEntries,
            activeScoreId = null,
            onSelectScore = { entry ->
                orderPopupOpen = false
                onSelectProgramScoreFromLibrary(entry)
            },
            onCommitOrder = onCommitCurrentFolderOrder,
            onDismiss = { orderPopupOpen = false },
        )
    }

    pendingDeleteDriveFolder?.let { folder ->
        ConfirmRemoveFolderDialog(
            folderName = folder.name,
            detail = "Se borrará la caché descargada de esta carpeta. Los archivos en Google Drive no se modifican.",
            onConfirm = {
                pendingDeleteDriveFolder = null
                onRemoveDriveFolder(folder)
            },
            onDismiss = { pendingDeleteDriveFolder = null },
        )
    }

    pendingDeleteLocalFolder?.let { folder ->
        ConfirmRemoveFolderDialog(
            folderName = folder.name,
            detail = "Solo se quitará de la biblioteca. Los archivos del dispositivo no se borran.",
            onConfirm = {
                pendingDeleteLocalFolder = null
                onRemoveLocalFolder(folder)
            },
            onDismiss = { pendingDeleteLocalFolder = null },
        )
    }
    }
}

@Composable
private fun LibraryTopBar(
    title: String,
    showBack: Boolean,
    isDriveConnected: Boolean,
    isCompact: Boolean,
    onBack: () -> Unit,
    onConnectDrive: () -> Unit,
    onAddDriveUrl: () -> Unit,
    onAddLocalFolder: () -> Unit,
    onOpenSinglePdf: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var addMenuExpanded by remember { mutableStateOf(false) }

    Surface(color = Color(0xFF18181B), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.systemBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .padding(horizontal = if (isCompact) 10.dp else 14.dp, vertical = if (isCompact) 10.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 6.dp else 10.dp),
        ) {
            if (showBack) {
                IconButton(onClick = onBack, modifier = Modifier.size(if (isCompact) 40.dp else 44.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Subir carpeta",
                        tint = Color(0xFFF4F4F5),
                        modifier = Modifier.size(if (isCompact) 22.dp else 26.dp),
                    )
                }
            }
            Text(
                text = title,
                color = Color(0xFFF4F4F5),
                style = if (isCompact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = if (isDriveConnected) Color(0x2222C55E) else Color(0x33F59E0B),
            ) {
                Row(
                    modifier = Modifier
                        .clickable(onClick = onConnectDrive)
                        .padding(horizontal = if (isCompact) 10.dp else 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = if (isDriveConnected) Icons.Default.CloudDone else Icons.Default.Cloud,
                        contentDescription = if (isDriveConnected) "Google Drive conectado" else "Conectar Google Drive",
                        tint = if (isDriveConnected) Color(0xFF4ADE80) else Color(0xFFF59E0B),
                        modifier = Modifier.size(20.dp),
                    )
                    if (!isCompact) {
                        Text(
                            text = if (isDriveConnected) "Drive" else "Conectar",
                            color = if (isDriveConnected) Color(0xFF4ADE80) else Color(0xFFF59E0B),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            Box {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF27272A),
                ) {
                    Row(
                        modifier = Modifier
                            .clickable { addMenuExpanded = true }
                            .padding(horizontal = if (isCompact) 10.dp else 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Añadir",
                            tint = Color(0xFFF4F4F5),
                            modifier = Modifier.size(if (isCompact) 20.dp else 22.dp),
                        )
                        if (!isCompact) {
                            Text("Añadir", color = Color(0xFFF4F4F5), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                DropdownMenu(
                    expanded = addMenuExpanded,
                    onDismissRequest = { addMenuExpanded = false },
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    DropdownMenuItem(
                        text = { Text("Carpeta de Google Drive") },
                        leadingIcon = { Icon(Icons.Default.AddLink, contentDescription = null) },
                        onClick = {
                            addMenuExpanded = false
                            onAddDriveUrl()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Carpeta local") },
                        leadingIcon = { Icon(Icons.Default.CreateNewFolder, contentDescription = null) },
                        onClick = {
                            addMenuExpanded = false
                            onAddLocalFolder()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Archivo PDF") },
                        leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                        onClick = {
                            addMenuExpanded = false
                            onOpenSinglePdf()
                        },
                    )
                }
            }

            IconButton(onClick = onOpenSettings, modifier = Modifier.size(if (isCompact) 40.dp else 44.dp)) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = "Ajustes",
                    tint = Color(0xFFE4E4E7),
                    modifier = Modifier.size(if (isCompact) 22.dp else 26.dp),
                )
            }
        }
    }
}

@Composable
private fun FolderActionStrip(
    breadcrumbs: List<FolderCrumb>,
    showDriveActions: Boolean,
    canReorderScores: Boolean,
    isBusy: Boolean,
    isCompact: Boolean,
    onNavigateRoot: () -> Unit,
    onNavigateCrumb: (Int) -> Unit,
    onOpenOrderPopup: () -> Unit,
    onRefresh: () -> Unit,
    onSyncOffline: () -> Unit,
) {
    Surface(color = Color(0xFF1C1C20), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.systemBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Horizontal),
                )
                .padding(horizontal = if (isCompact) 10.dp else 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 6.dp else 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Biblioteca",
                    color = Color(0xFFA1A1AA),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onNavigateRoot)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
                breadcrumbs.forEachIndexed { idx, crumb ->
                    Icon(
                        imageVector = Icons.Default.ChevronRight,
                        contentDescription = null,
                        tint = Color(0xFF71717A),
                        modifier = Modifier.size(16.dp),
                    )
                    val isLast = idx == breadcrumbs.lastIndex
                    Text(
                        text = crumb.name,
                        color = if (isLast) Color(0xFFF4F4F5) else Color(0xFFA1A1AA),
                        fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(enabled = !isLast) { onNavigateCrumb(idx) }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            }
            if (canReorderScores) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF27272A),
                ) {
                    Row(
                        modifier = Modifier
                            .clickable(onClick = onOpenOrderPopup)
                            .padding(horizontal = if (isCompact) 10.dp else 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "Ordenar programa",
                            tint = Color(0xFFE4E4E7),
                            modifier = Modifier.size(20.dp),
                        )
                        if (!isCompact) {
                            Text(
                                text = "Orden",
                                color = Color(0xFFE4E4E7),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
            if (showDriveActions) {
                IconButton(onClick = onRefresh, enabled = !isBusy, modifier = Modifier.size(if (isCompact) 38.dp else 42.dp)) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refrescar carpeta",
                        tint = if (!isBusy) Color(0xFFE4E4E7) else Color(0xFF52525B),
                        modifier = Modifier.size(if (isCompact) 20.dp else 22.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = if (!isBusy) Color(0x33F59E0B) else Color(0xFF27272A),
                ) {
                    Row(
                        modifier = Modifier
                            .clickable(enabled = !isBusy, onClick = onSyncOffline)
                            .padding(horizontal = if (isCompact) 10.dp else 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = "Sincronizar offline",
                            tint = if (!isBusy) Color(0xFFF59E0B) else Color(0xFF71717A),
                            modifier = Modifier.size(20.dp),
                        )
                        if (!isCompact) {
                            Text(
                                text = "Offline",
                                color = if (!isBusy) Color(0xFFF59E0B) else Color(0xFF71717A),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun LibraryHomeContent(
    favorites: List<FavoriteFolderEntity>,
    favoriteKeys: Set<String>,
    driveFolders: List<PinnedFolderEntity>,
    localFolders: List<LocalFolderEntity>,
    isDriveConnected: Boolean,
    isSyncing: Boolean,
    isCompact: Boolean,
    onConnectDrive: () -> Unit,
    onAddDriveUrl: () -> Unit,
    onAddLocalFolder: () -> Unit,
    onOpenFavoriteFolder: (FavoriteFolderEntity) -> Unit,
    onSyncFavoriteFolder: (FavoriteFolderEntity) -> Unit,
    onRemoveFavoriteFolder: (FavoriteFolderEntity) -> Unit,
    onOpenDriveFolder: (PinnedFolderEntity) -> Unit,
    onToggleDriveFolderFavorite: (PinnedFolderEntity) -> Unit,
    onSyncDriveFolder: (PinnedFolderEntity) -> Unit,
    onRemoveDriveFolder: (PinnedFolderEntity) -> Unit,
    onOpenLocalFolder: (LocalFolderEntity) -> Unit,
    onToggleLocalFolderFavorite: (LocalFolderEntity) -> Unit,
    onRemoveLocalFolder: (LocalFolderEntity) -> Unit,
) {
    val hasContent = favorites.isNotEmpty() || driveFolders.isNotEmpty() || localFolders.isNotEmpty()

    if (!hasContent) {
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
                modifier = Modifier.size(56.dp),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Biblioteca",
                style = MaterialTheme.typography.titleLarge,
                color = Color(0xFFF4F4F5),
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Añade carpetas de Google Drive o locales para empezar.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFA1A1AA),
            )
            Spacer(Modifier.height(22.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!isDriveConnected) {
                    Button(onClick = onConnectDrive) {
                        Icon(Icons.Default.Cloud, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Conectar Drive")
                    }
                } else {
                    Button(onClick = onAddDriveUrl) {
                        Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Carpeta Drive")
                    }
                }
                OutlinedButton(onClick = onAddLocalFolder) {
                    Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Carpeta local")
                }
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(if (isCompact) 12.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (favorites.isNotEmpty()) {
            item(key = "hdr_fav") {
                SectionHeader("Carpetas favoritas")
            }
            items(favorites, key = { "fav_${it.key}" }) { fav ->
                var menuExpanded by remember(fav.key) { mutableStateOf(false) }
                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF232018),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onOpenFavoriteFolder(fav) },
                                    onLongClick = { menuExpanded = true },
                                )
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(26.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = fav.name,
                                    color = Color(0xFFF4F4F5),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val origin = if (fav.isDrive) "Drive" else "Local"
                                val subtitle = if (fav.parentName.isNotBlank()) {
                                    "${fav.parentName} · $origin"
                                } else {
                                    origin
                                }
                                Text(
                                    text = subtitle,
                                    color = Color(0xFFA1A1AA),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (fav.isDrive) {
                                IconButton(onClick = { onSyncFavoriteFolder(fav) }, enabled = !isSyncing) {
                                    Icon(
                                        imageVector = Icons.Default.CloudDownload,
                                        contentDescription = "Sincronizar offline",
                                        tint = if (!isSyncing) Color(0xFFF59E0B) else Color(0xFF52525B),
                                    )
                                }
                            }
                        }
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        if (fav.isDrive) {
                            DropdownMenuItem(
                                text = { Text("Sincronizar offline") },
                                leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null) },
                                enabled = !isSyncing,
                                onClick = {
                                    menuExpanded = false
                                    onSyncFavoriteFolder(fav)
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("Quitar de favoritas") },
                            leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onRemoveFavoriteFolder(fav)
                            },
                        )
                    }
                }
            }
        }

        if (driveFolders.isNotEmpty()) {
            item(key = "hdr_drive") {
                SectionHeader("Google Drive")
            }
            items(driveFolders, key = { "drive_${it.folderId}" }) { folder ->
                val isFav = favoriteKeys.contains(FavoriteFolderEntity.driveKey(folder.folderId))
                var menuExpanded by remember(folder.folderId) { mutableStateOf(false) }
                val actionSize = if (isCompact) 38.dp else 44.dp
                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF1F1F24),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onOpenDriveFolder(folder) },
                                    onLongClick = { menuExpanded = true },
                                )
                                .padding(
                                    horizontal = if (isCompact) 12.dp else 16.dp,
                                    vertical = 14.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Cloud,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(28.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folder.name,
                                    color = Color(0xFFF4F4F5),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val syncText = if (folder.lastSyncedAtMs > 0L) {
                                    "Sincronizada · ${formatTimestamp(folder.lastSyncedAtMs)}"
                                } else {
                                    "Sin sincronizar"
                                }
                                Text(
                                    text = syncText,
                                    color = Color(0xFFA1A1AA),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            IconButton(
                                onClick = { onToggleDriveFolderFavorite(folder) },
                                modifier = Modifier.size(actionSize),
                            ) {
                                Icon(
                                    imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                    contentDescription = if (isFav) "Quitar de favoritas" else "Añadir a favoritas",
                                    tint = if (isFav) Color(0xFFF59E0B) else Color(0xFFA1A1AA),
                                )
                            }
                            IconButton(
                                onClick = { onSyncDriveFolder(folder) },
                                enabled = !isSyncing,
                                modifier = Modifier.size(actionSize),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CloudDownload,
                                    contentDescription = "Sincronizar offline",
                                    tint = if (!isSyncing) Color(0xFFF59E0B) else Color(0xFF52525B),
                                )
                            }
                            IconButton(
                                onClick = { onRemoveDriveFolder(folder) },
                                enabled = !isSyncing,
                                modifier = Modifier.size(actionSize),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Quitar carpeta",
                                    tint = Color(0xFFA1A1AA),
                                )
                            }
                        }
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (isFav) "Quitar de favoritas" else "Añadir a favoritas") },
                            leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onToggleDriveFolderFavorite(folder)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Sincronizar offline") },
                            leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null) },
                            enabled = !isSyncing,
                            onClick = {
                                menuExpanded = false
                                onSyncDriveFolder(folder)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Quitar carpeta") },
                            leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null) },
                            enabled = !isSyncing,
                            onClick = {
                                menuExpanded = false
                                onRemoveDriveFolder(folder)
                            },
                        )
                    }
                }
            }
        }

        if (localFolders.isNotEmpty()) {
            item(key = "hdr_local") {
                SectionHeader("Carpetas locales")
            }
            items(localFolders, key = { "local_${it.treeUri}" }) { folder ->
                val isFav = favoriteKeys.contains(FavoriteFolderEntity.localRootKey(folder.treeUri))
                var menuExpanded by remember(folder.treeUri) { mutableStateOf(false) }
                val actionSize = if (isCompact) 38.dp else 44.dp
                Box(modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = Color(0xFF1F1F24),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { onOpenLocalFolder(folder) },
                                    onLongClick = { menuExpanded = true },
                                )
                                .padding(
                                    horizontal = if (isCompact) 12.dp else 16.dp,
                                    vertical = 14.dp,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (isCompact) 8.dp else 12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Smartphone,
                                contentDescription = null,
                                tint = Color(0xFF60A5FA),
                                modifier = Modifier.size(28.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = folder.name,
                                    color = Color(0xFFF4F4F5),
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "Local",
                                    color = Color(0xFFA1A1AA),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            IconButton(
                                onClick = { onToggleLocalFolderFavorite(folder) },
                                modifier = Modifier.size(actionSize),
                            ) {
                                Icon(
                                    imageVector = if (isFav) Icons.Default.Star else Icons.Default.StarBorder,
                                    contentDescription = if (isFav) "Quitar de favoritas" else "Añadir a favoritas",
                                    tint = if (isFav) Color(0xFFF59E0B) else Color(0xFFA1A1AA),
                                )
                            }
                            IconButton(
                                onClick = { onRemoveLocalFolder(folder) },
                                modifier = Modifier.size(actionSize),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Quitar carpeta local",
                                    tint = Color(0xFFA1A1AA),
                                )
                            }
                        }
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (isFav) "Quitar de favoritas" else "Añadir a favoritas") },
                            leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onToggleLocalFolderFavorite(folder)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Quitar carpeta local") },
                            leadingIcon = { Icon(Icons.Default.DeleteOutline, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onRemoveLocalFolder(folder)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        color = Color(0xFFA1A1AA),
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp, start = 4.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun DriveFolderItemsContent(
    items: List<DriveItemEntity>,
    favoriteKeys: Set<String>,
    openingFileId: String?,
    isSyncing: Boolean,
    onOpenItem: (DriveItemEntity) -> Unit,
    onToggleFavorite: (DriveItemEntity) -> Unit,
    onSyncFolder: (DriveItemEntity) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyFolderMessage()
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.fileId }) { item ->
            val isOpening = openingFileId == item.fileId
            val isFav = item.isFolder && favoriteKeys.contains(FavoriteFolderEntity.driveKey(item.fileId))
            var menuExpanded by remember(item.fileId) { mutableStateOf(false) }

            val rowModifier = if (item.isFolder) {
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        enabled = openingFileId == null,
                        onClick = { onOpenItem(item) },
                        onLongClick = { menuExpanded = true },
                    )
            } else {
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = openingFileId == null) { onOpenItem(item) }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF1F1F24),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = rowModifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = if (item.isFolder) Icons.Default.Folder else Icons.Default.Description,
                            contentDescription = null,
                            tint = if (item.isFolder) Color(0xFFF59E0B) else Color(0xFF60A5FA),
                            modifier = Modifier.size(26.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                color = Color(0xFFF4F4F5),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (item.isPdf) {
                                Spacer(Modifier.height(4.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    OfflineBadge(item.offlineStatus())
                                    if (item.hasPendingSync) {
                                        PendingSyncBadge()
                                    }
                                    PermissionBadge(canEdit = item.canEdit)
                                    if (item.sizeBytes > 0L) {
                                        Text(
                                            text = formatFileSize(item.sizeBytes),
                                            color = Color(0xFF71717A),
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                }
                            }
                        }
                        if (isOpening) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = Color(0xFFF59E0B),
                            )
                        } else if (item.isFolder) {
                            if (isFav) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = "Favorita",
                                    tint = Color(0xFFF59E0B),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color(0xFF71717A))
                        }
                    }
                }

                if (item.isFolder) {
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (isFav) "Quitar de favoritas" else "Añadir a favoritas") },
                            leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onToggleFavorite(item)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Sincronizar offline") },
                            leadingIcon = { Icon(Icons.Default.CloudDownload, contentDescription = null) },
                            enabled = !isSyncing,
                            onClick = {
                                menuExpanded = false
                                onSyncFolder(item)
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalFolderItemsContent(
    treeUri: String,
    items: List<LocalBrowserItem>,
    favoriteKeys: Set<String>,
    onOpenItem: (LocalBrowserItem) -> Unit,
    onToggleFavorite: (LocalBrowserItem) -> Unit,
) {
    if (items.isEmpty()) {
        EmptyFolderMessage()
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.documentId }) { item ->
            val isFav = item.isFolder && favoriteKeys.contains(FavoriteFolderEntity.localKey(treeUri, item.documentId))
            var menuExpanded by remember(item.documentId) { mutableStateOf(false) }

            val rowModifier = if (item.isFolder) {
                Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = { onOpenItem(item) },
                        onLongClick = { menuExpanded = true },
                    )
            } else {
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpenItem(item) }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF1F1F24),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = rowModifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = if (item.isFolder) Icons.Default.Folder else Icons.Default.Description,
                            contentDescription = null,
                            tint = if (item.isFolder) Color(0xFF60A5FA) else Color(0xFFE4E4E7),
                            modifier = Modifier.size(26.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                color = Color(0xFFF4F4F5),
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (!item.isFolder && item.sizeBytes > 0L) {
                                Text(
                                    text = formatFileSize(item.sizeBytes),
                                    color = Color(0xFF71717A),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        if (item.isFolder) {
                            if (isFav) {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = "Favorita",
                                    tint = Color(0xFFF59E0B),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = Color(0xFF71717A))
                        }
                    }
                }

                if (item.isFolder) {
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        DropdownMenuItem(
                            text = { Text(if (isFav) "Quitar de favoritas" else "Añadir a favoritas") },
                            leadingIcon = { Icon(Icons.Default.Star, contentDescription = null) },
                            onClick = {
                                menuExpanded = false
                                onToggleFavorite(item)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyFolderMessage() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = "Carpeta vacía",
            color = Color(0xFFA1A1AA),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun SyncProgressBanner(progress: SyncProgress) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xFF232018),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            val label = if (progress.total > 0) {
                "Sincronizando (${progress.completed}/${progress.total}): ${progress.currentName}"
            } else {
                progress.currentName.ifBlank { "Sincronizando carpeta..." }
            }
            Text(
                text = label,
                color = Color(0xFFFDE68A),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            if (progress.total > 0) {
                LinearProgressIndicator(
                    progress = { (progress.completed.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp)),
                    color = Color(0xFFF59E0B),
                    trackColor = Color(0xFF3F3F46),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(4.dp)),
                    color = Color(0xFFF59E0B),
                    trackColor = Color(0xFF3F3F46),
                )
            }
        }
    }
}

@Composable
private fun StatusBanner(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    Surface(
        onClick = onDismiss,
        shape = RoundedCornerShape(14.dp),
        color = if (isError) Color(0x33EF4444) else Color(0x2222C55E),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = message,
            color = if (isError) Color(0xFFFCA5A5) else Color(0xFFBBF7D0),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PendingUploadsBanner(pending: List<DriveItemEntity>, onUpload: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0x33F59E0B),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(
                    text = if (pending.size == 1) {
                        "«${pending.single().name}» tiene anotaciones sin subir a Drive"
                    } else {
                        "${pending.size} partituras tienen anotaciones sin subir a Drive"
                    },
                    color = Color(0xFFFDE68A),
                    style = MaterialTheme.typography.bodySmall,
                )
                pending.firstNotNullOfOrNull { it.lastSyncError }?.let {
                    Text(text = it, color = Color(0xFFFBBF24), style = MaterialTheme.typography.labelSmall)
                }
            }
            TextButton(onClick = onUpload) { Text("Subir ahora", color = Color(0xFFFBBF24)) }
        }
    }
}

@Composable
private fun OfflineBadge(status: OfflineStatus) {
    val (icon, text, color, bg) = when (status) {
        OfflineStatus.UP_TO_DATE -> Quad(Icons.Default.CloudDone, "Offline", Color(0xFF4ADE80), Color(0x2222C55E))
        OfflineStatus.UPDATE_AVAILABLE -> Quad(Icons.Default.Update, "Actualizar", Color(0xFFFBBF24), Color(0x22F59E0B))
        OfflineStatus.NOT_DOWNLOADED -> Quad(Icons.Default.CloudOff, "Solo nube", Color(0xFFA1A1AA), Color(0x2271717A))
    }
    Surface(shape = RoundedCornerShape(10.dp), color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
            Text(text, color = color, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun PendingSyncBadge() {
    Surface(shape = RoundedCornerShape(10.dp), color = Color(0x33F59E0B)) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(Icons.Default.CloudUpload, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(12.dp))
            Text("Pendiente", color = Color(0xFFFBBF24), style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun PermissionBadge(canEdit: Boolean) {
    val icon = if (canEdit) Icons.Default.Edit else Icons.Default.Lock
    val label = if (canEdit) "Editable" else "Solo lectura"
    val color = if (canEdit) Color(0xFF93C5FD) else Color(0xFFA1A1AA)
    val bg = if (canEdit) Color(0x223B82F6) else Color(0x2271717A)
    Surface(shape = RoundedCornerShape(10.dp), color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(12.dp))
            Text(label, color = color, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun ConfirmRemoveFolderDialog(
    folderName: String,
    detail: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("¿Quitar \"$folderName\"?") },
        text = {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFA1A1AA),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Quitar", color = Color(0xFFF87171))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
    )
}

@Composable
private fun AddDriveUrlDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Añadir desde Google Drive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Pega una URL o ID de carpeta o PDF de Google Drive.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFA1A1AA),
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("https://drive.google.com/drive/folders/...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(input) },
                enabled = input.isNotBlank(),
            ) {
                Text("Añadir")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancelar")
            }
        },
    )
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

private fun formatTimestamp(ms: Long): String =
    SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(ms))

private fun formatFileSize(bytes: Long): String {
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${kb.toInt()} KB"
    val mb = kb / 1024.0
    return String.format(Locale.getDefault(), "%.1f MB", mb)
}
