package com.glidewish.app.agent

import java.util.Locale

object RiskyActions {
    private val reserved = setOf(
        "send", "buy", "pay", "purchase", "checkout", "delete", "erase",
        "call", "dial", "transfer", "publish", "tweet", "uninstall",
        "place order", "order now", "confirm payment", "confirm order",
        "submit payment", "delete forever", "factory reset", "log out",
        "sign out", "send message", "send email", "install", "confirm",
        "allow", "ok", "submit", "post", "share", "book", "withdraw",
        "reset", "factory data reset", "format", "deactivate account",
        "continue", "accept", "okay", "confirm purchase", "confirm transfer",
        "delete account", "remove account", "clear data", "wipe data"
    )

    private val wordPatterns = listOf(
        Regex("\\b(send|buy|pay|purchase|checkout|delete|erase|call|dial|transfer|publish|tweet|uninstall|install|submit|withdraw|deactivate|format|reset|confirm|continue|accept|allow|post|share|book|wipe)\\b"),
        Regex("\\b(place order|order now|confirm payment|confirm order|submit payment|delete forever|factory reset|factory data reset|log out|sign out|confirm purchase|confirm transfer|clear data|wipe data|delete account|remove account|deactivate account|payment method)\\b")
    )

    // Common action labels in Hindi. Devanagari word boundaries are unreliable in Java
    // regex, so these are matched as substrings after lowercasing.
    private val hindiActions = listOf(
        "भेजें", "भेजो", "खरीदें", "खरीदो", "भुगतान", "पेमेंट", "कॉल करें",
        "डिलीट", "हटाएं", "हटाएँ", "मिटाएं", "मिटाएँ", "इंस्टॉल", "स्थापित",
        "सबमिट", "जमा करें", "स्वीकार", "अनुमति दें", "पुष्टि करें", "कन्फर्म",
        "शेयर करें", "पोस्ट करें", "निकासी", "रीसेट", "खाता हटाएं", "खाता बंद",
        "जारी रखें", "हस्तांतरण", "ट्रांसफर", "अनइंस्टॉल", "खरीद", "बेचें",
        "साझा करें", "पैसे भेजें"
    )

    private val sensitivePackages = listOf(
        "bank", "payment", "payments", "billing", "checkout", "wallet", "upi",
        "installer", "permissioncontroller", "vending"
    )

    fun isRisky(label: String): Boolean {
        val normalized = label.lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd(':', '.', '!', '?')
        if (normalized.isEmpty()) return false
        if (normalized in reserved) return true
        if (wordPatterns.any { it.containsMatchIn(normalized) }) return true
        return hindiActions.any { normalized.contains(it) }
    }

    /** Packages where an unlabeled icon button is still treated as risky. */
    fun riskyPackage(packageName: String): Boolean {
        val pkg = packageName.lowercase(Locale.ROOT)
        if (pkg.isEmpty()) return false
        if (PrivacyRules.protectedApp(pkg)) return true
        return sensitivePackages.any { pkg.contains(it) }
    }
}
