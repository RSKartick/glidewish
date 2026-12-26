package com.glidewish.app.agent

internal object PrivacyRules {
    private val packages = listOf(
        "bank", "password", "passwd", "vault", "authenticator", "keepass", "bitwarden",
        "lastpass", "1password", "dashlane", "paypal", "venmo", "cashapp", "wallet",
        "paytm", "phonepe", "paisa", "cred", "otp", "2fa", "yono", "hdfc", "icici",
        "kotak", "sbi.lotus", "imobile", "axis.mobile", "bhim", "google.android.apps.nbu.paisa"
    )
    private val secrets = Regex("""(?i)\b(passwords?|passwd|passcode|otp|totp|one[- ]?time(?: password| code| pin)?|verification code|verify your identity|verification required|two.factor authentication|one.time passcode|authentication required|enter code|confirm pin|enter your code|secure login|security code|authentication code|login code|cvv|cvc|card number|seed phrase|recovery phrase|private key|social security|ssn|bank account|online banking|netbanking|mobile banking|upi pin|enter (?:your )?pin|unlock pin|mpin|2fa)\b|\bcode\D{0,15}\d{3,}|\b\d{4,8}\b.{0,30}\bcode\b""")
    private val browsing = Regex("""(?i)\b(incognito|private browsing|private tab|private mode|inprivate)\b""")
    private val messages = Regex("""(?i)\b(messages?|messaging|sms|mms|rcs|inbox|reply|mark as read|chats?|whatsapp|messenger|telegram|instagram|signal|snapchat|discord|gmail|outlook|mail|slack|teams|wechat|viber|dm|bank|banking)\b|\b\d(?:[ -]?\d){3,7}\b""")
    private val standalone = Regex("""\d{4,8}""")
    private val code = Regex("""(?:\d[ -]?){4,8}""")

    // Phrases that mean a genuine credential / verification screen. Kept narrower than
    // [secrets] because this decides whether the WHOLE screen is hidden: words like
    // "password" or a five-digit number in an ordinary article, chat message or order
    // must never turn an app into a "private screen".
    private val screenSecret = Regex("""(?i)\b(otp|totp|one[- ]?time(?: password| code| pin)?|verification code|verify your identity|verification required|identity verification|two.factor authentication|2fa|mfa|authentication required|authentication code|security code|login code|sign[- ]?in code|confirmation code|passcode|confirm (?:your )?pin|enter (?:your )?pin|unlock pin|upi pin|mpin|cvv|cvc|card number|seed phrase|recovery phrase|private key|social security|ssn|bank account|online banking|netbanking|mobile banking|enter (?:your )?password|password required|current password|confirm password)\b""")

    // Contexts where "code" + digits is an address, order, coupon or error, not an OTP.
    private val benignCode = Regex("""(?i)\b(postal|zip|pin ?code|area|country|error|promo|coupon|gift|invite|invitation|referral|offer|discount|product|item|order|tracking|sort|airport|station|store|branch|merchant|status|model|colour|color|dial|isd|std)\b""")
    private val screenCode = Regex("""(?i)(?:\b(?:verification|security|authentication|login|sign[- ]?in|confirmation|one[- ]?time|otp|2fa|mfa|sms)\s+(?:code|pin)\b.{0,24}\b\d{4,8}\b|\b(?:your|the)\s+(?:code|otp|pin)\b.{0,16}\b\d{4,8}\b|\b\d{4,8}\b.{0,20}\b(?:is your|as your)\s+(?:code|otp|pin)\b|\b(?:code|otp)\s*[:=]\s*\d{4,8}\b)""")

    private val fieldAuth = Regex("""(?i)\b(password|passwd|passcode|pin|otp|totp|mpin|verification|verify|one[- ]?time|2fa|mfa|cvv|cvc|card number|security code|authentication code|login code|sign[- ]?in code)\b""")
    private val fieldBenign = Regex("""(?i)\b(postal|zip|pin ?code|area|country|promo|coupon|gift|invite|invitation|referral|offer|discount|search|filter|username|user name|email|phone|mobile)\b""")
    private val fieldStrong = Regex("""(?i)\b(password|passwd|passcode|otp|totp|mpin|cvv|cvc|upi pin|one[- ]?time)\b""")

    private val browserApps = listOf(
        "chrome", "brave", "firefox", "mozilla", "msedge", "edge", "opera", "opr",
        "sbrowser", "samsung.android.browser", "duckduckgo", "vivaldi", "kiwi", "yandex",
        "browser", "ucmobile", "quark", "ecosia", "tor"
    )
    // "New private tab", "Open incognito window" etc. are actions, not evidence that the
    // current page/tab is private (e.g. Brave's home-screen widget says "New Private tab").
    private val browsingAction = Regex("""(?i)^\s*(new|open|add|create|launch|start|use|switch|turn|enable|disable|allow|block|manage|how|learn|show|hide|view|see|edit|settings?|help|support)\b|\b(settings?|help|support|learn more|policy|how to|shortcut)\b""")

    fun secretType(type: Int) = (type and 0xfff) in setOf(0x81, 0x91, 0xe1, 0x12)
    fun protectedApp(name: String) = packages.any { name.contains(it, true) }

    /**
     * True only for content that makes the whole current screen sensitive: credentials,
     * OTP/verification prompts or banking details. Generic mentions (e.g. "New Private
     * tab", "Postal code 400001", "Error code 404", a lone order number) stay visible.
     */
    fun screenSensitive(label: String): Boolean {
        val clean = label.trim()
        if (clean.isEmpty()) return false
        if (screenSecret.containsMatchIn(clean)) return true
        if (benignCode.containsMatchIn(clean)) return false
        return screenCode.containsMatchIn(clean)
    }

    fun secretField(hints: String): Boolean {
        val clean = hints.replace('_', ' ')
        if (fieldBenign.containsMatchIn(clean) && !fieldStrong.containsMatchIn(clean)) return false
        return fieldAuth.containsMatchIn(clean)
    }

    fun browserApp(pkg: String): Boolean = browserApps.any { pkg.contains(it, true) }

    /** A browser label that proves the active tab/window is private/incognito. */
    private val privateStateOnly = Regex("""(?i)^(private|incognito|inprivate)$""")

    fun privateBrowsingLabel(label: String, viewId: String = ""): Boolean {
        val clean = label.trim()
        if (clean.isEmpty() || browsingAction.containsMatchIn(clean)) return false
        val id = viewId.lowercase()
        // Chrome's normal New Tab Page shows a "New Incognito tab" shortcut whose text
        // node is simply "Incognito". That is a button to open a private tab, not a
        // private tab itself.
        if (id.contains("incognito_button") || id.contains("incognito_shortcut") ||
            id.contains("new_incognito_tab_button")
        ) return false
        return privateStateOnly.matches(clean) || browsing.containsMatchIn(clean)
    }

    // Legacy combined rule used for notification cards and secret-input detection.
    fun hidden(label: String, privateBrowsing: Boolean) =
        secrets.containsMatchIn(label) || standalone.matches(label.trim()) && label.trim().length >= 5 || (!privateBrowsing && browsing.containsMatchIn(label))
    fun protectedCommand(text: String) = code.matches(text.trim()) ||
        (secrets.containsMatchIn(text) && (text.any { it.isDigit() } ||
            Regex("""(?i)(?:password|passcode|pin)\s*(?:is\s+|[:=])""").containsMatchIn(text)))
    fun secretInput(text: String) = code.matches(text.trim()) || secrets.containsMatchIn(text)
    fun privateNotice(label: String) = hidden(label, true) || messages.containsMatchIn(label)
}

// Created only for an observed follow-up dialog, never for an entire app or session.
internal data class DialogGrant(
    val owner: String, val window: Int, val signature: String, val label: String, val expires: Long
) {
    private var used = false
    fun consume(pkg: String, id: Int, snapshot: String, target: String, now: Long): Boolean {
        if (used) return false
        used = true
        return owner == pkg && window == id && signature == snapshot && target == label && now < expires
    }
}

// Only a narrow final confirmation may reuse approval. A new amount, recipient,
// scope or unrelated choice must never silently inherit permission.
internal fun matchingDialog(action: String, prior: Set<String>, dialog: Set<String>): String? {
    if (action !in setOf("delete", "delete message", "erase", "send", "send message", "call",
            "uninstall", "buy", "pay", "purchase", "transfer", "place order", "publish")) return null
    if ("cancel" !in dialog) return null
    val final = when {
        action in setOf("delete", "delete message") && "delete for me" in dialog -> "delete for me"
        else -> action
    }
    if (final !in dialog) return null
    val question = setOf("$action?", "confirm $action", "confirm $action?", "are you sure?",
        "$final?") + if (action.startsWith("delete"))
        setOf("delete this message?", "delete message?", "delete this item?") else emptySet()
    val rest = dialog - setOf(final, "cancel")
    if (rest.any { it.contains("everyone") || it.contains("permanent") || it.contains("all devices") }) return null
    if (rest.any { it !in prior && it !in question }) return null
    if (rest.any { RiskyActions.isRisky(it) && it !in question }) return null
    if (action in setOf("buy", "pay", "purchase", "transfer", "place order") &&
        rest.none { it in prior && it.any(Char::isDigit) }) return null
    if (action !in setOf("delete", "delete message", "erase") &&
        rest.none { it in prior && it !in question && it.length > 2 }) return null
    return final
}
