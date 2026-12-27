package com.glidewish.app.agent

import kotlinx.coroutines.delay

internal object OutcomeChecks {
    /** Poll observations only. A redraw can briefly expose a value that the app rejects. */
    suspend fun <T : Any> stable(
        expected: T,
        attempts: Int = 8,
        pause: suspend () -> Unit = { delay(120L) },
        read: () -> T?,
    ): Boolean {
        var previousMatch = false
        repeat(attempts) {
            if (it > 0) pause()
            val match = read() == expected
            if (match && previousMatch) return true
            previousMatch = match
        }
        return false
    }

    fun canPaste(before: String?, after: String?, sameFocusedField: Boolean) =
        sameFocusedField && before == "" && after == ""

    fun status(ok: Boolean, verified: Boolean, changed: Boolean?) = when {
        !ok -> "failed"
        verified -> "verified"
        changed == true -> "observed_change"
        else -> "unverified"
    }
}
