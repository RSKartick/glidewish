package com.glidewish.app.access

import com.glidewish.app.util.Coordinates
import kotlin.math.hypot
import kotlin.math.roundToLong

internal data class ScreenPoint(val x: Int, val y: Int)

internal data class ScreenPosition(val x: Float, val y: Float) {
    fun pixels(width: Int, height: Int): ScreenPoint? {
        if (x !in 0f..1000f || y !in 0f..1000f || width < 1 || height < 1) return null
        return ScreenPoint(Coordinates.toPx(x, width), Coordinates.toPx(y, height))
    }
}

internal object StrokePlan {
    fun durationMs(stroke: List<ScreenPoint>, density: Float): Long {
        val length = stroke.zipWithNext().sumOf { (a, b) ->
            hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
        }
        // Android samples the path in time. A long path needs more samples around turns.
        return (length / density * 2.5).roundToLong().coerceIn(280L, 4_000L)
    }

    fun fits(stroke: List<ScreenPoint>, canvas: Box, obstacles: List<Box>): Boolean =
        stroke.size >= 2 && stroke.any { it != stroke[0] } &&
            stroke.all { canvas.contains(it.x, it.y) } &&
            stroke.zipWithNext().none { (a, b) -> obstacles.any { crosses(a, b, it) } }

    // Clip the entire segment to the obstacle, including its edges.
    fun crosses(a: ScreenPoint, b: ScreenPoint, box: Box): Boolean {
        if (box.isEmpty) return false
        var first = 0.0
        var last = 1.0
        fun clip(start: Int, end: Int, min: Int, max: Int): Boolean {
            if (start == end) return start in min..max
            val delta = (end - start).toDouble()
            val near = (min - start) / delta
            val far = (max - start) / delta
            first = maxOf(first, minOf(near, far))
            last = minOf(last, maxOf(near, far))
            return first <= last
        }
        return clip(a.x, b.x, box.left, box.right) && clip(a.y, b.y, box.top, box.bottom)
    }
}
