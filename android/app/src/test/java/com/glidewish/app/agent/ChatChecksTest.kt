package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class ChatChecksTest {
    private val old = Bubble("Hi", 200, 260)
    private val recent = Bubble("Hi", 500, 560)
    private val rows = listOf(recent, Bubble("Hi there", 650, 720), old)

    @Test fun modelCannotReverseExplicitOrder() {
        assertFalse(ChatChecks.consistentOrder("delete the newest Hi", "OLDEST"))
        assertFalse(ChatChecks.consistentOrder("delete the older one", "NEWEST"))
        assertTrue(ChatChecks.consistentOrder("select most recent Hi", "NEWEST"))
    }

    @Test fun newestUsesScreenOrderAndExactText() {
        assertEquals(recent, ChatChecks.pick(rows, "Hi", "NEWEST"))
        assertEquals(old, ChatChecks.pick(rows, "Hi", "OLDEST"))
        assertNull(ChatChecks.pick(rows, "Hi", "UNIQUE"))
    }
    @Test fun overlappingRowsAreAmbiguous() {
        assertNull(ChatChecks.pick(rows + Bubble("Hi", 510, 570), "Hi", "NEWEST"))
    }
    @Test fun wrongMissingOrMultipleSelectionsFail() {
        assertFalse(ChatChecks.verified(rows, recent))
        assertFalse(ChatChecks.verified(listOf(old.copy(selected=true), recent), recent))
        assertFalse(ChatChecks.verified(rows.map { it.copy(selected=true) }, recent))
        assertTrue(ChatChecks.verified(listOf(old, recent.copy(selected=true)), recent))
    }
    @Test fun enterIsForSearch() {
        assertFalse(ChatChecks.allowEnter(true, false, false))
        assertFalse(ChatChecks.allowEnter(false, true, true))
        assertTrue(ChatChecks.allowEnter(true, true, false))
    }
    @Test fun sendRequiresClearedDraftAndNewBubble() {
        assertFalse(ChatChecks.appeared("Hi", "Hi", listOf(old), rows))
        assertFalse(ChatChecks.appeared("Hi", "", rows, rows))
        assertTrue(ChatChecks.appeared("Hi", "", listOf(old), listOf(old, recent)))
    }
}
