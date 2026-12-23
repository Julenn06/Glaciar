package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ReviewTest {
    private fun item(id: Long, at: Long = id * 10) = ReviewItem(id, at, 100)
    private val deck = ReviewDeck(listOf(item(1), item(2), item(3)))

    @Test fun `deshacer devuelve la ultima decision`() {
        val after = deck.decide(true).decide(false).undo()
        assertEquals(2, after.current?.id); assertEquals(emptyList(), after.dropped)
        assertEquals(deck, deck.undo())
    }

    @Test fun `al terminar no hay mas que decidir`() {
        val end = deck.decide(false).decide(true).decide(false)
        assertNull(end.current); assertEquals(listOf(1L, 3L), end.dropped.map { it.id }); assertEquals(end, end.decide(true))
    }

    @Test fun `lo descartado y no enviado vuelve a salir la proxima vez`() {
        val end = deck.decide(true).decide(false).decide(true)
        assertEquals(10, end.seenUntil(sent = false)); assertEquals(30, end.seenUntil(sent = true))
        assertNull(deck.decide(false).seenUntil(sent = false)); assertNull(deck.seenUntil(sent = true))
    }

    @Test fun `una rafaga a medias no se da por vista`() {
        val burst = ReviewDeck(listOf(item(1, 10), item(2, 20), item(3, 20), item(4, 30)))
        assertEquals(10, burst.decide(true).decide(true).seenUntil(sent = true))
        assertEquals(20, burst.decide(true).decide(true).decide(true).seenUntil(sent = true))
    }

    @Test fun `una foto nueva reabre un mes ya repasado`() {
        val months = ReviewRules.months(listOf(item(1), item(2), item(30)), mapOf("0" to Seen(20, 30))) { "${it / 100}" }
        assertEquals(listOf("3", "0"), months.map { it.key }); assertEquals(0, months[1].left.size); assertEquals(1, months[0].left.size)
        assertEquals(1, ReviewRules.months(listOf(item(1), item(2), item(5)), mapOf("0" to Seen(20, 9))) { "0" }.single().left.size)
    }

    @Test fun `una foto antigua que llega despues sale como pendiente`() {
        val month = ReviewRules.months(listOf(item(1), item(2), item(9, at = 5)), mapOf("0" to Seen(20, 2))) { "0" }.single()
        assertEquals(listOf(9L), month.left.map { it.id })
    }
}
