package com.glidewish.app.service

import org.junit.Assert.*
import org.junit.Test

class LiveControlTest {
    @Test fun pauseStopsAudioVideoAndActionsUntilResume() {
        val input = LiveInput()
        input.paused = true
        assertFalse(input.listen(acting = true, playback = false, echoCancelled = true, tail = false))
        assertFalse(input.sharesScreen)
        assertFalse(input.acceptsTools)
        input.muted = true
        input.paused = false
        assertTrue(input.acceptsTools)
        assertTrue(input.sharesScreen)
        assertFalse(input.voice)
    }

    @Test fun openingTheEditorStopsToolsAlongWithAudioAndVideo() {
        val input = LiveInput()
        input.typing = true
        assertFalse(input.voice)
        assertFalse(input.sharesScreen)
        assertFalse(input.acceptsTools)
        input.typing = false
        assertTrue(input.acceptsTools)
    }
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
