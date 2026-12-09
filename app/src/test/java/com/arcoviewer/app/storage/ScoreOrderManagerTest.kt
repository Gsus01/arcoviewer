package com.arcoviewer.app.storage

import org.junit.Assert.assertEquals
import org.junit.Test

class ScoreOrderManagerTest {

    private data class Item(val id: String, val name: String)

    @Test
    fun appliesSavedOrderAndAppendsNewItemsAlphabetically() {
        val items = listOf(
            Item("c", "Sinfonía 5"),
            Item("a", "Adagio"),
            Item("d", "Zarzuela"),
            Item("b", "Bolero"),
        )
        val ordered = ScoreOrderManager.applyOrder(
            items = items,
            savedOrderIds = listOf("d", "b"),
            idOf = { it.id },
            fallbackNameOf = { it.name },
        )

        assertEquals(listOf("d", "b", "a", "c"), ordered.map { it.id })
    }

    @Test
    fun movesItemsSafelyWithinBounds() {
        val base = listOf("1", "2", "3", "4")
        assertEquals(listOf("2", "3", "1", "4"), ScoreOrderManager.moveItem(base, 0, 2))
        assertEquals(listOf("4", "1", "2", "3"), ScoreOrderManager.moveItem(base, 3, 0))
        assertEquals(base, ScoreOrderManager.moveItem(base, -1, 2))
        assertEquals(base, ScoreOrderManager.moveItem(base, 1, 9))
    }

    @Test
    fun clampsDragPastFirstAndLastWithoutAccumulatingDebt() {
        val base = listOf("a", "b", "c")

        // Dragging first item far above top clamps cleanly at index 0, offset 0.
        val pastTop = ScoreOrderManager.resolveDragStep(base, currentIndex = 0, proposedOffsetY = -200f, stepPx = 60f)
        assertEquals(base, pastTop.items)
        assertEquals(0, pastTop.index)
        assertEquals(0f, pastTop.offsetY, 0.001f)

        // Immediately moving down from 0 responds right away and swaps into index 1.
        val moveDown = ScoreOrderManager.resolveDragStep(pastTop.items, pastTop.index, pastTop.offsetY + 35f, stepPx = 60f)
        assertEquals(listOf("b", "a", "c"), moveDown.items)
        assertEquals(1, moveDown.index)
        assertEquals(-25f, moveDown.offsetY, 0.001f)

        // Dragging last item far below bottom clamps cleanly at lastIndex, offset 0.
        val pastBottom = ScoreOrderManager.resolveDragStep(base, currentIndex = 2, proposedOffsetY = 250f, stepPx = 60f)
        assertEquals(base, pastBottom.items)
        assertEquals(2, pastBottom.index)
        assertEquals(0f, pastBottom.offsetY, 0.001f)
    }
}
