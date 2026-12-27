package com.glidewish.app.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OutcomeChecksTest {
    private fun checkReads(vararg values: String?): Boolean = runBlocking {
        val reads = values.iterator()
        OutcomeChecks.stable("target", values.size, pause = {}) { reads.next() }
    }

    @Test fun waitsThroughLoadingAndTransientChanges() {
        assertTrue(checkReads(null, "old", "target", "old", "target", "target"))
        assertFalse(checkReads("target", null, "target"))
        assertFalse(checkReads("target", "old", "wrong"))
        assertFalse(checkReads("TARGET", "TARGET"))
    }

    @Test fun refusesBlindPasteAndDuplicateSubmission() {
        assertTrue(OutcomeChecks.canPaste("", "", true))
        assertFalse(OutcomeChecks.canPaste("", "partial", true))
        assertFalse(OutcomeChecks.canPaste("draft", "draft", true))
        assertFalse(OutcomeChecks.canPaste("", "", false))
        assertFalse(OutcomeChecks.canPaste("", null, true))
    }

    @Test fun onlyDirectEvidenceVerifiesOutcome() {
        assertEquals("verified", OutcomeChecks.status(true, true, false))
        assertEquals("observed_change", OutcomeChecks.status(true, false, true))
        assertEquals("unverified", OutcomeChecks.status(true, false, false))
        assertEquals("unverified", OutcomeChecks.status(true, false, null))
        assertEquals("failed", OutcomeChecks.status(false, false, true))
    }

    @Test fun sameRequestCannotReplayUnknownTapOrContinueAnUnconfirmedEdit() {
        val history = GestureHistory()
        history.rememberUnverified("window-button")
        assertTrue(history.blocks("window-button"))
        assertFalse(history.blocks("other-button"))
        history.pauseForVerification()
        assertTrue(history.blocks(null))
        assertTrue(history.blocks("other-button"))
        assertFalse(GestureHistory().blocks("window-button"))
    }
}
