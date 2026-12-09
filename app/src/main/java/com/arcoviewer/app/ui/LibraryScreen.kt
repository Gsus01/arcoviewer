package com.arcoviewer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Update
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.arcoviewer.app.data.DriveItemEntity
import com.arcoviewer.app.data.PinnedFolderEntity
import com.arcoviewer.app.drive.OfflineStatus
import com.arcoviewer.app.drive.SyncProgress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class FolderCrumb(
    val folderId: String,
    val rootFolderId: String,
    val name: String,
    val resourceKey: String? = null,
)

data class LibraryUiState(
    val isDriveConnected: Boolean = false,
    val pinnedFolders: List<PinnedFolderEntity> = emptyList(),
    val folderStack: List<FolderCrumb> = emptyList(),
    val currentItems: List<DriveItemEntity> = emptyList(),
    val isLoading: Boolean = false,
    val syncProgress: SyncProgress? = null,
    val openingFileId: String? = null,
    val statusMessage: String? = null,
    val isErrorStatus: Boolean = false,
) {
    val currentFolder: FolderCrumb? get() = folderStack.lastOrNull()
}

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    hasActiveScore: Boolean,
    onReturnToViewer: () -> Unit,
    onConnectDrive: () -> Unit,
    onPinDriveUrl: (String) -> Unit,
    onOpenLocalPdf: () -> Unit,
    onOpenSampleScore: () -> Unit,
    onOpenPinnedFolder: (PinnedFolderEntity) -> Unit,
    onSyncPinnedFolder: (PinnedFolderEntity) -> Unit,
    onUnpinFolder: (PinnedFolderEntity) -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUpFolder: () -> Unit,
    onRefreshCurrentFolder: () -> Unit,
    onSyncCurrentFolder: () -> Unit,
    onOpenDriveItem: (DriveItemEntity) -> Unit,
    onDismissMessage: () -> Unit,
) {
    var addUrlDialogOpen by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF141416))
            .statusBarsPadding(),
    ) {
        LibraryTopBar(
            title = state.currentFolder?.name ?: "Biblioteca Drive",
            canNavigateBack = state.folderStack.isNotEmpty() || hasActiveScore,
            isDriveConnected = state.isDriveConnected,
            onBack = {
                if (state.folderStack.isNotEmpty()) onNavigateUpFolder() else onReturnToViewer()
            },
            onConnectDrive = onConnectDrive,
            onAddUrl = { addUrlDialogOpen = true },
            onOpenLocalPdf = onOpenLocalPdf,
        )

        if (state.folderStack.isNotEmpty()) {
            FolderActionStrip(
                breadcrumbs = state.folderStack,
                isBusy = state.isLoading || state.syncProgress != null,
                onNavigateRoot = { onNavigateBreadcrumb(-1) },
                onNavigateCrumb = onNavigateBreadcrumb,
                onRefresh = onRefreshCurrentFolder,
                onSyncOffline = onSyncCurrentFolder,
            )
        }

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

        if (state.folderStack.isEmpty()) {
            PinnedFoldersContent(
                folders = state.pinnedFolders,
                isDriveConnected = state.isDriveConnected,
                isSyncing = state.syncProgress != null,
                onConnectDrive = onConnectDrive,
                onAddUrl = { addUrlDialogOpen = true },
                onOpenLocalPdf = onOpenLocalPdf,
                onOpenSampleScore = onOpenSampleScore,
                onOpenFolder = onOpenPinnedFolder,
                onSyncFolder = onSyncPinnedFolder,
                onUnpinFolder = onUnpinFolder,
            )
        } else {
            FolderItemsContent(
                items = state.currentItems,
                openingFileId = state.openingFileId,
                onOpenItem = onOpenDriveItem,
            )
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
}

@Composable
private fun LibraryTopBar(
    title: String,
    canNavigateBack: Boolean,
    isDriveConnected: Boolean,
    onBack: () -> Unit,
    onConnectDrive: () -> Unit,
    onAddUrl: () -> Unit,
    onOpenLocalPdf: () -> Unit,
) {
    Surface(color = Color(0xFF18181B), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (canNavigateBack) {
                IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Volver",
                        tint = Color(0xFFF4F4F5),
                    )
                }
            }
            Text(
                text = title,
                color = Color(0xFFF4F4F5),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (isDriveConnected) Color(0x2222C55E) else Color(0x33F59E0B),
                modifier = Modifier.clickable(onClick = onConnectDrive),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = if (isDriveConnected) Icons.Default.CloudDone else Icons.Default.Cloud,
                        contentDescription = null,
                        tint = if (isDriveConnected) Color(0xFF4ADE80) else Color(0xFFF59E0B),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (isDriveConnected) "Drive" else "Conectar Drive",
                        color = if (isDriveConnected) Color(0xFF4ADE80) else Color(0xFFF59E0B),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF27272A),
                modifier = Modifier.clickable(onClick = onAddUrl),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Default.AddLink, contentDescription = "Añadir URL", tint = Color(0xFFE4E4E7), modifier = Modifier.size(16.dp))
                    Text("URL", color = Color(0xFFE4E4E7), style = MaterialTheme.typography.labelMedium)
                }
            }
            IconButton(onClick = onOpenLocalPdf, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.FolderOpen, contentDescription = "Abrir PDF local", tint = Color(0xFFE4E4E7))
            }
        }
    }
}

@Composable
private fun FolderActionStrip(
    breadcrumbs: List<FolderCrumb>,
    isBusy: Boolean,
    onNavigateRoot: () -> Unit,
    onNavigateCrumb: (Int) -> Unit,
    onRefresh: () -> Unit,
    onSyncOffline: () -> Unit,
) {
    Surface(color = Color(0xFF1C1C20), modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Carpetas",
                    color = Color(0xFFA1A1AA),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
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
                            .clickable(enabled = !isLast) { onNavigateCrumb(idx) }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            }
            IconButton(onClick = onRefresh, enabled = !isBusy, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Refrescar carpeta",
                    tint = if (!isBusy) Color(0xFFE4E4E7) else Color(0xFF52525B),
                    modifier = Modifier.size(18.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (!isBusy) Color(0x33F59E0B) else Color(0xFF27272A),
                modifier = Modifier.clickable(enabled = !isBusy, onClick = onSyncOffline),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.CloudDownload,
                        contentDescription = "Sincronizar offline",
                        tint = if (!isBusy) Color(0xFFF59E0B) else Color(0xFF71717A),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Offline",
                        color = if (!isBusy) Color(0xFFF59E0B) else Color(0xFF71717A),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun SyncProgressBanner(progress: SyncProgress) {
    Surface(color = Color(0xFF232018), modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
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
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFFF59E0B),
                    trackColor = Color(0xFF3F3F46),
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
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
        color = if (isError) Color(0x33EF4444) else Color(0x2222C55E),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onDismiss),
    ) {
        Text(
            text = message,
            color = if (isError) Color(0xFFFCA5A5) else Color(0xFFBBF7D0),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun PinnedFoldersContent(
    folders: List<PinnedFolderEntity>,
    isDriveConnected: Boolean,
    isSyncing: Boolean,
    onConnectDrive: () -> Unit,
    onAddUrl: () -> Unit,
    onOpenLocalPdf: () -> Unit,
    onOpenSampleScore: () -> Unit,
    onOpenFolder: (PinnedFolderEntity) -> Unit,
    onSyncFolder: (PinnedFolderEntity) -> Unit,
    onUnpinFolder: (PinnedFolderEntity) -> Unit,
) {
    if (folders.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(
                imageVector = Icons.Default.Cloud,
                contentDescription = null,
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(56.dp),
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "Carpetas de Google Drive",
                style = MaterialTheme.typography.titleLarge,
                color = Color(0xFFF4F4F5),
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Conecta tu cuenta de Google y pega la URL de la carpeta de tu orquesta para ver todas las partituras y descargarlas para ensayos sin conexión.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFA1A1AA),
            )
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!isDriveConnected) {
                    Button(onClick = onConnectDrive) {
                        Icon(Icons.Default.Cloud, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Conectar Google Drive")
                    }
                } else {
                    Button(onClick = onAddUrl) {
                        Icon(Icons.Default.AddLink, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Añadir URL de carpeta")
                    }
                }
                OutlinedButton(onClick = onOpenLocalPdf) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("PDF local")
                }
            }
            Spacer(Modifier.height(10.dp))
            TextButton(onClick = onOpenSampleScore) {
                Icon(Icons.Default.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Abrir partitura de prueba")
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(folders, key = { it.folderId }) { folder ->
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = Color(0xFF1F1F24),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenFolder(folder) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Folder,
                        contentDescription = null,
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(30.dp),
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
                            "Sincronizada: ${formatTimestamp(folder.lastSyncedAtMs)}"
                        } else {
                            "Sin sincronizar todavía"
                        }
                        Text(
                            text = syncText,
                            color = Color(0xFFA1A1AA),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    IconButton(onClick = { onSyncFolder(folder) }, enabled = !isSyncing) {
                        Icon(
                            imageVector = Icons.Default.CloudDownload,
                            contentDescription = "Sincronizar carpeta offline",
                            tint = if (!isSyncing) Color(0xFFF59E0B) else Color(0xFF52525B),
                        )
                    }
                    IconButton(onClick = { onUnpinFolder(folder) }, enabled = !isSyncing) {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = "Quitar carpeta",
                            tint = Color(0xFFA1A1AA),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderItemsContent(
    items: List<DriveItemEntity>,
    openingFileId: String?,
    onOpenItem: (DriveItemEntity) -> Unit,
) {
    if (items.isEmpty()) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "No hay subcarpetas ni PDFs en esta carpeta.",
                color = Color(0xFFA1A1AA),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.fileId }) { item ->
            val isOpening = openingFileId == item.fileId
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1F1F24),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = openingFileId == null) { onOpenItem(item) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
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
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OfflineBadge(item.offlineStatus())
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
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = Color(0xFF71717A),
                        )
                    }
                }
            }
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
private fun AddDriveUrlDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Añadir carpeta o PDF de Drive") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Pega la URL de la carpeta compartida de Google Drive (o de un PDF) para añadirla a tu biblioteca.",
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
