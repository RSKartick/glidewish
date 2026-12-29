package com.glidewish.app.agent

internal object PrivacyRules {
    private val packages = listOf(
        "bank", "password", "passwd", "vault", "authenticator", "keepass", "bitwarden",
        "lastpass", "1password", "dashlane", "paypal", "venmo", "cashapp", "wallet",
        "paytm", "phonepe", "paisa", "cred", "otp", "2fa", "yono", "hdfc", "icici",
        "kotak", "sbi.lotus", "imobile", "axis.mobile", "bhim", "google.android.apps.nbu.paisa",
        "chase", "zerodha", "aegis", "protonpass", "proton.android.pass", "proton.pass",
        "digilocker", "maadhaar", "aadhaar", "uidai"
    )
    // Hindi credential phrases. A bare "पिन" is deliberately absent because postal terms
    // such as "पिन कोड" and "पिनकोड" must stay visible; compound forms and the common
    // English/Hindi mix "UPI पिन" are explicit instead.
    private const val hindiCredentials = """पास\s*वर्ड|पास\s*कोड|एम\s*पिन|(?:यूपीआई|एटीएम|बैंक|कार्ड|सुरक्षा|लेनदेन|लॉगिन|साइन\s*इन)\s*पिन|वाई\s*फाई\s*पिन|UPI\s*पिन|पिन\s+दर्ज\s+करें|सीवीवी|सीवीसी|कार्ड\s*नंबर|कार्ड\s*संख्या|कार्ड\s*विवरण|बैंक\s*खाता|खाता\s*संख्या|ओटीपी|सत्यापन\s*कोड|लॉगिन\s*कोड|साइन\s*इन\s*कोड|सुरक्षा\s*कोड"""
    private val secrets = Regex("""(?i)\b(passwords?|passwd|passcode|otp|totp|one[- ]?time(?: password| code| pin)?|verification code|verify your identity|verification required|two.factor authentication|one.time passcode|authentication required|enter code|confirm pin|enter your code|secure login|security code|authentication code|login code|cvv|cvc|card number|seed phrase|recovery phrase|private key|social security|ssn|bank account|account number|online banking|netbanking|mobile banking|upi pin|enter (?:your )?pin|unlock pin|mpin|2fa|temporary password|api key|secret key|access token|aadhaar|aadhar|pan card|permanent account number|bank balance|account balance|available balance|card details)\b|$hindiCredentials|\bcode\D{0,15}\d{3,}|\b\d{4,8}\b.{0,30}\bcode\b""")
    private val browsing = Regex("""(?i)\b(incognito|private browsing|private tab|private mode|inprivate)\b""")
    private val messages = Regex("""(?i)\b(messages?|messaging|sms|mms|rcs|inbox|reply|mark as read|chats?|whatsapp|messenger|telegram|instagram|signal|snapchat|discord|gmail|outlook|mail|slack|teams|wechat|viber|dm|bank|banking)\b|\b\d(?:[ -]?\d){3,7}\b""")
    private val standalone = Regex("""\d{4,8}""")
    private val code = Regex("""(?:\d[ -]?){4,8}""")

    private val digit = """[0-9०-९]"""
    private val fourToEight = """$digit{4,8}"""

    // Phrases that mean a genuine credential / verification screen. Kept narrower than
    // [secrets] because this decides whether the WHOLE screen is hidden: words like
    // "password" or a five-digit number in an ordinary article, chat message or order
    // must never turn an app into a "private screen".
    private val screenSecret = Regex(
        """(?i)\b(otp|totp|one[- ]?time (?:password|code|pin|passcode)|verification code|verify your identity|verification required|identity verification|two.factor authentication|2fa|mfa|authentication required|authentication code|security code|login code|sign[- ]?in code|confirmation code|passcode|confirm (?:your )?pin|enter (?:your )?pin|unlock pin|upi pin|mpin|cvv|cvc|card number|card details|seed phrase|recovery phrase|private key|social security|ssn|bank account|account number|online banking|netbanking|mobile banking|enter (?:your )?password|password required|current password|confirm password|temporary password|api key|secret key|access token)\b|ओटीपी|ओ टी पी|सत्यापन कोड|लॉगिन कोड|साइन इन कोड|सुरक्षा कोड|वन टाइम पासवर्ड|$hindiCredentials"""
    )

    // Contexts where "code" + digits is an address, order, coupon or error, not an OTP.
    private val benignCode = Regex("""(?i)\b(postal|zip|pin ?code|area|country|error|promo|coupon|gift|invite|invitation|referral|offer|discount|product|item|order|tracking|sort|airport|station|store|branch|merchant|status|model|colour|color|dial|isd|std)\b|पिन कोड|पोस्टल|पिनकोड""")
    private val screenCode = Regex(
        """(?i)(?:\b(?:verification|security|authentication|login|sign[- ]?in|confirmation|one[- ]?time|otp|2fa|mfa|sms)\s+(?:code|pin)\b.{0,24}\b$fourToEight\b|\b(?:your|the)\s+(?:code|otp|pin)\b.{0,16}\b$fourToEight\b|\b$fourToEight\b.{0,20}\b(?:is your|as your|is the)\s+(?:code|otp|pin)\b|\b(?:code|otp)\s*[:=]\s*$fourToEight\b)"""
    )
    // "Use 482913 to sign in", "482913 to log in. Do not share it." and similar OTP wording.
    private val otpContext = Regex(
        """(?i)(?:\b$fourToEight\b.{0,40}\b(?:sign\s*in|log\s*in|login|verify|verification|authenticate|do\s+not\s+share|don't\s+share)\b|\b(?:use|enter)\s+(?:this\s+)?(?:code\s+|otp\s+)?$fourToEight\b|\b(?:sign\s*in|log\s*in|login|verify|verification|authenticate|do\s+not\s+share|don't\s+share)\b.{0,40}\b$fourToEight\b|आपका\s+(?:ओटीपी|सत्यापन\s+कोड|कोड).{0,20}$fourToEight|$fourToEight.{0,20}(?:साइन\s*इन|लॉग\s*इन|सत्यापित|साझा\s+न\s+करें))"""
    )

    private val twelveDigits = Regex("""(?<!$digit)(?<!$digit[ -])$digit{4}[ -]?$digit{4}[ -]?$digit{4}(?![ -]?$digit)""")
    private val aadhaarContext = Regex("""(?i)\b(?:aadhaar|aadhar|uidai)\b|आधार""")
    private val verhoeffMultiply = listOf(
        "0123456789", "1234067895", "2340178956", "3401289567", "4012395678",
        "5987604321", "6598710432", "7659821043", "8765932104", "9876543210",
    )
    private val verhoeffPermute = listOf(
        "0123456789", "1576283094", "5803796142", "8916043527",
        "9453126870", "4286573901", "2793806415", "7046913258",
    )
    private val pan = Regex("""\b[A-Z]{5}[0-9]{4}[A-Z]\b""")
    private val apiKey = Regex("""\b(?:AIza[0-9A-Za-z_-]{16,}|ghp_[0-9A-Za-z]{16,}|sk-[0-9A-Za-z_-]{16,})\b""")
    private val cardCandidate = Regex("""(?<!\d)(?:\d[ -]?){12,18}\d(?!\d)""")

    private val fieldAuth = Regex("""(?i)\b(password|passwd|passcode|pin|otp|totp|mpin|verification|verify|one[- ]?time|2fa|mfa|cvv|cvc|card number|card details|security code|authentication code|login code|sign[- ]?in code|api key|secret key|access token|aadhaar|aadhar|account number|temporary password)\b|$hindiCredentials""")
    private val fieldBenign = Regex("""(?i)\b(postal|zip|pin ?code|area|country|promo|coupon|gift|invite|invitation|referral|offer|discount|search|filter|username|user name|email|phone|mobile)\b|पिन\s*कोड|पिनकोड|पोस्टल\s*कोड""")
    private val fieldStrong = Regex("""(?i)\b(password|passwd|passcode|otp|totp|mpin|cvv|cvc|upi pin|one[- ]?time|verification|verify|security code|authentication|api key|secret key|access token|aadhaar|aadhar|account number|card number|temporary password)\b|$hindiCredentials""")

    private val browserApps = listOf(
        "chrome", "brave", "firefox", "mozilla", "msedge", "edge", "opera", "opr",
        "sbrowser", "samsung.android.browser", "duckduckgo", "vivaldi", "kiwi", "yandex",
        "browser", "ucmobile", "quark", "ecosia", "tor"
    )
    // "New private tab", "Open incognito window" etc. are actions, not evidence that the
    // current page/tab is private (e.g. Brave's home-screen widget says "New Private tab").
    private val browsingAction = Regex("""(?i)^\s*(new|open|add|create|launch|start|use|switch|turn|enable|disable|allow|block|manage|how|learn|show|hide|view|see|edit|settings?|help|support)\b|\b(settings?|help|support|learn more|policy|how to|shortcut)\b""")

    private fun luhnValid(digits: String): Boolean {
        if (digits.length !in 13..19) return false
        var sum = 0
        var double = false
        for (i in digits.indices.reversed()) {
            var n = digits[i] - '0'
            if (n !in 0..9) return false
            if (double) {
                n *= 2
                if (n > 9) n -= 9
            }
            sum += n
            double = !double
        }
        return sum % 10 == 0
    }

    private fun containsCard(text: String): Boolean = cardCandidate.findAll(text).any { match ->
        luhnValid(match.value.filter(Char::isDigit))
    }

    fun hasTwelveDigits(text: String) = twelveDigits.containsMatchIn(text)

    fun hasAadhaarContext(text: String) = aadhaarContext.containsMatchIn(text)

    fun hasValidAadhaarNumber(text: String): Boolean = twelveDigits.findAll(text).any { match ->
        val digits = match.value.mapNotNull(Char::digitToIntOrNull)
        digits.first() in 2..9 && digits.asReversed().foldIndexed(0) { index, check, digit ->
            verhoeffMultiply[check][verhoeffPermute[index % 8][digit].digitToInt()].digitToInt()
        } == 0
    }

    private fun containsAadhaar(text: String) = hasAadhaarContext(text) && hasValidAadhaarNumber(text)

    private fun containsPan(text: String): Boolean = pan.containsMatchIn(text)

    private fun containsApiKey(text: String): Boolean = apiKey.containsMatchIn(text)

    fun secretType(type: Int) = (type and 0xfff) in setOf(0x81, 0x91, 0xe1, 0x12)
    fun protectedApp(name: String, extra: Set<String> = emptySet()) =
        packages.any { name.contains(it, true) } ||
            extra.any { it.isNotBlank() && (name.equals(it, true) || name.contains(it, true)) }

    /**
     * True only for content that makes the whole current screen sensitive: credentials,
     * OTP/verification prompts or banking details. Generic mentions (e.g. "New Private
     * tab", "Postal code 400001", "Error code 404", a lone order number) stay visible.
     */
    fun screenSensitive(label: String): Boolean {
        val clean = label.trim()
        if (clean.isEmpty()) return false
        if (screenSecret.containsMatchIn(clean)) return true
        if (containsAadhaar(clean) || containsPan(clean) || containsApiKey(clean) || containsCard(clean)) return true
        if (otpContext.containsMatchIn(clean)) return true
        if (benignCode.containsMatchIn(clean)) return false
        return screenCode.containsMatchIn(clean)
    }

    fun secretField(hints: String): Boolean {
        val clean = hints.replace('_', ' ')
        if (fieldStrong.containsMatchIn(clean)) return true
        if (fieldBenign.containsMatchIn(clean)) return false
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
        screenSensitive(label) || secrets.containsMatchIn(label) ||
            standalone.matches(label.trim()) && label.trim().length >= 5 ||
            (!privateBrowsing && browsing.containsMatchIn(label))
    fun protectedCommand(text: String) = code.matches(text.trim()) ||
        containsCard(text) || containsAadhaar(text) || containsPan(text) || containsApiKey(text) ||
        otpContext.containsMatchIn(text) ||
        (secrets.containsMatchIn(text) && (text.any { it.isDigit() } ||
            Regex("""(?i)(?:password|passcode|pin)\s*(?:is\s+|[:=])|(?:$hindiCredentials)\s*(?:है|[:=])""").containsMatchIn(text)))
    fun secretInput(text: String) = code.matches(text.trim()) || secrets.containsMatchIn(text) ||
        containsCard(text) || containsAadhaar(text) || containsPan(text) || containsApiKey(text) ||
        otpContext.containsMatchIn(text)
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
            "uninstall", "buy", "pay", "purchase", "transfer", "place order", "publish",
            "submit", "confirm", "accept", "allow", "continue", "install", "share", "post",
            "book", "withdraw", "reset", "delete account", "remove account", "format",
            "deactivate account", "clear data", "wipe data")) return null
    if ("cancel" !in dialog) return null
    val final = when {
        action in setOf("delete", "delete message") && "delete for me" in dialog -> "delete for me"
        else -> action
    }
    if (final !in dialog) return null
    val question = setOf("$action?", "confirm $action", "confirm $action?", "are you sure?",
        "$final?", "are you sure", "allow?", "ok?") + if (action.startsWith("delete"))
        setOf("delete this message?", "delete message?", "delete this item?") else emptySet()
    val rest = dialog - setOf(final, "cancel")
    if (rest.any { it.contains("everyone") || it.contains("permanent") || it.contains("all devices") }) return null
    if (rest.any { it !in prior && it !in question }) return null
    if (rest.any { RiskyActions.isRisky(it) && it !in question && it != final }) return null
    if (action in setOf("buy", "pay", "purchase", "transfer", "place order") &&
        rest.none { it in prior && it.any(Char::isDigit) }) return null
    if (action !in setOf("delete", "delete message", "erase") &&
        rest.none { it in prior && it !in question && it.length > 2 }) return null
    return final
}
