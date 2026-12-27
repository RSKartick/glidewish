package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class ChatChecksTest {
    @Test fun batchPlansAllExactTargetsBeforeDeletingAny() {
        val bye = Bubble("Bye", 600, 640)
        val visible = mapOf("Hi" to listOf(old, recent), "Bye" to listOf(bye))
        val hi = ChatChecks.DeleteTarget("Hi", "NEWEST")
        val exactBye = ChatChecks.DeleteTarget("Bye", "UNIQUE")
        assertTrue(ChatChecks.canPlanDeletes(listOf(hi, exactBye), visible))
        assertTrue(ChatChecks.canPlanDeletes(listOf(hi, hi), visible))
        assertFalse(ChatChecks.canPlanDeletes(listOf(hi, hi, hi), visible))
        assertFalse(ChatChecks.canPlanDeletes(listOf(hi, exactBye, exactBye), visible))
        assertFalse(ChatChecks.canPlanDeletes(listOf(hi.copy(order = "UNIQUE"), exactBye), visible))
    }

    @Test fun duplicateDeletionRequiresTheSameSurvivingRows() {
        assertTrue(ChatChecks.localDeleteVerified(2, 1, true, false, remainingRowsMatch = true))
        assertFalse(ChatChecks.localDeleteVerified(2, 1, true, false, remainingRowsMatch = false))
        assertFalse(ChatChecks.localDeleteVerified(2, 0, true, false, remainingRowsMatch = true))
    }

    @Test fun sameOlderSelectionRemainsValidAfterTheViewportMoves() {
        val shifted = old.copy(top = 98, bottom = 152, selected = true)
        assertTrue(ChatChecks.sameSelectedMessage(old.text, shifted, sameRow = true))
        assertFalse(ChatChecks.sameSelectedMessage(old.text, shifted, sameRow = false))
        assertFalse(ChatChecks.sameSelectedMessage(old.text, shifted.copy(selected = false), sameRow = true))
        assertFalse(ChatChecks.sameSelectedMessage(old.text, shifted.copy(text = "Different"), sameRow = true))
        assertFalse(ChatChecks.sameSelectedMessage(old.text, null, sameRow = true))
    }

    @Test fun toolbarOnlySelectionNeedsOneCountAndTheSameVisibleRow() {
        val after = recent.copy(top = 440, bottom = 505)
        assertTrue(ChatChecks.hasSingleSelectionCount(listOf("1", "1 selected", "Delete")))
        assertFalse(ChatChecks.hasSingleSelectionCount(listOf("Delete")))
        assertFalse(ChatChecks.hasSingleSelectionCount(listOf("2 selected", "Delete")))
        assertFalse(ChatChecks.hasSingleSelectionCount(listOf("1", "2 selected")))
        assertEquals(after, ChatChecks.toolbarSelection(listOf(recent), listOf(after), true, true))
        assertNull(ChatChecks.toolbarSelection(listOf(recent), listOf(after), false, true))
        assertNull(ChatChecks.toolbarSelection(listOf(recent), listOf(after), true, false))
        assertNull(ChatChecks.toolbarSelection(listOf(old, recent), listOf(after), true, true))
        assertNull(ChatChecks.toolbarSelection(listOf(recent), listOf(after, old), true, true))
        assertNull(ChatChecks.toolbarSelection(listOf(recent), listOf(after.copy(text = "Other")), true, true))
    }

    @Test fun toolbarAndKeyboardReflowCanMoveRowsByDifferentAmounts() {
        val movedOld = old.copy(top = 150, bottom = 205)
        val movedRecent = recent.copy(top = 410, bottom = 470)
        val before = listOf(old, recent)
        assertEquals(movedRecent, ChatChecks.selectionAfter(before,
            listOf(movedOld, movedRecent.copy(selected = true)), recent, sameRow = true))
        assertNull(ChatChecks.selectionAfter(before,
            listOf(movedOld.copy(selected = true), movedRecent), recent, sameRow = true))
    }

    @Test fun deletionVerificationNeedsOneExactMatchAndReturnToComposer() {
        assertTrue(ChatChecks.localDeleteVerified(1, 0, composerPresent = true, deleteVisible = false))
        assertFalse(ChatChecks.localDeleteVerified(2, 1, composerPresent = true, deleteVisible = false))
        assertFalse(ChatChecks.localDeleteVerified(1, 0, composerPresent = false, deleteVisible = false))
        assertFalse(ChatChecks.localDeleteVerified(1, 0, composerPresent = true, deleteVisible = true))
        assertFalse(ChatChecks.localDeleteVerified(1, 1, composerPresent = true, deleteVisible = false))
    }

    @Test fun shiftedSelectionKeepsSameBubbleAndDuplicateOrder() {
        val before = listOf(old, recent)
        val after = before.map { it.copy(top = it.top + 70, bottom = it.bottom + 70, selected = it == recent) }
        assertEquals(after.last().copy(selected = false), ChatChecks.selectionAfter(before, after, recent, true))
        assertNull(ChatChecks.selectionAfter(before, after, recent, false))
        assertNull(ChatChecks.selectionAfter(before, after, old, true))
        assertNull(ChatChecks.selectionAfter(before, after.drop(1), recent, true))
        assertNull(ChatChecks.selectionAfter(before, after.map { it.copy(selected = true) }, recent, true))
    }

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
