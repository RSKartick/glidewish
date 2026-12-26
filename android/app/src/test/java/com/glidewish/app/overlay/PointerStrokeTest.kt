package com.glidewish.app.overlay

import org.junit.Assert.*
import org.junit.Test

class PointerStrokeTest {
    @Test fun swipeTracksFingerAndFadesAtDestination() {
        val s = PointerStroke(100f, 600f, 300f, 100f, 260)
        assertEquals(200f, s.x(130), 0.01f)
        assertEquals(350f, s.y(130), 0.01f)
        assertEquals(100f, s.y(390), 0.01f)
        assertTrue(s.opacity(390) in 0.1f..0.9f)
        assertEquals(0f, s.opacity(s.end), 0f)
    }

    @Test fun secondTapWaitsAndHoldStaysVisible() {
        val s = PointerStroke(70f, 50f, duration = 600, start = 150)
        assertEquals(0f, s.opacity(149), 0f)
        assertEquals(1f, s.opacity(740), 0f)
        assertEquals(70f, s.x(750), 0f)
    }
}
