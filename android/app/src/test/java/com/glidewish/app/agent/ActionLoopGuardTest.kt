package com.glidewish.app.agent

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ActionLoopGuardTest {
    @Test fun identicalButtonCanAdvanceTwoDifferentStatesInTheSameWindow() {
        val guard = ActionLoopGuard()
        val next = mapOf("text" to "Next")
        guard.record("tap_text", next, now = 100L, window = 3, state = 101)
        assertNotNull(guard.blockReason("tap_text", next, now = 200L, window = 3, state = 101))
        assertNull(guard.blockReason("tap_text", next, now = 200L, window = 3, state = 102))
    }

    @Test fun nearbyDistinctButtonsAndVerifiedCalculatorProgressCanContinue() {
        val guard = ActionLoopGuard()
        val zero = mapOf("x" to 480, "y" to 820)
        val equals = mapOf("x" to 515, "y" to 820)
        guard.record("tap", zero, now = 100L, window = 3, state = 101)
        assertNull(guard.blockReason("tap", equals, now = 200L, window = 3, state = 101))
        assertNull(guard.blockReason("tap", zero, now = 200L, window = 3, state = 102))
    }

    @Test fun cameraFlipRemainsProtectedAcrossVisualUpdates() {
        val guard = ActionLoopGuard()
        val flip = mapOf("text" to "Switch camera")
        guard.record("tap_text", flip, now = 100L, state = 101)
        assertNotNull(guard.blockReason("tap_text", flip, now = 200L, state = 102))
    }
    @Test fun newWindowCanUseSamePointButDoesNotResetTheOldGuard() {
        val guard = ActionLoopGuard()
        val point = mapOf("x" to 900, "y" to 800)
        guard.record("tap", point, 100L, window = 3)
        assertNull(guard.blockReason("tap", point, 400L, window = 4))
        assertNotNull(guard.blockReason("tap", point, 500L, window = 3))
        assertNotNull(guard.blockReason("tap", point, 600L))
    }
    @Test
    fun sameTapTextIsBlockedWithinWindow() {
        val guard = ActionLoopGuard(windowMs = 8000L)
        guard.record("tap_text", mapOf("text" to "Switch camera"), now = 1000L)
        assertNotNull(guard.blockReason("tap_text", mapOf("text" to "switch camera"), now = 2500L))
        assertNull(guard.blockReason("tap_text", mapOf("text" to "Cart"), now = 2500L))
    }

    @Test
    fun repeatIsAllowedAfterWindowOrClear() {
        val guard = ActionLoopGuard(windowMs = 8000L)
        guard.record("tap_text", mapOf("text" to "Cart"), now = 1000L)
        assertNull(guard.blockReason("tap_text", mapOf("text" to "Cart"), now = 9500L))
        guard.record("tap_text", mapOf("text" to "Cart"), now = 10_000L)
        guard.clear()
        assertNull(guard.blockReason("tap_text", mapOf("text" to "Cart"), now = 10_500L))
    }

    @Test
    fun tapTextPointBlocksNearbyRawTap() {
        val guard = ActionLoopGuard(windowMs = 8000L)
        guard.record("tap_text", mapOf("text" to "Switch camera"), now = 1000L, point = 880f to 860f)
        assertNotNull(guard.blockReason("tap", mapOf("x" to 885, "y" to 855), now = 2000L))
        assertNull(guard.blockReason("tap", mapOf("x" to 420, "y" to 860), now = 2000L))
    }

    @Test
    fun scrollingAndNavigationKeysStayRepeatable() {
        val guard = ActionLoopGuard(windowMs = 8000L)
        guard.record("scroll", mapOf("direction" to "UP", "times" to 1), now = 1000L)
        guard.record("swipe", mapOf("x1" to 500, "y1" to 800, "x2" to 500, "y2" to 200), now = 1100L)
        guard.record("press_key", mapOf("key" to "BACK"), now = 1200L)
        assertNull(guard.blockReason("scroll", mapOf("direction" to "UP", "times" to 1), now = 1500L))
        assertNull(guard.blockReason("swipe", mapOf("x1" to 500, "y1" to 800, "x2" to 500, "y2" to 200), now = 1600L))
        assertNull(guard.blockReason("press_key", mapOf("key" to "BACK"), now = 1700L))
    }

    @Test
    fun statefulKeyRepeatIsBlocked() {
        val guard = ActionLoopGuard(windowMs = 8000L)
        guard.record("press_key", mapOf("key" to "MEDIA_PLAY_PAUSE"), now = 1000L)
        assertNotNull(guard.blockReason("press_key", mapOf("key" to "media_play_pause"), now = 2000L))
    }
}
