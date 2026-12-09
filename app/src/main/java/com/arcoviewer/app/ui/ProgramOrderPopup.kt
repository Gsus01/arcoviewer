package com.arcoviewer.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.lazy.LazyListState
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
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
 * Compact floating popup showing the ordered file list of the current folder.
 * Supports smooth drag-and-drop reordering with automatic edge scrolling on long lists.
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

    val listState = rememberLazyListState()
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val rowHeightDp = 56.dp
    val spacingDp = 6.dp
    val density = LocalDensity.current
    val edgeZonePx = with(density) { 64.dp.toPx() }
    val maxAutoScrollPxPerFrame = with(density) { 11.dp.toPx() }

    // Scroll to active score when the popup opens so the user sees their current position immediately.
    LaunchedEffect(activeScoreId) {
        val idx = localEntries.indexOfFirst { it.id == activeScoreId }
        if (idx > 2) {
            listState.scrollToItem((idx - 2).coerceAtLeast(0))
        }
    }

    fun trySwapWithNeighbor(draggedKey: String) {
        val currentIdx = localEntries.indexOfFirst { it.id == draggedKey }
        if (currentIdx < 0) return

        val visibleItems = listState.layoutInfo.visibleItemsInfo
        val draggedInfo = visibleItems.firstOrNull { it.key == draggedKey } ?: return
        val draggedCenterY = draggedInfo.offset + draggedInfo.size * 0.5f + dragOffsetY

        // Find any visible neighbor whose midpoint the dragged item has crossed.
        val targetInfo = visibleItems.firstOrNull { candidate ->
            if (candidate.key == draggedKey) return@firstOrNull false
            val candidateIdx = candidate.index
            val candidateCenterY = candidate.offset + candidate.size * 0.5f
            (candidateIdx > currentIdx && draggedCenterY > candidateCenterY) ||
                (candidateIdx < currentIdx && draggedCenterY < candidateCenterY)
        } ?: return

        val targetIdx = targetInfo.index
        if (targetIdx !in localEntries.indices || targetIdx == currentIdx) return

        val offsetDelta = targetInfo.offset - draggedInfo.offset
        localEntries = ScoreOrderManager.moveItem(localEntries, currentIdx, targetIdx)
        // Compensate dragOffsetY by the slot jump so the item stays pinned under the user's finger.
        dragOffsetY -= offsetDelta.toFloat()
    }

    // Smooth auto-scroll when dragging near the top or bottom edge of the list.
    LaunchedEffect(draggingId) {
        val key = draggingId ?: return@LaunchedEffect
        while (draggingId == key) {
            withFrameNanos { }
            val scrollDelta = computeEdgeScrollDelta(
                listState = listState,
                draggedKey = key,
                dragOffsetY = dragOffsetY,
                edgeZonePx = edgeZonePx,
                maxSpeedPx = maxAutoScrollPxPerFrame,
            )
            if (scrollDelta != 0f) {
                val consumed = listState.scrollBy(scrollDelta)
                if (consumed != 0f) {
                    // Keep the dragged row visually anchored under the pointer as the list scrolls beneath it.
                    dragOffsetY += consumed
                    trySwapWithNeighbor(key)
                }
            }
        }
    }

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
                    state = listState,
                    userScrollEnabled = draggingId == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .clipToBounds(),
                    contentPadding = PaddingValues(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(spacingDp),
                ) {
                    itemsIndexed(localEntries, key = { _, item -> item.id }) { index, entry ->
                        val isActive = entry.id == activeScoreId
                        val isDragging = draggingId == entry.id

                        val itemModifier = Modifier
                            .fillMaxWidth()
                            .height(rowHeightDp)
                            .let { base -> if (isDragging) base else base.animateItem() }
                            .zIndex(if (isDragging) 2f else 0f)
                            .graphicsLayer {
                                translationY = if (isDragging) dragOffsetY else 0f
                                scaleX = if (isDragging) 1.02f else 1f
                                scaleY = if (isDragging) 1.02f else 1f
                                shadowElevation = if (isDragging) 16f else 0f
                            }
                            .border(
                                width = if (isDragging || isActive) 1.dp else 0.dp,
                                color = if (isDragging || isActive) Color(0x77F59E0B) else Color.Transparent,
                                shape = RoundedCornerShape(14.dp),
                            )
                            .clickable(enabled = draggingId == null) {
                                onSelectScore(entry)
                            }

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = when {
                                isDragging -> Color(0xFF2B2B34)
                                isActive -> Color(0x28F59E0B)
                                else -> Color(0xFF212126)
                            },
                            modifier = itemModifier,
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
                                                    draggingId = entry.id
                                                    dragOffsetY = 0f
                                                },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    if (draggingId != entry.id) return@detectDragGestures
                                                    dragOffsetY += dragAmount.y
                                                    trySwapWithNeighbor(entry.id)
                                                },
                                                onDragEnd = {
                                                    if (draggingId == entry.id) {
                                                        onCommitOrder(localEntries.map { it.id })
                                                    }
                                                    draggingId = null
                                                    dragOffsetY = 0f
                                                },
                                                onDragCancel = {
                                                    draggingId = null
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

private fun computeEdgeScrollDelta(
    listState: LazyListState,
    draggedKey: String,
    dragOffsetY: Float,
    edgeZonePx: Float,
    maxSpeedPx: Float,
): Float {
    val layoutInfo = listState.layoutInfo
    val draggedInfo = layoutInfo.visibleItemsInfo.firstOrNull { it.key == draggedKey } ?: return 0f
    val top = draggedInfo.offset + dragOffsetY
    val bottom = top + draggedInfo.size
    val viewportStart = layoutInfo.viewportStartOffset.toFloat()
    val viewportEnd = layoutInfo.viewportEndOffset.toFloat()

    return when {
        top < viewportStart + edgeZonePx && listState.canScrollBackward -> {
            val intensity = ((viewportStart + edgeZonePx - top) / edgeZonePx).coerceIn(0.15f, 1.2f)
            -maxSpeedPx * intensity
        }
        bottom > viewportEnd - edgeZonePx && listState.canScrollForward -> {
            val intensity = ((bottom - (viewportEnd - edgeZonePx)) / edgeZonePx).coerceIn(0.15f, 1.2f)
            maxSpeedPx * intensity
        }
        else -> 0f
    }
}
