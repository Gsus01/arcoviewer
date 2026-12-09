package com.arcoviewer.app.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UndoRedoHistoryTest {

    @Test
    fun tracksEditsAcrossMultiplePagesAndClearsRedoOnNewEdit() {
        val history = DocumentUndoHistory<List<String>>()
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)

        history.record(pageIndex = 0, before = emptyList(), after = listOf("a"))
        history.record(pageIndex = 1, before = emptyList(), after = listOf("b"))
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        val undo1 = history.undo()
        assertEquals(PageStrokeEdit(1, emptyList(), listOf("b")), undo1)
        assertTrue(history.canRedo)

        val redo1 = history.redo()
        assertEquals(PageStrokeEdit(1, emptyList(), listOf("b")), redo1)
        assertFalse(history.canRedo)

        history.undo()
        history.record(pageIndex = 0, before = listOf("a"), after = listOf("a", "c"))
        assertFalse(history.canRedo)
        assertNull(history.redo())
    }

    @Test
    fun respectsMaxStatesBound() {
        val history = DocumentUndoHistory<Int>(maxStates = 2)
        history.record(0, 0, 1)
        history.record(0, 1, 2)
        history.record(0, 2, 3)

        assertEquals(2, history.undo()?.before)
        assertEquals(1, history.undo()?.before)
        assertNull(history.undo())
    }
}
