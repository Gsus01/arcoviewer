package com.arcoviewer.app.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoRedoHistoryTest {

    @Test
    fun supportsUndoRedoAndClearsRedoOnNewCommit() {
        val history = UndoRedoHistory(listOf<String>())
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history.commit(listOf("a"))
        history.commit(listOf("a", "b"))
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        assertEquals(listOf("a"), history.undo())
        assertTrue(history.canRedo)
        assertEquals(listOf("a", "b"), history.redo())
        assertFalse(history.canRedo)

        assertEquals(listOf("a"), history.undo())
        history.commit(listOf("a", "c"))
        assertFalse(history.canRedo)
        assertNull(history.redo())
        assertEquals(listOf("a", "c"), history.current)
    }

    @Test
    fun respectsMaxStatesBound() {
        val history = UndoRedoHistory(0, maxStates = 2)
        history.commit(1)
        history.commit(2)
        history.commit(3)

        assertEquals(2, history.undo())
        assertEquals(1, history.undo())
        assertNull(history.undo())
    }
}
