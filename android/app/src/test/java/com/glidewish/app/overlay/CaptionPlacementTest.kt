package com.glidewish.app.overlay

import org.junit.Assert.*
import org.junit.Test

class CaptionPlacementTest {
    private val safe = Area(12, 48, 348, 530)

    @Test fun followsTargetAndAvoidsControlBelow() {
        val focus = Area(140, 230, 220, 290)
        val control = Area(0, 290, 360, 360)
        val scene = CaptionScene(focus, listOf(control))
        val box = requireNotNull(CaptionPlacement.choose(safe, 180, 44, scene, null, null))
        assertEquals(focus.top, box.bottom)
        assertEquals(focus.x, box.x)
    }

    @Test fun movesWhenContentOrStopAppears() {
        val original = requireNotNull(CaptionPlacement.choose(safe, 240, 60, CaptionScene(), null, null))
        val stop = Area(100, 380, 250, 470)
        val next = requireNotNull(CaptionPlacement.choose(safe, 240, 60,
            CaptionScene(content = listOf(original)), stop, original))
        assertEquals(0L, original.overlap(next))
        assertEquals(0L, stop.overlap(next))
        assertTrue(next.top >= safe.top && next.bottom <= safe.bottom)
    }

    @Test fun respectsKeyboardAndHidesIfNoRoom() {
        val short = Area(12, 44, 340, 140)
        val box = requireNotNull(CaptionPlacement.choose(short, 200, 54, CaptionScene(), null, null))
        assertTrue(box.bottom <= short.bottom)
        assertNull(CaptionPlacement.choose(short, 200, 100, CaptionScene(), null, null))
        assertNull(CaptionPlacement.choose(short, 200, 54, CaptionScene(short), null, null))
    }
}
