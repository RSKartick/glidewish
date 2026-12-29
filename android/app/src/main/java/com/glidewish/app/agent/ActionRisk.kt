package com.glidewish.app.agent

enum class Risk(val level: Int) { NONE(0), CHANGE(1), SEND(2), DELETE(3), MONEY(4), SECURITY(5) }

internal enum class ActionScope { ONE, BULK, PERMANENT }

internal data class RiskDeclaration(
    val risk: Risk, val effect: String, val userAsked: Boolean, val scope: ActionScope,
) {
    companion object {
        val fields = listOf("risk", "effect", "user_asked", "scope")

        fun parse(read: (String) -> Any?): RiskDeclaration? {
            val risk = (read("risk") as? String)?.let { word -> Risk.entries.find { it.name.equals(word, true) } }
                ?: return null
            val effect = (read("effect") as? String)?.trim()?.takeIf {
                it.length in 1..160 && it.none(Char::isISOControl)
            } ?: return null
            val asked = read("user_asked") as? Boolean ?: return null
            val scope = (read("scope") as? String)?.let { word -> ActionScope.entries.find { it.name.equals(word, true) } }
                ?: return null
            return RiskDeclaration(risk, effect, asked, scope)
        }
    }
}

internal object ActionRisk {
    val tools = setOf(
        "tap", "tap_text", "tap_control", "long_press", "double_tap", "pinch", "swipe", "scroll", "scroll_to",
        "type_text", "clear_text", "choose_document", "select_message", "quote_message", "delete_message",
        "delete_messages", "delete_my_messages_today", "set_toggle", "press_key", "open_app", "open_url",
        "close_recent_task", "handle_permission", "draw_on_canvas", "volume", "annotate_screen",
        "point_at", "clear_annotations",
    )

    private val security = Regex("""^(?:confirm )?(?:uninstall|install|sign in|log in|sign out|log out|allow|grant access|revoke access|factory(?: data)? reset|wipe data|clear (?:app )?data|(?:change|reset) (?:your )?(?:password|pin)|(?:delete|remove|deactivate) (?:your )?account)\b|अनुमति दें|इंस्टॉल|खाता हटाएं""")
    private val money = Regex("""^(?:confirm (?:and )?|submit )?(?:pay(?:ment)?|buy|purchase|checkout|place (?:your |the )?order|order (?:now|and pay)|send money|subscribe|start (?:a )?(?:free )?trial|transfer|withdraw|book)(?:\b|$)|भुगतान|पेमेंट|खरीदें|ट्रांसफर""")
    private val deletion = Regex("""^(?:confirm )?(?:delete|erase|discard|trash|format|(?:move|send) to (?:the )?(?:trash|bin)|empty (?:the )?(?:trash|bin)|remove (?:item|file|photo|message)|clear (?:all|history|conversation|chat))\b|डिलीट|हटाएं|मिटाएं""")
    private val send = Regex("""^(?:confirm )?(?:send|share|post|publish|tweet|call|dial|submit|forward)\b|भेजें|शेयर करें|पोस्ट करें|कॉल करें""")
    private val change = Regex("""^(?:save|apply|update|enable|disable|turn on|turn off|set|reset|rename|move|like|follow|unfollow|block|unblock|add to cart|mark as read)\b""")
    private val generic = setOf("ok", "okay", "confirm", "continue", "accept", "yes", "next", "done", "proceed")
    private val knownNavigation = setOf("back", "cancel", "close", "no", "not now", "dismiss", "search", "home", "menu", "settings", "details", "view", "open", "more options")
    private val bulk = Regex("""\b(?:all|multiple|bulk|selected items|messages|files|photos|conversation|history|chat)\b""")
    private val permanent = Regex("""\b(?:permanent(?:ly)?|forever|for everyone|format|empty (?:the )?(?:trash|bin))\b""")
    private val numberedBulk = Regex("""\b(?:[2-9]|[1-9]\d+|two|three|four|five|several)\s+\w+""")

    fun controlLabel(label: String): String = PolicyRules.normalizeLabel(label)
        .replace('_', ' ').replace(Regex("""^(?:button|btn|action)\s+"""), "")
        .replace(Regex("""\s+(?:button|btn)$"""), "")

    fun genericConfirmation(labels: List<String>) = labels.any { controlLabel(it) in generic }

    fun floor(labels: List<String>, checkable: Boolean = false): Risk = labels.maxOfOrNull { label ->
        val control = controlLabel(label)
        when {
            security.containsMatchIn(control) -> Risk.SECURITY
            money.containsMatchIn(control) -> Risk.MONEY
            deletion.containsMatchIn(control) -> Risk.DELETE
            send.containsMatchIn(control) -> Risk.SEND
            checkable || change.containsMatchIn(control) -> Risk.CHANGE
            else -> Risk.NONE
        }
    } ?: if (checkable) Risk.CHANGE else Risk.NONE

    fun unknownInSensitiveApp(pkg: String, labels: List<String>, floor: Risk): Boolean =
        RiskyActions.riskyPackage(pkg) && floor == Risk.NONE && labels.none { controlLabel(it) in knownNavigation }

    fun needsControlReview(pkg: String, labels: List<String>, floor: Risk, verifiedStoreSearch: Boolean): Boolean =
        (!verifiedStoreSearch && unknownInSensitiveApp(pkg, labels, floor)) ||
            (floor == Risk.NONE && labels.any { RiskyActions.isRisky(it) && controlLabel(it) !in generic })

    fun scope(declared: ActionScope, labels: List<String>, tool: String): ActionScope {
        val observed = when {
            labels.any { permanent.containsMatchIn(controlLabel(it)) } -> ActionScope.PERMANENT
            tool in setOf("delete_messages", "delete_my_messages_today") ||
                labels.any { bulk.containsMatchIn(controlLabel(it)) || numberedBulk.containsMatchIn(controlLabel(it)) } -> ActionScope.BULK
            else -> ActionScope.ONE
        }
        return maxOf(declared, observed)
    }

    data class Decision(val risk: Risk, val scope: ActionScope, val ask: Boolean)

    fun decide(
        declaration: RiskDeclaration, floor: Risk, scope: ActionScope,
        unknown: Boolean = false, outsideText: Boolean = false, exactRequest: Boolean = false,
    ): Decision {
        val risk = maxOf(declaration.risk, floor)
        val explicit = declaration.userAsked && exactRequest
        val ask = unknown || when (risk) {
            Risk.MONEY, Risk.SECURITY -> true
            Risk.DELETE -> scope != ActionScope.ONE || !explicit
            Risk.SEND -> outsideText || !explicit
            Risk.CHANGE -> !explicit
            Risk.NONE -> false
        }
        return Decision(risk, scope, ask)
    }

    private val negation = Regex("""(?i)\b(?:not|never|without|don['’]?t|except|before|unless|cancel|instead of|rather than)\b""")
    private val deleteRequest = Regex("""(?i)^\s*(?:(?:please|can you|could you|would you)\s+)*(?:delete|remove|erase|trash|discard)\b""")
    private val changeRequest = Regex("""(?i)^\s*(?:(?:please|can you|could you|would you)\s+)*(?:set|turn|enable|disable|switch|toggle|save|change|apply|update|rename|move|clear|draw|raise|lower|increase|decrease|mute|unmute|close|dismiss|remove|lock|type|enter|write)\b""")

    private fun containsWords(text: String, part: String): Boolean {
        val whole = UrlPolicy.words(text).joinToString(" ")
        val wanted = UrlPolicy.words(part).joinToString(" ")
        return wanted.isNotEmpty() && " $wanted " in " $whole "
    }

    fun exactSend(request: String, recipient: String?, draft: String?): Boolean {
        if (recipient.isNullOrBlank() || draft.isNullOrBlank() ||
            !ChatConfirmation.direct(request, "send", textChat = true)) return false
        val body = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(draft) + "(?![\\p{L}\\p{N}])")
            .findAll(request).singleOrNull() ?: return false
        val before = UrlPolicy.words(request.take(body.range.first)).joinToString(" ")
        val after = UrlPolicy.words(request.drop(body.range.last + 1)).joinToString(" ")
        val name = UrlPolicy.words(recipient).joinToString(" ").ifBlank { return false }
        val head = "(?:(?:please|can you|could you|would you) )*(?:send|text|message|dm|reply)(?: (?:a message|this|this message|the message))?"
        val recipientFirst = Regex("$head(?: to)? ${Regex.escape(name)}(?: saying| with| this)?")
        val recipientLast = Regex("to ${Regex.escape(name)}(?: please)?")
        return (recipientFirst.matches(before) && after in setOf("", "please")) ||
            (Regex(head).matches(before) && recipientLast.matches(after))
    }

    fun namedDeleteTarget(labels: List<String>): String? = labels.mapNotNull { label ->
        val name = Regex("""^(?:delete|erase|remove|trash|discard)\s+(.+)$""")
            .matchEntire(controlLabel(label))?.groupValues?.get(1)?.trim() ?: return@mapNotNull null
        name.takeUnless { it in setOf("item", "file", "photo", "message", "for me", "for everyone", "forever", "permanently", "all") ||
            it.startsWith("selected ") || it.startsWith("this ") }
    }.distinct().singleOrNull()

    fun paymentAmount(labels: List<String>): String? = labels.flatMap { label ->
        Regex("""(?:[$€£₹]\s*\d[\d,.]*|\b(?:usd|eur|gbp|inr)\s+\d[\d,.]*)""", RegexOption.IGNORE_CASE)
            .findAll(label).map { it.value.lowercase().filterNot(Char::isWhitespace).replace(",", "") }.toList()
    }.distinct().singleOrNull()

    fun exactDelete(request: String, target: String): Boolean {
        val command = deleteRequest.find(request) ?: return false
        // A relative reference ("the message before the hi message") is resolved and
        // verified against the visible chat before deletion, never by a bare word match.
        if (ChatChecks.previousReference(request) != null) return false
        return !negation.containsMatchIn(request) && target.isNotBlank() &&
            containsWords(request.substring(command.range.last + 1), target)
    }

    fun exactChange(request: String, control: String, state: String = ""): Boolean =
        changeRequest.containsMatchIn(request) && !negation.containsMatchIn(request) && containsWords(request, control) &&
            (state.isBlank() || containsWords(request, state) ||
                (state.equals("ON", true) && containsWords(request, "enable")) ||
                (state.equals("OFF", true) && containsWords(request, "disable")))

    private val dictationIntent = Regex(
        """^\s*(?:(?:hey|hi|ok|okay|please|just|now|can you|could you|would you)\s+)*""" +
            """(?:type|enter|write|fill|draft|dictate|compose|send|text|message|dm|reply|post|share|""" +
            """create|make|add|search|find|look up|save)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * The whole typed text appears verbatim (word-bounded, case-insensitive) in a request
     * that starts with a write/draft/send instruction, and the request is not negated.
     * A read-only request or screen/app text can never authorize input; the user's own
     * spoken instruction must carry both the intent and the exact payload.
     */
    fun spokenText(request: String, typed: String): Boolean {
        val body = typed.trim()
        if (body.isEmpty() || negation.containsMatchIn(request) || !dictationIntent.containsMatchIn(request))
            return false
        return Regex("(?i)(?<![\\p{L}\\p{N}])" + Regex.escape(body) + "(?![\\p{L}\\p{N}])")
            .containsMatchIn(request)
    }
}

internal data class ApprovedEffect(
    val app: String, val effect: String, val risk: Risk, val scope: ActionScope, val observedTarget: String? = null,
)

/** An approval travels only along the observed modal opened by the preceding action. */
internal class ActionApproval {
    private var previous: ApprovedEffect? = null
    private var nextDialog: String? = null
    private var approvedByUser = false
    private val pressed = mutableSetOf<Pair<String, String>>()

    fun covers(effect: ApprovedEffect, dialog: String?, control: String, eligible: Boolean): Boolean {
        val original = previous ?: return false
        if (!eligible || effect.copy(observedTarget = null) != original.copy(observedTarget = null) ||
            dialog == null || dialog != nextDialog || wasPressed(dialog, control)) return false
        val nextTarget = effect.observedTarget ?: return true
        return nextTarget == original.observedTarget
    }

    fun wasPressed(screen: String, control: String): Boolean = screen to control in pressed

    fun reserve(screen: String, control: String) = pressed.add(screen to control)

    fun advance(effect: ApprovedEffect?, before: String, afterDialog: String?, explicitlyApproved: Boolean = true) {
        val continuedTarget = previous?.observedTarget.takeIf {
            before == nextDialog && previous?.copy(observedTarget = null) == effect?.copy(observedTarget = null)
        }
        nextDialog = afterDialog?.takeUnless { it == before || effect == null }
        previous = if (nextDialog == null) null else effect
            ?.copy(observedTarget = effect.observedTarget ?: continuedTarget)
        approvedByUser = nextDialog != null && explicitlyApproved
    }

    fun clearChain() {
        previous = null
        nextDialog = null
    }

    fun hasExplicitApproval(dialog: String?) = pending(dialog) && approvedByUser

    fun pending(dialog: String?) = dialog != null && dialog == nextDialog

    fun expectedInDialog(app: String, dialog: String?): ApprovedEffect? =
        previous?.takeIf { pending(dialog) && it.app == app }
}
