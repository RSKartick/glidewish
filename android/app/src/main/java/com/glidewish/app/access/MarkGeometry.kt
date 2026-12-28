package com.glidewish.app.access

/**
 * Pure geometry for choosing where the arrow and note marks are anchored. The candidate
 * lists mirror the inline selection that markControl used before, so the default mark
 * placement is unchanged and stays unit-testable.
 */
internal object MarkGeometry {

    /** First candidate inside [screen] for which [visible] is true, in priority order. */
    fun arrowApproach(
        bounds: Box, screen: Box, pad: Int, visible: (Int, Int) -> Boolean,
    ): ScreenPoint? {
        if (bounds.isEmpty || screen.isEmpty) return null
        val candidates = listOf(
            bounds.centerX to bounds.top - pad,
            bounds.left - pad to bounds.centerY,
            bounds.right + pad to bounds.centerY,
            bounds.centerX to bounds.bottom + pad,
        )
        return candidates.firstOrNull { (x, y) -> screen.contains(x, y) && visible(x, y) }
            ?.let { (x, y) -> ScreenPoint(x, y) }
    }

    /** First candidate inside [screen] for which [visible] is true, in priority order. */
    fun noteAnchor(
        bounds: Box, screen: Box, gap: Int, visible: (Int, Int) -> Boolean,
    ): ScreenPoint? {
        if (bounds.isEmpty || screen.isEmpty) return null
        val candidates = listOf(
            bounds.left to bounds.top - gap,
            bounds.left to bounds.bottom + gap / 4,
            bounds.left to bounds.top,
        )
        return candidates.firstOrNull { (x, y) -> screen.contains(x, y) && visible(x, y) }
            ?.let { (x, y) -> ScreenPoint(x, y) }
    }
}
