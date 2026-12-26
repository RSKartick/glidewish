package com.glidewish.app.overlay

/** Absolute display pixels and milliseconds shared by gesture dispatch and feedback. */
internal data class PointerStroke(
    val fromX: Float, val fromY: Float,
    val toX: Float = fromX, val toY: Float = fromY,
    val duration: Long = 60, val start: Long = 0
) {
    val moving get() = fromX != toX || fromY != toY
    val end get() = start + duration + 310
    fun progress(ms: Long) = ((ms - start).toFloat() / duration).coerceIn(0f, 1f)
    fun x(ms: Long) = fromX + (toX - fromX) * progress(ms)
    fun y(ms: Long) = fromY + (toY - fromY) * progress(ms)
    fun opacity(ms: Long) = if (ms < start) 0f else ((end - ms) / 310f).coerceIn(0f, 1f)
}
