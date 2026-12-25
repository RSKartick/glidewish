package com.glidewish.app.agent

import java.util.Locale

object RiskyActions {
    private val reserved = setOf(
        "send", "buy", "pay", "purchase", "checkout", "delete", "erase",
        "call", "dial", "transfer", "publish", "tweet", "uninstall",
        "place order", "order now", "confirm payment", "confirm order",
        "submit payment", "delete forever", "factory reset", "log out",
        "sign out", "send message", "send email"
    )

    private val wordPatterns = listOf(
        Regex("\\b(send|buy|pay|purchase|checkout|delete|erase|call|dial|transfer|publish|tweet|uninstall)\\b"),
        Regex("\\b(place order|order now|confirm payment|confirm order|submit payment|delete forever|factory reset|log out|sign out)\\b")
    )

    fun isRisky(label: String): Boolean {
        val normalized = label.lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd(':', '.', '!', '?')
        if (normalized.isEmpty()) return false
        if (normalized in reserved) return true
        return wordPatterns.any { it.containsMatchIn(normalized) }
    }
}
