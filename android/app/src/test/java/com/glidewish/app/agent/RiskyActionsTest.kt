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
}
