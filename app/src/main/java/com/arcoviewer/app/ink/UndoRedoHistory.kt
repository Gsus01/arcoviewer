package com.arcoviewer.app.ink

/**
 * Document-level undo/redo history where each entry records a single page's strokes
 * before and after an edit. Works seamlessly in both single-page and continuous modes.
 */
data class PageStrokeEdit<T>(
    val pageIndex: Int,
    val before: T,
    val after: T,
)

class DocumentUndoHistory<T>(
    private val maxStates: Int = 300,
) {
    private val undoStack = ArrayDeque<PageStrokeEdit<T>>()
    private val redoStack = ArrayDeque<PageStrokeEdit<T>>()

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun record(pageIndex: Int, before: T, after: T) {
        if (before == after) return
        undoStack.addLast(PageStrokeEdit(pageIndex, before, after))
        while (undoStack.size > maxStates) {
            undoStack.removeFirst()
        }
        redoStack.clear()
    }

    fun undo(): PageStrokeEdit<T>? {
        if (undoStack.isEmpty()) return null
        val edit = undoStack.removeLast()
        redoStack.addLast(edit)
        return edit
    }

    fun redo(): PageStrokeEdit<T>? {
        if (redoStack.isEmpty()) return null
        val edit = redoStack.removeLast()
        undoStack.addLast(edit)
        return edit
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
    }
}
