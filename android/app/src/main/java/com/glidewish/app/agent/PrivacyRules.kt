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
    fun secretType(type: Int) = (type and 0xfff) in setOf(0x81, 0x91, 0xe1, 0x12)
    fun protectedApp(name: String) = packages.any { name.contains(it, true) }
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
