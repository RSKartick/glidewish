package com.glidewish.app.util

import kotlin.math.abs

/**
 * Compares two tiny luma fingerprints of the screen to detect purely visual changes
 * (camera preview switching, canvas/video updates) that the accessibility tree cannot see.
 */
object VisualDiff {
    /** Mean absolute luma difference (0..255) or 0 when either fingerprint is missing. */
    fun meanAbsDiff(a: IntArray?, b: IntArray?): Float {
        if (a == null || b == null || a.isEmpty() || a.size != b.size) return 0f
        var total = 0L
        for (i in a.indices) {
            total += abs(a[i] - b[i])
        }
        return total.toFloat() / a.size
    }

    fun changed(a: IntArray?, b: IntArray?, threshold: Float = DEFAULT_THRESHOLD): Boolean =
        meanAbsDiff(a, b) >= threshold

    const val DEFAULT_THRESHOLD = 4f
}
