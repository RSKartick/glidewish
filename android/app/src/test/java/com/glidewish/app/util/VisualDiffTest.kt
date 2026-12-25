package com.glidewish.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualDiffTest {
    @Test
    fun identicalFingerprintsHaveNoDifference() {
        val a = intArrayOf(10, 20, 30, 40)
        assertEquals(0f, VisualDiff.meanAbsDiff(a, a.copyOf()), 0.001f)
        assertFalse(VisualDiff.changed(a, a.copyOf()))
    }

    @Test
    fun missingOrMismatchedFingerprintsAreNotChanges() {
        assertEquals(0f, VisualDiff.meanAbsDiff(null, intArrayOf(1, 2)), 0.001f)
        assertFalse(VisualDiff.changed(intArrayOf(1), intArrayOf(1, 2)))
    }

    @Test
    fun largeSwapCountsAsVisualChange() {
        val a = IntArray(16) { 20 }
        val b = IntArray(16) { 120 }
        assertEquals(100f, VisualDiff.meanAbsDiff(a, b), 0.001f)
        assertTrue(VisualDiff.changed(a, b))
    }
}
