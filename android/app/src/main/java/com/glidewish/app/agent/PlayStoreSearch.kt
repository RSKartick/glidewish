package com.glidewish.app.agent

/** Recognizes search preparation for the app named in the current user request. */
internal object PlayStoreSearch {
    const val PACKAGE = "com.android.vending"
    private const val STORE_NAME = """(?:the )?(?:(?:google )?play store|google play)"""
    private const val POLITE = """(?:(?:please|just|now|actually|so|ok|okay|hey|well|let|""" +
        """can\s+you|could\s+you|would\s+you|will\s+you|let(?:'s|\s+me)?|""" +
        """i\s+(?:want|need|would\s+like|wanna|really\s+want)\s+(?:you\s+)?to|""" +
        """i'd\s+like\s+(?:you\s+)?to|we\s+(?:want|need|would\s+like)\s+(?:you\s+)?to|""" +
        """we'd\s+like\s+(?:you\s+)?to)[,\s]+)*"""
    private val requestPattern = Regex(
        """^$POLITE""" +
            """(?:(?:open(?: up)?|launch|go\s+to)\s+$STORE_NAME\s*[,.]?\s*(?:(?:and\s+then|then|and)\s+)?)?""" +
            """(?<verb>install|download|find|look\s+up|search(?:\s+for)?)\s+(?:the\s+app\s+(?:called|named)\s+)?(?<app>.+?)""" +
            """(?<tail>(?:\s+(?:on|in|from)\s+$STORE_NAME|\s*,?\s*(?:and\s+then|and|then)\s+install\s+it|\s+for\s+me|\s+now|\s*,?\s*please)*)$""",
        RegexOption.IGNORE_CASE,
    )
    // Reject cancellation, negation and multi-app instructions before extracting a query.
    private val blocked = Regex(
        """\b(?:not|never|without|unless|cancel|stop|wait|don'?t|dont|do\s+not|""" +
            """cannot|can't|cant|won't|wont|shouldn't|should\s+not|must\s+not)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val leadingContrast = Regex(
        """^(?:(?:please|ok|okay|actually|so|well)[,\s]+)*(?:instead\s+of|rather\s+than)\s+.*?""" +
            """(?:,\s*|\s+(?=(?:i|we)\b|(?:please|just|now|actually)\b|""" +
            """(?:can|could|would|will)\s+you\b|let(?:'s|\s+me)?\b|""" +
            """(?:install|download|find|look\s+up|search)\b))""",
        RegexOption.IGNORE_CASE,
    )
    private val trailingContrast = Regex(
        """\s*,?\s*(?:instead\s+of|rather\s+than)\s+.+$""",
        RegexOption.IGNORE_CASE,
    )
    private val appName = Regex("""[\p{L}\p{M}\p{N}][\p{L}\p{M}\p{N} .’'&+()_-]{0,79}""")
    private val extraInstruction = Regex(
        """\b(?:(?:and|but|then|also)\s+(?:open|install|download|search|find|uninstall|delete|remove|send|buy|purchase)|""" +
            """(?:do\s+not|don't|never)\s+(?:install|download))\b""",
        RegexOption.IGNORE_CASE,
    )
    private val appConnector = Regex("""\b(?:and|then|also|but|plus)\b""", RegexOption.IGNORE_CASE)
    private val searchLabels = setOf(
        "search", "search apps & games", "search apps and games", "search for apps & games",
        "search for apps and games", "search google play", "search play store",
        "search box", "search bar", "search icon", "search tab",
        "search box text", "search box text input", "search box idle text",
    )

    fun isStore(packageName: String): Boolean =
        packageName == PACKAGE || packageName == "com.google.android.vending"

    /**
     * The launch replaces the proposed search input, so the query can come only from the
     * user's install request. The resulting Store screen still uses the normal action gate.
     */
    fun installQuery(
        call: GateCall,
        target: GateTarget,
        controls: List<String>,
        request: String,
        openedApp: String,
        foreground: String,
        inDialog: Boolean = false,
    ): String? {
        // A Store-owned search editor can be in a dialog. Opening read-only search
        // results here avoids typing into that dialog or submitting its current input.
        val editorAction = call.name == "type_text" || call.isEnter
        if (inDialog && (!editorAction || !isStore(target.packageName))) return null
        val parsed = parse(request) ?: return null
        if (!parsed.verb.equals("install", true) && !parsed.verb.equals("download", true) && !parsed.installAfter)
            return null
        val query = parsed.app
        val requestedSearch = when (call.name) {
            "open_app" -> PolicyRules.normalize(openedApp) in
                setOf("playstore", "googleplay", "googleplaystore", "comandroidvending", "comgoogleandroidvending")
            "tap", "tap_text" -> isStore(foreground) && isStore(target.packageName) &&
                target.key.isNotBlank() && !target.ambiguous && !target.partialRisky && searchControl(controls)
            "type_text" -> isStore(foreground) && isStore(target.packageName) && matchesApp(call.text, query)
            "press_key" -> call.isEnter && isStore(foreground) && isStore(target.packageName) &&
                target.isSearchField && matchesApp(target.fieldText, query)
            else -> false
        }
        return query.takeIf { requestedSearch }
    }

    fun authorizes(
        call: GateCall,
        target: GateTarget,
        controls: List<String>,
        request: String,
        editorText: String?,
        inDialog: Boolean,
    ): Boolean {
        if (!isStore(target.packageName) || target.key.isBlank() || target.ambiguous || target.partialRisky) return false
        val namedApp = parse(request)?.app ?: return false
        val verifiedEditor = target.isSearchField && !target.isAddressBar && editorText != null
        // Search preparation for the app the user named: tapping the search box, typing
        // the exact name, submitting it, and opening the named app's own result card.
        // Anything else (especially Install), and any Store dialog, keeps its normal gate.
        val namedCardTap = !inDialog && ActionRisk.floor(controls) == Risk.NONE &&
            controls.none(RiskyActions::isRisky) && controls.any { matchesApp(it, namedApp) }
        return when (call.name) {
            "tap", "tap_text" -> (!inDialog && searchControl(controls) &&
                (editorText.isNullOrBlank() || matchesApp(editorText, namedApp))) || namedCardTap
            "type_text" -> verifiedEditor && matchesApp(call.text, namedApp)
            "press_key" -> call.isEnter && verifiedEditor && matchesApp(editorText.orEmpty(), namedApp)
            else -> false
        }
    }

    fun editorRisk(call: GateCall, declaration: RiskDeclaration, verifiedSearch: Boolean): RiskDeclaration =
        if (verifiedSearch && (call.name == "type_text" || call.isEnter)) declaration.copy(risk = Risk.NONE)
        else declaration

    private data class Request(val verb: String, val app: String, val installAfter: Boolean)

    private fun parse(request: String): Request? {
        var text = request.replace('’', '\'').replace(Regex("\\s+"), " ").trim().trimEnd('.', '!', '?')
        if (blocked.containsMatchIn(text)) return null
        leadingContrast.find(text)?.let { match ->
            if (extraInstruction.containsMatchIn(match.value)) return null
            text = text.substring(match.range.last + 1).trimStart(' ', ',')
        }
        trailingContrast.find(text)?.let { match ->
            if (extraInstruction.containsMatchIn(match.value)) return null
            text = text.substring(0, match.range.first).trimEnd(' ', ',')
        }
        val match = requestPattern.matchEntire(text) ?: return null
        val app = match.groups["app"]?.value?.trim()?.trim('"', '“', '”') ?: return null
        if (!appName.matches(app) || extraInstruction.containsMatchIn(app) || appConnector.containsMatchIn(app))
            return null
        val tail = match.groups["tail"]?.value.orEmpty()
        return Request(
            match.groups["verb"]?.value.orEmpty(),
            app,
            Regex("""\binstall\s+it\b""", RegexOption.IGNORE_CASE).containsMatchIn(tail),
        )
    }

    private fun searchControl(controls: List<String>): Boolean =
        controls.any { ActionRisk.controlLabel(it).trimEnd('…') in searchLabels } &&
            ActionRisk.floor(controls) == Risk.NONE && controls.none(RiskyActions::isRisky)

    private fun matchesApp(text: String, namedApp: String): Boolean =
        PolicyRules.normalizeLabel(text).replace('’', '\'') == PolicyRules.normalizeLabel(namedApp).replace('’', '\'')
}
