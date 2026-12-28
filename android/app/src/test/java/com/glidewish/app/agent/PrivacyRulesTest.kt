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

    @Test fun ordinaryHomeAndAppContentNeverBecomesAPrivateScreen() {
        val benign = listOf(
            "New Private tab", "Brave", "Search", "4:25", "SAT, DEC 26", "Phone", "WhatsApp",
            "GPay", "Albums", "Camera", "Home screen 1", "Digital clock", "Screen 1 of 3",
            "Postal code 400001", "PIN code: 400001", "Error code 404", "Promo code: SAVE20",
            "Order code 123456", "Order 12345", "Battery 100%", "12345", "₹12345",
            "Password Manager", "Messages", "Chats", "New message", "Reply", "Inbox",
            "Meet at 10", "You have 3 new messages"
        )
        for (label in benign) assertFalse(label, PrivacyRules.screenSensitive(label))
        assertTrue(PrivacyRules.screenSensitive("Your OTP is 123456"))
        assertTrue(PrivacyRules.screenSensitive("Verification code"))
        assertTrue(PrivacyRules.screenSensitive("Enter your PIN"))
        assertTrue(PrivacyRules.screenSensitive("Confirm PIN"))
        assertTrue(PrivacyRules.screenSensitive("Two-factor authentication"))
        assertTrue(PrivacyRules.screenSensitive("CVV"))
        assertTrue(PrivacyRules.screenSensitive("Card number"))
        assertTrue(PrivacyRules.screenSensitive("Bank account"))
        assertTrue(PrivacyRules.screenSensitive("Your code is 812375"))
        assertTrue(PrivacyRules.screenSensitive("Code: 341662"))
        assertTrue(PrivacyRules.screenSensitive("Enter passcode"))
        assertTrue(PrivacyRules.screenSensitive("UPI PIN"))
        assertTrue(PrivacyRules.screenSensitive("MPIN"))
    }

    @Test fun textFieldsOnlyBlockForRealCredentialHints() {
        for (hint in listOf("Enter OTP", "password", "PIN", "CVV", "Verification code", "enter_otp"))
            assertTrue(hint, PrivacyRules.secretField(hint))
        for (hint in listOf("Search", "Promo code", "Coupon code", "Postal code", "PIN code",
            "Enter coupon code", "Search or type URL", "Username", "Email", "Phone number"))
            assertFalse(hint, PrivacyRules.secretField(hint))
    }

    @Test fun privateBrowsingOnlyCountsForBrowsersAndStateLabels() {
        assertTrue(PrivacyRules.browserApp("com.android.chrome"))
        assertTrue(PrivacyRules.browserApp("com.brave.browser"))
        assertTrue(PrivacyRules.browserApp("com.vivo.browser"))
        assertFalse(PrivacyRules.browserApp("com.android.launcher3"))
        assertTrue(PrivacyRules.privateBrowsingLabel("Incognito"))
        assertTrue(PrivacyRules.privateBrowsingLabel("Private"))
        assertTrue(PrivacyRules.privateBrowsingLabel("You've gone incognito"))
        assertTrue(PrivacyRules.privateBrowsingLabel("InPrivate"))
        assertFalse(PrivacyRules.privateBrowsingLabel("New Private tab"))
        assertFalse(PrivacyRules.privateBrowsingLabel("New incognito tab"))
        assertFalse(PrivacyRules.privateBrowsingLabel("Open InPrivate window"))
        assertFalse(PrivacyRules.privateBrowsingLabel("Private browsing settings"))
        assertFalse(PrivacyRules.privateBrowsingLabel("Incognito", "com.android.chrome:id/incognito_button_text"))
        assertTrue(PrivacyRules.privateBrowsingLabel("You've gone Incognito",
            "com.android.chrome:id/new_tab_incognito_title"))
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

    @Test fun extendedCredentialPatternsAndProtectedApps() {
        assertTrue(PrivacyRules.screenSensitive("Aadhaar 2345 6789 0124"))
        assertTrue(PrivacyRules.screenSensitive("PAN ABCDE1234F"))
        assertTrue(PrivacyRules.screenSensitive("Card 4111 1111 1111 1111"))
        assertTrue(PrivacyRules.screenSensitive("API key AIzaSyA1234567890abcdefghijklmnop"))
        assertTrue(PrivacyRules.screenSensitive("Your OTP is 482913. Do not share it."))
        assertTrue(PrivacyRules.screenSensitive("Use 482913 to sign in"))
        assertTrue(PrivacyRules.screenSensitive("आपका ओटीपी 482913 है"))
        assertTrue(PrivacyRules.screenSensitive("Temporary password"))
        assertTrue(PrivacyRules.secretInput("4111 1111 1111 1111"))
        assertTrue(PrivacyRules.protectedCommand("My card is 4111 1111 1111 1111"))

        // Ordinary numbers and ordinary mentions of these words stay visible.
        assertFalse(PrivacyRules.screenSensitive("Order 1234567890123"))
        assertFalse(PrivacyRules.screenSensitive("Track 4111 1111 1111 1112"))
        assertFalse(PrivacyRules.screenSensitive("Order 123456 is your order number"))
        assertFalse(PrivacyRules.screenSensitive("Aadhaar card update news"))
        assertFalse(PrivacyRules.screenSensitive("Apply for PAN card online"))
        assertFalse(PrivacyRules.screenSensitive("Check your bank balance"))
        assertFalse(PrivacyRules.secretInput("Meet at 10"))

        for (pkg in listOf("com.chase.app", "com.zerodha.kite", "com.aegis.authenticator",
                "com.proton.android.pass", "in.gov.uidai.maadhaar", "com.digilocker.app"))
            assertTrue(pkg, PrivacyRules.protectedApp(pkg))
        assertTrue(PrivacyRules.protectedApp("com.example.recorder", setOf("com.example.recorder")))
        assertFalse(PrivacyRules.protectedApp("com.example.recorder", setOf("com.example.other")))
    }

    @Test fun twelveDigitsOnlyHideTheScreenWithChecksumAndContext() {
        assertTrue(PrivacyRules.hasTwelveDigits("Order 2345 6789 0123"))
        assertTrue(PrivacyRules.hasTwelveDigits("Order 123456789012"))
        assertTrue(PrivacyRules.hasValidAadhaarNumber("2345 6789 0124"))
        assertTrue(PrivacyRules.hasValidAadhaarNumber("२३४५ ६७८९ ०१२४"))
        assertFalse(PrivacyRules.hasValidAadhaarNumber("2345 6789 0123"))
        assertFalse(PrivacyRules.screenSensitive("Aadhaar 2345 6789 0123"))
        assertFalse(PrivacyRules.screenSensitive("Order 2345 6789 0124"))
        assertTrue(PrivacyRules.screenSensitive("UIDAI 2345 6789 0124"))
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
