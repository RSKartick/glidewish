package com.glidewish.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedControlTest {
    private val control = ControlIdentity("example.app", 4, 7, "Button", "", "Open", Box(0, 0, 20, 20))

    @Test fun sameLabelControlsGetDistinctIdsAndOldIdsExpire() {
        val selection = ControlSelection()
        val moved = control.copy(source = 8, bounds = Box(20, 0, 40, 20))
        val observed = selection.publish(listOf(control, moved))
        assertEquals(control, selection.lookup(observed[0].first))
        assertEquals(moved, selection.lookup(observed[1].first))
        assertNotEquals(observed[0].first, observed[1].first)
        val refreshed = selection.publish(listOf(moved)).single().first
        assertNull(selection.lookup(observed[1].first))
        assertEquals(moved, selection.lookup(refreshed))
        selection.clear()
        assertNull(selection.lookup(refreshed))
    }

    @Test fun verifiesEverySegmentBeforeDrawing() {
        val canvas = Box(0, 0, 200, 200)
        val toolbar = Box(80, 80, 120, 110)
        val diagonal = listOf(ScreenPoint(20, 20), ScreenPoint(180, 180))
        val around = listOf(ScreenPoint(20, 20), ScreenPoint(160, 40), ScreenPoint(180, 180))
        assertTrue(StrokePlan.fits(diagonal, canvas, emptyList()))
        assertTrue(StrokePlan.fits(around, canvas, listOf(toolbar)))
        assertFalse(StrokePlan.fits(diagonal, canvas, listOf(toolbar)))
        assertFalse(StrokePlan.fits(around + ScreenPoint(200, 200), canvas, emptyList()))
        assertFalse(StrokePlan.fits(List(2) { ScreenPoint(90, 90) }, canvas, emptyList()))
        assertTrue(StrokePlan.crosses(ScreenPoint(10, 80), ScreenPoint(180, 80), toolbar))
    }

    @Test fun acceptsNormalizedCoordinatesWithinThePhysicalDisplay() {
        assertEquals(ScreenPoint(1079, 2399), ScreenPosition(1000f, 1000f).pixels(1080, 2400))
        assertNull(ScreenPosition(Float.NaN, 50f).pixels(1080, 2400))
        assertNull(ScreenPosition(400f, 1000.01f).pixels(1080, 2400))
        assertNull(ScreenPosition(0f, 50f).pixels(0, 2400))
    }

    @Test fun longStrokesGetMoreInputSamplesWithoutUnboundedDuration() {
        val start = ScreenPoint(0, 0)
        val tiny = listOf(start, ScreenPoint(10, 10))
        val triangle = listOf(start, ScreenPoint(300, 900), ScreenPoint(600, 0), start)
        assertEquals(280L, StrokePlan.durationMs(tiny, 2.5f))
        assertTrue(StrokePlan.durationMs(triangle, 2.5f) >= 1_800L)
        assertEquals(4_000L, StrokePlan.durationMs(triangle + triangle + triangle, 2.5f))
    }
}
