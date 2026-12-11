package com.arcoviewer.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.arcoviewer.app.storage.ScoreOrderManager
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

data class ProgramScoreEntry(
    val id: String,
    val title: String,
)

/**
 * Compact floating popup showing the ordered file list of the current folder,
 * powered by sh.calvin.reorderable for reliable drag-and-drop and edge scrolling.
 */
@Composable
fun ProgramOrderPopup(
    folderName: String,
    entries: List<ProgramScoreEntry>,
    activeScoreId: String?,
    onSelectScore: (ProgramScoreEntry) -> Unit,
    onCommitOrder: (List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var localEntries by remember { mutableStateOf(entries) }
    var isCurrentlyDragging by remember { mutableStateOf(false) }

    // Sync external updates only when not actively dragging so reordering is never interrupted.
    LaunchedEffect(entries) {
        if (!isCurrentlyDragging && localEntries != entries) {
            localEntries = entries
        }
    }

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        if (from.index in localEntries.indices && to.index in localEntries.indices) {
            localEntries = ScoreOrderManager.moveItem(localEntries, from.index, to.index)
        }
    }

    LaunchedEffect(activeScoreId) {
        val idx = localEntries.indexOfFirst { it.id == activeScoreId }
        if (idx > 2) {
            lazyListState.scrollToItem((idx - 2).coerceAtLeast(0))
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints {
            val isCompact = maxWidth < 600.dp
            Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xF718181B),
            tonalElevation = 10.dp,
            modifier = Modifier
                .padding(horizontal = if (isCompact) 14.dp else 24.dp, vertical = 28.dp)
                .fillMaxWidth()
                .widthIn(max = 440.dp)
                .border(1.dp, Color(0xFF2E2E36), RoundedCornerShape(24.dp)),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = null,
                        tint = Color(0xFFF59E0B),
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = folderName,
                        color = Color(0xFFF4F4F5),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cerrar",
                            tint = Color(0xFFA1A1AA),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    itemsIndexed(localEntries, key = { _, item -> item.id }) { index, entry ->
                        ReorderableItem(state = reorderableState, key = entry.id) { isDragging ->
                            val isActive = entry.id == activeScoreId
                            val elevation by animateDpAsState(if (isDragging) 12.dp else 0.dp, label = "dragElev")

                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                shadowElevation = elevation,
                                color = when {
                                    isDragging -> Color(0xFF2B2B34)
                                    isActive -> Color(0x28F59E0B)
                                    else -> Color(0xFF212126)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(62.dp)
                                    .border(
                                        width = if (isDragging || isActive) 1.dp else 0.dp,
                                        color = if (isDragging || isActive) Color(0x77F59E0B) else Color.Transparent,
                                        shape = RoundedCornerShape(14.dp),
                                    )
                                    .clickable(enabled = !isDragging) {
                                        onSelectScore(entry)
                                    },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 14.dp, end = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(if (isActive) Color(0xFFF59E0B) else Color(0xFF32323A)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "${index + 1}",
                                            color = if (isActive) Color(0xFF141416) else Color(0xFFD4D4D8),
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }

                                    Text(
                                        text = entry.title,
                                        color = if (isActive) Color(0xFFFDE68A) else Color(0xFFF4F4F5),
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )

                                    IconButton(
                                        onClick = {},
                                        modifier = Modifier
                                            .size(48.dp)
                                            .draggableHandle(
                                                onDragStarted = { isCurrentlyDragging = true },
                                                onDragStopped = {
                                                    isCurrentlyDragging = false
                                                    onCommitOrder(localEntries.map { it.id })
                                                },
                                            ),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DragHandle,
                                            contentDescription = "Arrastrar para reordenar",
                                            tint = if (isDragging) Color(0xFFF59E0B) else Color(0xFF71717A),
                                            modifier = Modifier.size(26.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}
