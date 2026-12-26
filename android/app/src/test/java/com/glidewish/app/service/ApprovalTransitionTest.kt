package com.glidewish.app.service

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ApprovalTransitionTest {
    @Test fun popupAndWindowChangesDoNotTriggerFalsePrivacyNotices() {
        val gate = FramePrivacyGate()
        assertEquals(FrameDecision.HOLD, gate.evaluate(0, true, true, true))
        assertEquals(FrameDecision.HOLD, gate.evaluate(1200, true, true, true))
        assertEquals(FrameDecision.HOLD, gate.evaluate(1300, false, false, false))
        assertEquals(FrameDecision.HOLD, gate.evaluate(1400, false, true, true))
        assertEquals(FrameDecision.SHARE, gate.evaluate(1650, false, true, false))
    }

    @Test fun protectedFramesAreNeverSharedEvenWhileWaitingForConfirmation() {
        val gate = FramePrivacyGate()
        assertEquals(FrameDecision.HOLD, gate.evaluate(100, false, true, true))
        assertEquals(FrameDecision.HOLD, gate.evaluate(200, false, true, true))
        assertEquals(FrameDecision.PRIVATE, gate.evaluate(1200, false, true, true))
        assertEquals(FrameDecision.HOLD, gate.evaluate(1400, false, false, false))
        assertEquals(FrameDecision.SHARE, gate.evaluate(1500, false, true, false))
    }

    @Test fun postTapFeedbackWaitsForTheDialogToClose() = runBlocking {
        var reads = 0
        assertTrue(awaitVisibleFeedback(pause = {}) { ++reads < 4 })
        assertEquals(4, reads)
        assertFalse(awaitVisibleFeedback(pause = {}) { true })
    }

    @Test fun waitForOriginalSelectionAfterAllow() = runBlocking {
        val states = listOf(ReviewState.PENDING, ReviewState.MATCH, ReviewState.PENDING,
            ReviewState.MATCH, ReviewState.MATCH)
        var reads = 0
        assertTrue(awaitReviewReturn(pause = {}) { states[reads++] })
        assertEquals(5, reads)
    }

    @Test fun changedTargetOrUnreadableScreenNeverGetsApproval() = runBlocking {
        var reads = 0
        assertFalse(awaitReviewReturn(pause = {}) {
            if (++reads == 1) ReviewState.CHANGED else ReviewState.MATCH
        })
        assertEquals(1, reads)
        assertFalse(awaitReviewReturn(pause = {}) { ReviewState.PENDING })
    }
}
