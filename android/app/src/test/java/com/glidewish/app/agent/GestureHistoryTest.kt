package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class GestureHistoryTest {
    private val mint = HoldTarget("example", "Mint", 240f, 300f)

    @Test fun delayedReopenCannotReplayHoldAndScroll() {
        val history = GestureHistory()
        history.held(mint)
        history.scrolled("example")
        // Another observation or open_app does not start a new request.
        assertTrue(history.blockHold(mint.copy(x = 249f)))
        assertTrue(history.replayDetected)
        assertFalse(GestureHistory().blockHold(mint))
    }

    @Test fun deliberateScrollingAndDifferentControlsStillWork() {
        val history = GestureHistory()
        history.held(mint)
        repeat(5) { history.scrolled("example") }
        assertFalse(history.blockHold(mint.copy(app = "other")))
        assertFalse(history.blockHold(mint.copy(label = "Pine")))
        assertFalse(history.blockHold(mint.copy(y = 600f)))
        assertFalse(history.replayDetected)
    }

    @Test fun unrelatedScrollDoesNotFreezeRequest() {
        val history = GestureHistory()
        history.held(mint)
        history.scrolled("other")
        assertTrue(history.blockHold(mint))
        assertFalse(history.replayDetected)
    }
}
