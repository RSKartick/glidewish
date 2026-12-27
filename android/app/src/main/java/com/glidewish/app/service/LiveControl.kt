package com.glidewish.app.service

/** Single capture-thread clock. Forced post-action frames bypass the periodic interval. */
internal class FramePacer {
    private var next = 0L
    fun accept(now: Long, force: Boolean): Boolean {
        if (!force && now < next) return false
        next = now + 1000L
        return true
    }
}

internal class LiveInput {
    @Volatile var muted = false
    @Volatile var typing = false
    @Volatile var paused = false
    val sharesScreen get() = !paused && !typing
    val voice get() = !muted && sharesScreen
    val acceptsTools get() = sharesScreen

    fun listen(acting: Boolean, playback: Boolean, echoCancelled: Boolean, tail: Boolean) =
        voice && (echoCancelled || (!playback && (acting || !tail)))
}
