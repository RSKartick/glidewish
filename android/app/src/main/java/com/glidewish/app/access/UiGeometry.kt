package com.glidewish.app.access

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Integer screen rectangle in pixels. Pure Kotlin so geometry stays unit-testable. */
internal data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height
    val centerX: Int get() = left + width / 2
    val centerY: Int get() = top + height / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom

    fun intersect(other: Box): Box? {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (l < r && t < b) Box(l, t, r, b) else null
    }

    fun clamp(x: Int, y: Int): Pair<Int, Int> = Pair(
        x.coerceIn(left, (right - 1).coerceAtLeast(left)),
        y.coerceIn(top, (bottom - 1).coerceAtLeast(top)),
    )

    /** Euclidean distance from a point to the nearest pixel inside this rectangle. */
    fun distanceTo(x: Int, y: Int): Float {
        val dx = when {
            x < left -> (left - x).toFloat()
            x >= right -> (x - right + 1).toFloat()
            else -> 0f
        }
        val dy = when {
            y < top -> (top - y).toFloat()
            y >= bottom -> (y - bottom + 1).toFloat()
            else -> 0f
        }
        return sqrt(dx * dx + dy * dy)
    }

    fun edgeClearance(x: Int, y: Int): Int =
        minOf(x - left, right - 1 - x, y - top, bottom - 1 - y)
}

internal data class ScrollSegment(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val durationMs: Long,
)

/**
 * Pure geometry for accurate touch targeting. The accessibility service converts node bounds
 * into [Box] values and uses these helpers so the decisions are deterministic and testable.
 */
internal object UiGeometry {
    private val centerOut = intArrayOf(4, 3, 5, 2, 6, 1, 7)

    /**
     * Pick a tap point inside [target]. When [preferCenter] is true (buttons, icons, tabs),
     * choose the interior point farthest from the edges that does not fall inside an
     * overlapping [obstacles] control. Otherwise keep [rawX]/[rawY] clamped inside the
     * target (maps, canvases, text, sliders, large rows).
     */
    fun tapPoint(
        target: Box,
        screen: Box,
        rawX: Int? = null,
        rawY: Int? = null,
        preferCenter: Boolean = true,
        obstacles: List<Box> = emptyList(),
    ): Pair<Int, Int>? {
        val clipped = target.intersect(screen) ?: return null
        val relevant = obstacles.mapNotNull { it.intersect(clipped) }
        if (!preferCenter && rawX != null && rawY != null) {
            val point = clipped.clamp(rawX, rawY)
            return point.takeUnless { relevant.any { it.contains(point.first, point.second) } }
        }
        if (relevant.isEmpty()) return clipped.centerX to clipped.centerY
        // Leave a margin on both sides of the tap, including along occluding controls.
        var best: Pair<Int, Int>? = null
        var bestScore = max(1, min(clipped.width, clipped.height) / 12 - 1)
        for (fx in centerOut) for (fy in centerOut) {
            val x = clipped.left + clipped.width * fx / 8
            val y = clipped.top + clipped.height * fy / 8
            var score = clipped.edgeClearance(x, y)
            for (box in relevant) {
                if (score <= bestScore) break
                val gapX = max(box.left - x - 1, x - box.right)
                val gapY = max(box.top - y - 1, y - box.bottom)
                score = min(score, max(gapX, gapY))
            }
            if (score > bestScore) {
                bestScore = score
                best = x to y
            }
        }
        return best
    }

    /**
     * Nearest compact clickable control within [tolerancePx], or null when none is close
     * enough or two controls are almost equally close (a gap between adjacent buttons).
     */
    fun nearestCompactControl(
        x: Int,
        y: Int,
        controls: List<Box>,
        screen: Box,
        tolerancePx: Float,
    ): Box? {
        val maxArea = (screen.area * 0.12f).toLong().coerceAtLeast(1L)
        val maxWidth = (screen.width * 0.65f).toInt()
        val maxHeight = (screen.height * 0.22f).toInt()
        var best: Box? = null
        var bestDist = Float.MAX_VALUE
        var secondDist = Float.MAX_VALUE
        for (c in controls) {
            if (c.intersect(screen) == null || c.isEmpty || c.area > maxArea || c.width > maxWidth || c.height > maxHeight) continue
            val d = c.distanceTo(x, y)
            if (d > tolerancePx) continue
            if (d < bestDist) {
                secondDist = bestDist
                bestDist = d
                best = c
            } else if (d < secondDist) {
                secondDist = d
            }
        }
        val chosen = best ?: return null
        if (bestDist == 0f) return chosen.takeIf { secondDist > 0f }
        if (secondDist - bestDist < max(8f, bestDist * 0.35f)) return null
        return chosen
    }

    /** Compact control heuristic: buttons, icons, tabs; not maps/canvases/full-screen views. */
    fun isCompactControl(bounds: Box, screen: Box): Boolean {
        if (bounds.isEmpty) return false
        val areaFraction = bounds.area.toFloat() / screen.area.coerceAtLeast(1L).toFloat()
        return areaFraction <= 0.35f && bounds.width <= screen.width * 0.85f && bounds.height <= screen.height * 0.35f
    }

    /**
     * Compute a swipe segment inside [container] (or the safe content area when the container
     * is missing/too small). [direction] is the finger direction: UP/DOWN/LEFT/RIGHT.
     */
    fun scrollSegment(
        direction: String,
        screen: Box,
        container: Box? = null,
        imeTop: Int = 0,
        density: Float = 3f,
    ): ScrollSegment? {
        val dir = direction.trim().uppercase(Locale.ROOT)
        val vertical = dir == "UP" || dir == "DOWN"
        val horizontal = dir == "LEFT" || dir == "RIGHT"
        if (!vertical && !horizontal) return null
        val topInset = max((28f * density).toInt(), (screen.height * 0.025f).toInt())
        val bottomInset = max((36f * density).toInt(), (screen.height * 0.03f).toInt())
        val contentBottom = if (imeTop > 0) min(screen.bottom, imeTop) else screen.bottom
        val fallback = Box(screen.left, screen.top + topInset, screen.right, contentBottom - bottomInset)
        val c = if (container == null) fallback else container.intersect(fallback) ?: return null
        if (c.width < 8 || c.height < 8) return null
        val marginX = (c.width * 0.12f).toInt().coerceAtLeast(4)
        val marginY = (c.height * 0.12f).toInt().coerceAtLeast(4)
        val inner = Box(c.left + marginX, c.top + marginY, c.right - marginX, c.bottom - marginY)
        if (inner.width < 4 || inner.height < 4) return null
        val x1: Int
        val y1: Int
        val x2: Int
        val y2: Int
        when (dir) {
            "UP" -> {
                x1 = inner.centerX
                y1 = inner.top + (inner.height * 0.78f).toInt()
                x2 = inner.centerX
                y2 = inner.top + (inner.height * 0.22f).toInt()
            }
            "DOWN" -> {
                x1 = inner.centerX
                y1 = inner.top + (inner.height * 0.22f).toInt()
                x2 = inner.centerX
                y2 = inner.top + (inner.height * 0.78f).toInt()
            }
            "LEFT" -> {
                x1 = inner.left + (inner.width * 0.78f).toInt()
                y1 = inner.centerY
                x2 = inner.left + (inner.width * 0.22f).toInt()
                y2 = inner.centerY
            }
            else -> {
                x1 = inner.left + (inner.width * 0.22f).toInt()
                y1 = inner.centerY
                x2 = inner.left + (inner.width * 0.78f).toInt()
                y2 = inner.centerY
            }
        }
        val distance = if (vertical) abs(y2 - y1) else abs(x2 - x1)
        if (distance < 4) return null
        val duration = (220f + distance * 0.08f).toInt().coerceIn(220, 380).toLong()
        return ScrollSegment(x1, y1, x2, y2, duration)
    }

    /** Choose the scrollable container that best matches the scroll direction. */
    fun pickScrollContainer(candidates: List<Box>, direction: String, screen: Box): Box? {
        val dir = direction.trim().uppercase(Locale.ROOT)
        val vertical = dir == "UP" || dir == "DOWN"
        val horizontal = dir == "LEFT" || dir == "RIGHT"
        if (!vertical && !horizontal) return null
        val minArea = (screen.area * 0.04f).toLong().coerceAtLeast(1L)
        var best: Box? = null
        var bestScore = 0f
        for (c in candidates) {
            val clipped = c.intersect(screen) ?: continue
            if (clipped.area < minArea) continue
            val along = if (vertical) clipped.height else clipped.width
            val across = if (vertical) clipped.width else clipped.height
            // A narrow carousel is often nested inside a much larger vertical list.
            val sameAxis = along >= across
            val score = clipped.area.toFloat() + if (sameAxis) screen.area.toFloat() else 0f
            if (score > bestScore) {
                bestScore = score
                best = clipped
            }
        }
        return best
    }
}
