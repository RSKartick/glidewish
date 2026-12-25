package com.glidewish.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class CoordinatesTest {
    @Test
    fun mapsNormalizedRangeToScreenPixels() {
        assertEquals(0, Coordinates.toPx(0f, 1080))
        assertEquals(540, Coordinates.toPx(500f, 1080))
        assertEquals(1079, Coordinates.toPx(1000f, 1080))
    }

    @Test
    fun clampsOutOfRangeValues() {
        assertEquals(0, Coordinates.toPx(-50f, 2400))
        assertEquals(2399, Coordinates.toPx(1500f, 2400))
    }
}
