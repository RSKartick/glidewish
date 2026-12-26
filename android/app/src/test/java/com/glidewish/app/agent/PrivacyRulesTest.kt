package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class PrivacyRulesTest {
    @Test fun browsingCannotUnlockCredentialsOrBanks() {
        assertTrue(PrivacyRules.hidden("Incognito", false))
        assertFalse(PrivacyRules.hidden("Incognito", true))
        for (label in listOf("Incognito • Password", "OTP", "Verification code", "one-time code", "Enter PIN", "Your code is 812375", "Bank account balance"))
            assertTrue(label, PrivacyRules.hidden(label, true))
        assertTrue(PrivacyRules.protectedApp("com.example.bank"))
        assertFalse(PrivacyRules.protectedApp("com.example.browser"))
    }

    @Test fun fieldTypesAndCodeInput() {
        for (type in listOf(0x81, 0x91, 0xe1, 0x12, 0x80081))
            assertTrue(PrivacyRules.secretType(type))
        assertFalse(PrivacyRules.secretType(1))
        assertTrue(PrivacyRules.secretInput("425 189"))
        assertTrue(PrivacyRules.secretInput("OTP 325821"))
        assertFalse(PrivacyRules.secretInput("Meet at 10"))
    }

    @Test fun notificationsAreClassifiedIndividually() {
        for (label in listOf("WhatsApp", "Messages", "Your OTP is 123456", "Signal", "Reply", "New direct message", "912365"))
            assertTrue(label, PrivacyRules.privateNotice(label))
        for (label in listOf("Weather 22°", "Download complete", "Music playing", "Battery 90%"))
            assertFalse(label, PrivacyRules.privateNotice(label))
    }

    @Test fun changedDetailsNeedNewApproval() {
        val before = setOf("alex", "₹250", "pay")
        assertEquals("pay", matchingDialog("pay", before, before + "cancel"))
        assertNull(matchingDialog("pay", before, setOf("alex", "₹500", "pay", "cancel")))
        assertNull(matchingDialog("pay", before, setOf("alex", "pay", "cancel")))
        assertNull(matchingDialog("send", before, setOf("sam", "send", "cancel")))
        assertNull(matchingDialog("delete", before, setOf("delete for everyone", "cancel")))
        assertNull(matchingDialog("delete", before, setOf("delete", "delete all", "cancel")))
        assertEquals("delete for me", matchingDialog("delete", before,
            setOf("delete message?", "delete for me", "cancel")))
    }

    @Test fun typedCommandsDoNotForwardRecognizedSecrets() {
        assertTrue(PrivacyRules.protectedCommand("My password is secret"))
        assertTrue(PrivacyRules.protectedCommand("Code: 341662"))
        assertFalse(PrivacyRules.protectedCommand("Open the calculator"))
    }

    @Test fun approvalOnlyCoversTheImmediateUnchangedDialog() {
        val grant = DialogGrant("app", 8, "snapshot", "delete", 4000)
        assertTrue(grant.consume("app", 8, "snapshot", "delete", 3999))
        assertFalse(grant.consume("app", 8, "snapshot", "delete", 3999))
        assertFalse(grant.copy().consume("other", 8, "snapshot", "delete", 100))
        assertFalse(grant.copy().consume("app", 7, "snapshot", "delete", 100))
        assertFalse(grant.copy().consume("app", 8, "different", "delete", 100))
        assertFalse(grant.copy().consume("app", 8, "snapshot", "delete for everyone", 100))
        assertFalse(grant.copy().consume("app", 8, "snapshot", "delete", 4000))
    }
}
