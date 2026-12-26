package com.glidewish.app.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RiskyActionsTest {
    @Test
    fun flagsSensitiveButtons() {
        assertTrue(RiskyActions.isRisky("Send"))
        assertTrue(RiskyActions.isRisky("Buy now"))
        assertTrue(RiskyActions.isRisky("Delete account"))
        assertTrue(RiskyActions.isRisky("Pay ₹499"))
        assertTrue(RiskyActions.isRisky("Confirm payment"))
        assertTrue(RiskyActions.isRisky("Call 9876543210"))
    }

    @Test
    fun allowsOrdinaryButtons() {
        assertFalse(RiskyActions.isRisky("Open"))
        assertFalse(RiskyActions.isRisky("Search"))
        assertFalse(RiskyActions.isRisky("Settings"))
        assertFalse(RiskyActions.isRisky("Next"))
        assertFalse(RiskyActions.isRisky(""))
    }

    @Test
    fun ignoresCaseAndTrailingPunctuation() {
        assertTrue(RiskyActions.isRisky("  SEND! "))
        assertTrue(RiskyActions.isRisky("Delete."))
    }

    @Test
    fun flagsBroaderRiskyActionsAndHindiLabels() {
        for (label in listOf("Confirm", "Allow", "Submit", "Share", "Book", "Reset", "Continue", "Accept", "Place order", "Wipe data"))
            assertTrue(label, RiskyActions.isRisky(label))
        for (label in listOf("भेजें", "भुगतान", "खरीदें", "डिलीट", "शेयर करें", "अनुमति दें"))
            assertTrue(label, RiskyActions.isRisky(label))
        assertFalse(RiskyActions.isRisky("Home"))
        assertFalse(RiskyActions.isRisky("Back"))
    }

    @Test
    fun sensitivePackagesIncludeBanksInstallersAndVending() {
        assertTrue(RiskyActions.riskyPackage("com.example.bank"))
        assertTrue(RiskyActions.riskyPackage("com.google.android.vending"))
        assertTrue(RiskyActions.riskyPackage("com.google.android.permissioncontroller"))
        assertTrue(RiskyActions.riskyPackage("com.android.packageinstaller"))
        assertTrue(RiskyActions.riskyPackage("com.paytm.payments"))
        assertFalse(RiskyActions.riskyPackage("com.example.notes"))
        assertFalse(RiskyActions.riskyPackage(""))
    }
}
