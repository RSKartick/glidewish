package com.glidewish.app.session

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SessionHandoffTest {
    @After fun finish() = SessionBus.finishSession()

    @Test fun backgroundsOnceAndLeavesTheServiceRunning() {
        SessionBus.startSession()
        assertFalse(SessionBus.consumeBackgroundRequest())
        SessionBus.captureStarted()
        SessionBus.setStatus("Connecting")
        assertTrue(SessionBus.consumeBackgroundRequest())
        assertTrue(SessionBus.state.value.running)
        assertFalse(SessionBus.consumeBackgroundRequest())
    }

    @Test fun failedOrStoppedStartNeverHidesSettings() {
        SessionBus.startSession()
        SessionBus.captureStarted()
        SessionBus.finishSession("Stopped")
        SessionBus.captureStarted()
        assertFalse(SessionBus.consumeBackgroundRequest())
        SessionBus.startSession()
        assertFalse(SessionBus.consumeBackgroundRequest())
    }
}
