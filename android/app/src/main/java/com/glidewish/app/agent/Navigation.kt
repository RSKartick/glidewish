package com.glidewish.app.agent

internal object VoiceOverride {
    private val correction = Regex("""(?i)\b(stop|cancel|wait|hold on|actually|instead|wrong|don't|do not|never mind|scratch that)\b""")
    fun detect(text: String) = correction.containsMatchIn(text.replace('’', '\''))
}

/** Only a changed screen or a new user turn permits another Back. */
internal class BackGuard {
    private var last: String? = null
    fun allow(screen: String?) = screen != null && screen != "no-root" && last != screen
    fun record(screen: String?) { last = screen }
    fun clear() { last = null }
}

internal data class DocumentTarget(val filename: String, val recipient: String) {
    fun valid() = filename.length in 3..220 && recipient.length in 1..100 &&
        filename.contains('.') && filename.none { it == '/' || it == '\\' } &&
        !filename.startsWith('.') && recipient.isNotBlank() &&
        (filename + recipient).none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

    fun preview(labels: List<String>): Boolean {
        if (!valid() || labels.count { it == filename } != 1) return false
        val targets = setOf(recipient, "Send to $recipient", "To: $recipient")
        if (labels.count { it in targets } != 1 || recipient == filename) return false
        return labels.none {
            (it != filename && it !in targets && Regex(""".+\.[a-zA-Z0-9]{1,8}""").matches(it)) ||
                Regex("""(?i)\b(?:[2-9]|\d{2,}) (?:files|documents|recipients|selected)\b""").containsMatchIn(it)
        }
    }
}
