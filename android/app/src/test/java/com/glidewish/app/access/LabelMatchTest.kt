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

    @Test fun matchesTwoCharacterHanSubstringsBelowExactMatches() {
        val substring = LabelMatch.score("系统设置", "设置")
        assertTrue(substring > 0)
        assertTrue(substring < 1000)
        assertEquals(1000, LabelMatch.score("设置", "设置"))
        assertTrue(LabelMatch.score("高级设置", "设置") > 0)
    }

    @Test fun matchesKanaThroughSubstringAndNormalizedSubstringPaths() {
        assertEquals(1000, LabelMatch.score("メッセージ", "メッセージ"))
        assertTrue(LabelMatch.score("おしらせ", "しら") > 0)
        assertTrue(LabelMatch.score("新メ・モ帳", "メモ") > 0)
        assertEquals(0, LabelMatch.score("新ガイド", "ガ"))
    }

    @Test fun ranksTwoSyllableHangulBelowLatinWholeWordPrefixes() {
        val hangulPrefix = LabelMatch.score("설정 화면", "설정")
        assertTrue(hangulPrefix > 0)
        assertTrue(LabelMatch.score("기기설정", "설정") > 0)
        assertTrue(hangulPrefix < LabelMatch.score("Send message", "send"))
    }

    @Test fun preservesLatinShortQueryAndWholeWordBehavior() {
        assertEquals(0, LabelMatch.score("Sign in", "in"))
        assertEquals(0, LabelMatch.score("Invite", "in"))
        assertEquals(0, LabelMatch.score("Send to all", "Send to Alex"))
        assertEquals(0, LabelMatch.score("Pay", "Pay later"))
        assertTrue(LabelMatch.score("Send", "send") > LabelMatch.score("Send message", "send"))
    }
}
