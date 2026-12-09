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
}
