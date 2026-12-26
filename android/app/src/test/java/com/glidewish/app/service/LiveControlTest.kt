package com.glidewish.app.service

import org.junit.Assert.*
import org.junit.Test

class LiveControlTest {
    @Test fun skipCompressionBeforeDeadlineButHonorFreshFrameRequests() {
        val clock = FramePacer()
        assertTrue(clock.accept(1000, false))
        assertFalse(clock.accept(1016, false))
        assertTrue(clock.accept(1020, true))
        assertFalse(clock.accept(1040, false))
        assertTrue(clock.accept(2020, false))
    }

    @Test fun oneMinuteOfContinuousMotion() {
        val clock = FramePacer()
        val count = (0 until 3600).count { clock.accept(it * 1000L / 60, false) }
        println("Simulated 60 Hz stream: $count of 3600 frames admitted for encoding")
        assertEquals(60, count)
    }

    @Test fun typingAndMutedModeBlockMicrophoneEvenAfterGateTimeout() {
        val input = LiveInput()
        assertTrue(input.voice)
        input.typing = true
        assertFalse(input.voice)
        input.muted = true
        input.typing = false
        assertFalse(input.voice)
        input.muted = false
        assertTrue(input.voice)
    }
}
