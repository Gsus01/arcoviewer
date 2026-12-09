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
}
