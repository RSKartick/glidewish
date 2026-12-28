package com.glidewish.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToggleNamesTest {
    @Test fun keepsEnglishAliasBehavior() {
        val wifi = ToggleNames.aliases("wifi")
        assertTrue("wifi" in wifi)
        assertTrue("internet" in wifi)
        assertTrue("wlan" in wifi)
        assertTrue("torch" in ToggleNames.aliases("flashlight"))
        assertTrue("flashlight" in ToggleNames.aliases("torch"))
        assertTrue("bluetooth" in ToggleNames.aliases("bluetooth"))
    }

    @Test fun returnsHindiAndEnglishAliasesForBothQueryLanguages() {
        val hindi = ToggleNames.aliases("वाईफ़ाई")
        assertTrue("wifi" in hindi)
        assertTrue("वाईफ़ाई" in hindi)
        assertTrue(LabelMatch.normalize("वाई-फ़ाई") in hindi)
        assertTrue("internet" in hindi)
        val english = ToggleNames.aliases("Wi‑Fi")
        assertTrue("wifi" in english)
        assertTrue("internet" in english)
        assertTrue(LabelMatch.normalize("वाईफ़ाई") in english)
        assertTrue("torch" in ToggleNames.aliases("टॉर्च"))
        assertTrue("flashlight" in ToggleNames.aliases("फ़्लैशलाइट"))
        assertTrue("bluetooth" in ToggleNames.aliases("ब्लूटूथ"))
    }

    @Test fun hindiQueryMatchesEnglishLabelTileAndViceVersa() {
        assertEquals(1000, ToggleNames.labelScore("Wi‑Fi", ToggleNames.aliases("वाईफ़ाई")))
        assertEquals(1000, ToggleNames.labelScore(LabelMatch.normalize("वाईफ़ाई"), ToggleNames.aliases("wifi")))
    }

    @Test fun labelScoreUsesNormalizedExactPrefixAndContainsThresholds() {
        assertEquals(1000, ToggleNames.labelScore("Wi‑Fi", ToggleNames.aliases("wifi")))
        assertEquals(800, ToggleNames.labelScore("Bluetooth settings", ToggleNames.aliases("bluetooth")))
        assertEquals(600, ToggleNames.labelScore("Enable flashlight mode", ToggleNames.aliases("torch")))
        assertEquals(0, ToggleNames.labelScore("Airplane mode", ToggleNames.aliases("bluetooth")))
        assertEquals(0, ToggleNames.labelScore("", ToggleNames.aliases("wifi")))
    }

    @Test fun emptyQueryHasNoAliases() {
        assertTrue(ToggleNames.aliases("").isEmpty())
        assertFalse("" in ToggleNames.aliases(""))
    }

    @Test fun unknownQueryReturnsOnlyItself() {
        assertEquals(setOf("nfc"), ToggleNames.aliases("nfc"))
        assertEquals(setOf("otg"), ToggleNames.aliases("otg"))
    }
}
