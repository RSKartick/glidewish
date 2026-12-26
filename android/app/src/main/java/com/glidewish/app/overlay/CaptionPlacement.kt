package com.glidewish.app.overlay

import kotlin.math.abs

internal data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2

    fun overlap(other: Area): Long =
        (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0).toLong() *
            (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0)
}

internal data class CaptionScene(
    val target: Area? = null,
    val controls: List<Area> = emptyList(),
    val content: List<Area> = emptyList(),
    val keyboard: Int = 0
)

internal object CaptionPlacement {
    // Prefer clear space near the last interaction. Never cover the target or Stop.
    fun choose(safe: Area, w: Int, h: Int, scene: CaptionScene, stop: Area?, previous: Area?): Area? {
        if (w <= 0 || h <= 0 || safe.right - safe.left < w || safe.bottom - safe.top < h) return null
        val focus = scene.target
        val maxX = safe.right - w
        val maxY = safe.bottom - h
        val xs = mutableSetOf(safe.left, safe.x - w / 2, maxX)
        val ys = (0..10).mapTo(mutableSetOf()) { safe.top + (maxY - safe.top) * it / 10 }
        if (focus != null) {
            xs.addAll(listOf(focus.x - w / 2, focus.left - w, focus.right))
            ys.addAll(listOf(focus.top - h, focus.bottom, focus.y - h / 2))
        }
        previous?.let { xs.add(it.left); ys.add(it.top) }
        val idealX = focus?.x ?: safe.x
        val idealY = focus?.y ?: safe.bottom
        var best: Area? = null
        var lowest = Double.POSITIVE_INFINITY
        for (x in xs) for (y in ys) {
            if (x !in safe.left..maxX || y !in safe.top..maxY) continue
            val box = Area(x, y, x + w, y + h)
            if (stop != null && box.overlap(stop) > 0) continue
            if (focus != null && box.overlap(focus) > 0) continue
            val covered = scene.controls.sumOf { box.overlap(it) } * 5 + scene.content.sumOf { box.overlap(it) }
            val distance = abs(box.x - idealX) + abs(box.y - idealY)
            val movement = if (previous == null) 0 else abs(x - previous.left) + abs(y - previous.top)
            val score = covered * 40.0 + distance + movement * 0.35
            if (score < lowest) {
                lowest = score
                best = box
            }
        }
        return best
    }
}
