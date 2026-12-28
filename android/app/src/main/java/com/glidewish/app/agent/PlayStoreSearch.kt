package com.glidewish.app.agent

/** Recognizes search preparation for the app named in the current user request. */
internal object PlayStoreSearch {
    const val PACKAGE = "com.android.vending"
    private const val STORE_NAME = """(?:the )?(?:(?:google )?play store|google play)"""
    private val requestPattern = Regex(
        """^(?:(?:please|can you|could you|would you|let's|let) )*""" +
            """(?:(?:open(?: up)?|launch|go to) $STORE_NAME(?:[,.]| and(?: then)?| then)? )?""" +
            """(?<verb>install|download|find|look up|search(?: for)?) (?<app>.+?)""" +
            """(?: (?:on|in|from) $STORE_NAME)?""" +
            """(?<installAfter>,? (?:and(?: then)?|then) install it)?(?: for me)?(?:,? please)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val appName = Regex("""[\p{L}\p{M}\p{N}][\p{L}\p{M}\p{N} .’'&+()_-]{0,79}""")
    private val extraInstruction = Regex(
        """\b(?:(?:and|but|then) (?:open|install|download|search|send|delete|uninstall)|(?:do not|don't|never) (?:install|download))\b""",
        RegexOption.IGNORE_CASE,
    )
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
    ): String? {
        val parsed = parse(request) ?: return null
        val verb = parsed.groups["verb"]?.value.orEmpty()
        if (!verb.equals("install", true) && !verb.equals("download", true) && parsed.groups["installAfter"] == null)
            return null
        val query = namedApp(parsed) ?: return null
        val requestedSearch = when (call.name) {
            "open_app" -> PolicyRules.normalize(openedApp) in
                setOf("playstore", "googleplay", "googleplaystore", "comandroidvending", "comgoogleandroidvending")
            "tap", "tap_text" -> isStore(foreground) && isStore(target.packageName) &&
                target.key.isNotBlank() && !target.ambiguous && !target.partialRisky && searchControl(controls)
            "type_text" -> isStore(foreground) && matchesApp(call.text, query)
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
        if (!isStore(target.packageName) || target.key.isBlank() || target.ambiguous ||
            target.partialRisky || inDialog) return false
        val namedApp = parse(request)?.let(::namedApp) ?: return false
        return when (call.name) {
            "tap", "tap_text" -> searchControl(controls) &&
                (editorText.isNullOrBlank() || matchesApp(editorText, namedApp))
            "type_text" -> target.isSearchField && !target.isAddressBar && editorText != null &&
                matchesApp(call.text, namedApp)
            else -> false
        }
    }

    private fun parse(request: String): MatchResult? =
        requestPattern.matchEntire(request.replace('’', '\'').replace(Regex("\\s+"), " ").trim().trimEnd('.', '!', '?'))

    private fun namedApp(parsed: MatchResult): String? =
        parsed.groups["app"]?.value?.trim()?.trim('"', '“', '”')?.takeIf {
            appName.matches(it) && !extraInstruction.containsMatchIn(it)
        }

    private fun searchControl(controls: List<String>): Boolean =
        controls.any { ActionRisk.controlLabel(it).trimEnd('…') in searchLabels } &&
            ActionRisk.floor(controls) == Risk.NONE && controls.none(RiskyActions::isRisky)

    private fun matchesApp(text: String, namedApp: String): Boolean =
        PolicyRules.normalizeLabel(text).replace('’', '\'') == PolicyRules.normalizeLabel(namedApp).replace('’', '\'')
}
