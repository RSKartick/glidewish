package com.glidewish.app.service

import kotlinx.coroutines.delay

internal enum class FrameDecision { HOLD, PRIVATE, SHARE }

/** Only a stable, safe pair may share pixels. Debounce the notice, never the protection. */
internal class FramePrivacyGate {
    private var blockedSince: Long? = null

    fun evaluate(now: Long, reviewing: Boolean, stable: Boolean, blocked: Boolean): FrameDecision {
        if (reviewing || !stable) {
            blockedSince = null
            return FrameDecision.HOLD
        }
        if (!blocked) {
            blockedSince = null
            return FrameDecision.SHARE
        }
        val start = blockedSince ?: now.also { blockedSince = it }
        return if (now - start >= 350L) FrameDecision.PRIVATE else FrameDecision.HOLD
    }
}

internal enum class ReviewState { PENDING, CHANGED, MATCH }

internal suspend fun awaitReviewReturn(
    pause: suspend () -> Unit = { delay(80L) },
    read: () -> ReviewState
): Boolean {
    var previousMatch = false
    repeat(12) {
        pause()
        when (read()) {
            ReviewState.CHANGED -> return false
            ReviewState.PENDING -> previousMatch = false
            ReviewState.MATCH -> {
                if (previousMatch) return true
                previousMatch = true
            }
        }
    }
    return false
}

/** A closing dialog can leave Android without a readable active window for a few frames. */
internal suspend fun awaitVisibleFeedback(
    pause: suspend () -> Unit = { delay(100L) },
    hidden: () -> Boolean
): Boolean {
    repeat(4) {
        if (!hidden()) return true
        pause()
    }
    return !hidden()
}
