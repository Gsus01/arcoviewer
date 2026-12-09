package com.arcoviewer.app.ink

/**
 * Simple immutable undo/redo stack bounded to avoid unbounded memory growth during long rehearsals.
 */
class UndoRedoHistory<T>(
    initial: T,
    private val maxStates: Int = 50,
) {
    private val undoStack = ArrayDeque<T>()
    private val redoStack = ArrayDeque<T>()

    var current: T = initial
        private set

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    fun commit(next: T) {
        if (next == current) return
        undoStack.addLast(current)
        while (undoStack.size > maxStates) {
            undoStack.removeFirst()
        }
        redoStack.clear()
        current = next
    }

    fun undo(): T? {
        if (undoStack.isEmpty()) return null
        redoStack.addLast(current)
        current = undoStack.removeLast()
        return current
    }

    fun redo(): T? {
        if (redoStack.isEmpty()) return null
        undoStack.addLast(current)
        current = redoStack.removeLast()
        return current
    }

    fun reset(state: T) {
        undoStack.clear()
        redoStack.clear()
        current = state
    }
}
