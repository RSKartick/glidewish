package com.glidewish.app.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRepeatGuardTest {
    @Test
    fun identicalCallWithinWindowIsDuplicate() {
        val guard = ToolRepeatGuard(windowMs = 1500L)
        val sig = ToolRepeatGuard.signature("swipe", mapOf("x1" to 500, "y1" to 800, "x2" to 500, "y2" to 200))
        guard.record(sig, 1000L)
        assertTrue(guard.isDuplicate(sig, 1500L))
        assertTrue(guard.isDuplicate(sig, 2500L))
        assertFalse(guard.isDuplicate(sig, 2501L))
    }

    @Test
    fun differentArgsOrActionAreNotDuplicates() {
        val guard = ToolRepeatGuard(windowMs = 1500L)
        val a = ToolRepeatGuard.signature("swipe", mapOf("x1" to 500, "y1" to 800, "x2" to 500, "y2" to 200))
        val b = ToolRepeatGuard.signature("swipe", mapOf("x1" to 500, "y1" to 200, "x2" to 500, "y2" to 800))
        val c = ToolRepeatGuard.signature("tap_text", mapOf("text" to "Home"))
        guard.record(a, 1000L)
        assertFalse(guard.isDuplicate(b, 1200L))
        assertFalse(guard.isDuplicate(c, 1200L))
    }

    @Test
    fun signatureIsIndependentOfKeyOrderAndNumberType() {
        val intArgs = mapOf("y1" to 800, "x1" to 500)
        val doubleArgs = mapOf("x1" to 500.0, "y1" to 800.0)
        assertEquals(
            ToolRepeatGuard.signature("swipe", intArgs),
            ToolRepeatGuard.signature("swipe", doubleArgs)
        )
    }

    @Test
    fun clearForgetsRecentActions() {
        val guard = ToolRepeatGuard(windowMs = 1500L)
        val sig = ToolRepeatGuard.signature("tap", mapOf("x" to 10, "y" to 20))
        guard.record(sig, 1000L)
        assertTrue(guard.isDuplicate(sig, 1100L))
        guard.clear()
        assertFalse(guard.isDuplicate(sig, 1100L))
    }
}
