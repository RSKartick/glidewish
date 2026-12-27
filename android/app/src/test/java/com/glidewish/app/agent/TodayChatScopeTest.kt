package com.glidewish.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayChatScopeTest {
    @Test fun onlyDeliveryMetadataCanIdentifyAnOutgoingMessage() {
        assertTrue(TodayChatScope.outgoingStatus(listOf("read")))
        assertTrue(TodayChatScope.outgoingStatus(listOf("delivered")))
        assertFalse(TodayChatScope.outgoingStatus(emptyList()))
        assertFalse(TodayChatScope.outgoingStatus(listOf("played", "unread", "received")))
    }
    private val older = TodayChatScope.Row("older", 100)
    private val first = TodayChatScope.Row("first", 230)
    private val second = TodayChatScope.Row("second", 400)
    private val today = TodayChatScope.Divider(160, 190, today = true)

    @Test fun yesterdayAndUnanchoredRowsAreExcluded() {
        val rows = listOf(second, older, first)
        assertEquals(listOf(first, second), TodayChatScope.verifiedRows(rows, listOf(today), emptySet()))
        assertEquals(emptyList<TodayChatScope.Row>(), TodayChatScope.verifiedRows(rows, emptyList(), emptySet()))
    }

    @Test fun forwardScrollRequiresAUniqueOverlap() {
        assertEquals(listOf(first, second), TodayChatScope.verifiedRows(listOf(older, first, second), emptyList(), setOf("first")))
        assertEquals(emptyList<TodayChatScope.Row>(), TodayChatScope.verifiedRows(
            listOf(first, first.copy(top = 260), second), emptyList(), setOf("first")
        ))
        assertEquals(listOf(first), TodayChatScope.verifiedRows(
            listOf(first, second), listOf(TodayChatScope.Divider(300, 320, today = false)), setOf("first")
        ))
    }
}
