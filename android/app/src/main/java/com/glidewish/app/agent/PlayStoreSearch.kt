package com.glidewish.app.agent

/** Recognizes search preparation for the app named in the current user request. */
internal object PlayStoreSearch {
    private const val STORE_NAME = """(?:the )?(?:(?:google )?play store|google play)"""
    private val requestPattern = Regex(
        """^(?:(?:please|can you|could you|would you|let's|let) )*""" +
            """(?:(?:open(?: up)?|launch|go to) $STORE_NAME(?:[,.]| and(?: then)?| then)? )?""" +
            """(?:install|download|find|look up|search(?: for)?) (.+?)""" +
            """(?: (?:on|in|from) $STORE_NAME)?""" +
            """(?:,? (?:and(?: then)?|then) install it)?(?: for me)?(?:,? please)?$"""
    )
    private val searchLabels = setOf(
        "search", "search apps & games", "search apps and games", "search for apps & games",
        "search for apps and games", "search google play", "search play store",
        "search box", "search bar", "search icon", "search tab",
        "search box text", "search box text input", "search box idle text",
    )

    fun isStore(packageName: String): Boolean =
        packageName == "com.android.vending" || packageName == "com.google.android.vending"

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
        val namedApp = requestPattern.matchEntire(PolicyRules.normalizeLabel(request).replace('’', '\''))
            ?.groupValues?.get(1)?.trim()
            ?.takeIf { it.any(Char::isLetterOrDigit) } ?: return false
        return when (call.name) {
            "tap", "tap_text" -> controls.any { ActionRisk.controlLabel(it).trimEnd('…') in searchLabels } &&
                ActionRisk.floor(controls) == Risk.NONE && controls.none(RiskyActions::isRisky) &&
                (editorText.isNullOrBlank() || matchesApp(editorText, namedApp))
            "type_text" -> target.isSearchField && !target.isAddressBar && editorText != null &&
                matchesApp(call.text, namedApp)
            else -> false
        }
    }

    private fun matchesApp(text: String, namedApp: String): Boolean =
        PolicyRules.normalizeLabel(text).replace('’', '\'') == namedApp
}
