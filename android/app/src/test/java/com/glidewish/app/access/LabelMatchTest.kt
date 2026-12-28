package com.glidewish.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelMatchTest {
    @Test fun foldsAccentsCaseAndCompatibilityForms() {
        assertEquals(1000, LabelMatch.score("Café", "cafe"))
        assertEquals(1000, LabelMatch.score("CAFÉ", "café"))
        assertEquals(960, LabelMatch.score("Wi‑Fi", "wifi"))
        assertEquals(1000, LabelMatch.score("Ｆｕｌｌｗｉｄｔｈ", "fullwidth"))
        assertEquals(1000, LabelMatch.score("Paramètres", "parametres"))
        assertEquals(0, LabelMatch.score("कल", "कील"))
    }

    @Test fun rankingPrefersClickableCompactControlsAndReportsConfidence() {
        val plain = LabelMatch.adjustScore(
            1000, clickable = false, selfClickable = false, toggleLike = false,
            helper = false, areaFraction = 0.01f,
        )
        val clickable = LabelMatch.adjustScore(
            1000, clickable = true, selfClickable = true, toggleLike = false,
            helper = false, areaFraction = 0.01f,
        )
        assertTrue(clickable > plain)
        val large = LabelMatch.adjustScore(
            1000, clickable = true, selfClickable = true, toggleLike = false,
            helper = false, areaFraction = 0.5f,
        )
        assertTrue(clickable > large)
        val helper = LabelMatch.adjustScore(
            1000, clickable = true, selfClickable = true, toggleLike = false,
            helper = true, areaFraction = 0.01f,
        )
        assertTrue(clickable > helper)
        val toggle = LabelMatch.adjustScore(
            960, clickable = true, selfClickable = true, toggleLike = true,
            helper = false, areaFraction = 0.01f,
        )
        val row = LabelMatch.adjustScore(
            960, clickable = true, selfClickable = false, toggleLike = false,
            helper = false, areaFraction = 0.01f,
        )
        assertTrue(toggle > row)

        assertEquals(3, LabelMatch.quality(1000, clickable = true))
        assertEquals(2, LabelMatch.quality(1000, clickable = false))
        assertEquals(1, LabelMatch.quality(800, clickable = true))
        assertEquals(100, LabelMatch.confidence(1000))
        assertEquals(80, LabelMatch.confidence(700))
        assertEquals(40, LabelMatch.confidence(320))
        assertEquals(0, LabelMatch.confidence(0))
    }
}
