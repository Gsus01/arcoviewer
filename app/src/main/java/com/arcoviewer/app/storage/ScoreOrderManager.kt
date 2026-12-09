package com.arcoviewer.app.storage

/**
 * Pure ordering helpers for per-folder score playlists / concert programs.
 */
object ScoreOrderManager {

    fun <T> applyOrder(
        items: List<T>,
        savedOrderIds: List<String>,
        idOf: (T) -> String,
        fallbackNameOf: (T) -> String,
    ): List<T> {
        if (savedOrderIds.isEmpty()) {
            return items.sortedBy { fallbackNameOf(it).lowercase() }
        }
        val rankById = savedOrderIds.withIndex().associate { (index, id) -> id to index }
        return items.sortedWith(
            compareBy<T>(
                { rankById[idOf(it)] ?: Int.MAX_VALUE },
                { fallbackNameOf(it).lowercase() },
            ),
        )
    }

    fun <T> moveItem(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
        if (items.size < 2) return items
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) return items
        val mutable = items.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        return mutable
    }

    data class DragStepResult<T>(
        val items: List<T>,
        val index: Int,
        val offsetY: Float,
    )

    /**
     * Resolves neighbor swaps and clamps residual offset at list boundaries (index 0 / lastIndex)
     * so dragging past either end never accumulates negative/positive overscroll debt.
     */
    fun <T> resolveDragStep(
        items: List<T>,
        currentIndex: Int,
        proposedOffsetY: Float,
        stepPx: Float,
    ): DragStepResult<T> {
        if (items.isEmpty() || currentIndex !in items.indices || stepPx <= 0f) {
            return DragStepResult(items, currentIndex, 0f)
        }
        var list = items
        var idx = currentIndex
        var offset = proposedOffsetY
        val threshold = stepPx * 0.5f

        while (offset > threshold && idx < list.lastIndex) {
            list = moveItem(list, idx, idx + 1)
            idx += 1
            offset -= stepPx
        }
        while (offset < -threshold && idx > 0) {
            list = moveItem(list, idx, idx - 1)
            idx -= 1
            offset += stepPx
        }

        // Clamp strictly at the first and last slot so the item rests solidly at the boundary.
        if (idx == 0 && offset < 0f) offset = 0f
        if (idx == list.lastIndex && offset > 0f) offset = 0f

        return DragStepResult(list, idx, offset)
    }
}
