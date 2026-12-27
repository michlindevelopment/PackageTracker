package com.michlind.packagetracker.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CombinedCardsTest {

    @Test
    fun `cards start closed`() {
        assertFalse(CombinedCards().isOpen("A"))
    }

    @Test
    fun `the chevron opens one card and leaves the others`() {
        val cards = CombinedCards().toggled("A")
        assertTrue(cards.isOpen("A"))
        assertFalse(cards.isOpen("B"))
    }

    @Test
    fun `the chevron closes it again`() {
        assertFalse(CombinedCards().toggled("A").toggled("A").isOpen("A"))
    }

    @Test
    fun `with the setting on open every card starts open and the chevron closes one`() {
        val cards = CombinedCards(openByDefault = true)
        assertTrue(cards.isOpen("A"))
        assertFalse(cards.toggled("A").isOpen("A"))
        assertTrue(cards.toggled("A").isOpen("B"))
    }

    @Test
    fun `changing the setting makes every card follow it`() {
        val cards = CombinedCards().toggled("A").withDefault(true)
        assertTrue(cards.isOpen("A"))
        assertTrue(cards.isOpen("B"))
        assertEquals(emptySet<String>(), cards.flipped)
    }

    @Test
    fun `the same setting again keeps what was opened by hand`() {
        val cards = CombinedCards().toggled("A")
        assertEquals(cards, cards.withDefault(false))
    }
}
