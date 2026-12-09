package com.arcoviewer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import com.arcoviewer.app.storage.ScoreOrderManager

data class ProgramScoreEntry(
    val id: String,
    val title: String,
)

/**
 * Compact floating popup showing the ordered program of the current folder.
 * Users can tap any score to jump straight to it, or drag the handle to reorder.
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
    var localEntries by remember(entries) { mutableStateOf(entries) }
    LaunchedEffect(entries) { localEntries = entries }

    var draggingIndex by remember { mutableIntStateOf(-1) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val rowHeightDp = 56.dp
    val spacingDp = 6.dp
    val stepPx = with(LocalDensity.current) { (rowHeightDp + spacingDp).toPx() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xF718181B),
            tonalElevation = 10.dp,
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 32.dp)
                .widthIn(min = 320.dp, max = 440.dp)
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = folderName,
                            color = Color(0xFFF4F4F5),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Arrastra ≡ para ordenar · Toca para abrir",
                            color = Color(0xFFA1A1AA),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cerrar programa",
                            tint = Color(0xFFA1A1AA),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    contentPadding = PaddingValues(vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(spacingDp),
                ) {
                    itemsIndexed(localEntries, key = { _, item -> item.id }) { index, entry ->
                        val isActive = entry.id == activeScoreId
                        val isDragging = draggingIndex == index

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = when {
                                isDragging -> Color(0xFF2B2B33)
                                isActive -> Color(0x28F59E0B)
                                else -> Color(0xFF212126)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowHeightDp)
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    translationY = if (isDragging) dragOffsetY else 0f
                                    scaleX = if (isDragging) 1.02f else 1f
                                    scaleY = if (isDragging) 1.02f else 1f
                                    shadowElevation = if (isDragging) 16f else 0f
                                }
                                .border(
                                    width = if (isDragging || isActive) 1.dp else 0.dp,
                                    color = if (isDragging || isActive) Color(0x66F59E0B) else Color.Transparent,
                                    shape = RoundedCornerShape(14.dp),
                                )
                                .clickable(enabled = draggingIndex == -1) {
                                    onSelectScore(entry)
                                },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(if (isActive) Color(0xFFF59E0B) else Color(0xFF32323A)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = "${index + 1}",
                                        color = if (isActive) Color(0xFF141416) else Color(0xFFD4D4D8),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }

                                Text(
                                    text = entry.title,
                                    color = if (isActive) Color(0xFFFDE68A) else Color(0xFFF4F4F5),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )

                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .pointerInput(entry.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    val idx = localEntries.indexOfFirst { it.id == entry.id }
                                                    if (idx >= 0) {
                                                        draggingIndex = idx
                                                        dragOffsetY = 0f
                                                    }
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    if (draggingIndex < 0) return@detectDragGestures
                                                    dragOffsetY += dragAmount.y
                                                    val deltaSlots = (dragOffsetY / stepPx).toInt()
                                                    if (deltaSlots != 0) {
                                                        val target = (draggingIndex + deltaSlots)
                                                            .coerceIn(0, localEntries.lastIndex)
                                                        if (target != draggingIndex) {
                                                            localEntries = ScoreOrderManager.moveItem(
                                                                localEntries,
                                                                draggingIndex,
                                                                target,
                                                            )
                                                            dragOffsetY -= (target - draggingIndex) * stepPx
                                                            draggingIndex = target
                                                        }
                                                    }
                                                },
                                                onDragEnd = {
                                                    if (draggingIndex >= 0) {
                                                        onCommitOrder(localEntries.map { it.id })
                                                    }
                                                    draggingIndex = -1
                                                    dragOffsetY = 0f
                                                },
                                                onDragCancel = {
                                                    draggingIndex = -1
                                                    dragOffsetY = 0f
                                                },
                                            )
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DragHandle,
                                        contentDescription = "Arrastrar para reordenar",
                                        tint = if (isDragging) Color(0xFFF59E0B) else Color(0xFF71717A),
                                        modifier = Modifier.size(22.dp),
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
