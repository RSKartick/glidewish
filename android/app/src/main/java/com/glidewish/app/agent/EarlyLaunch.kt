package com.glidewish.app.agent

import java.util.Locale

/** Only reversible foreground launches may use revisable speech. */
internal object EarlyLaunch {
    data class App(val label: String, val packageName: String, val browser: Boolean = false)
    private val words = Regex("""[\p{L}\p{N}]+""")
    private val command = Regex("""^(?:(?:hey glidewish|please|can you|could you|would you|now)\s+)*(?:open|launch|start)\s+""")
    private val afterName = Regex("""^\s*(?:(?:and|then|to|so)\b|[,.;]|$)""")
    private val deferred = Regex("""\b(?:don't|dont|do not|never|cancel|stop|wait|unless|instead)\b""")

    fun match(partialSpeech: String, apps: List<App>): App? {
        val speech = partialSpeech.trim().lowercase(Locale.ROOT).replace('’', '\'')
        if (speech.isBlank() || deferred.containsMatchIn(speech)) return null
        val prefix = command.find(speech)
        val rest = prefix?.let { speech.substring(it.range.last + 1) }
        val matches = apps.filter { app ->
            val label = words.findAll(app.label.lowercase(Locale.ROOT)).map { it.value }.joinToString(" ")
            if (label.isBlank()) return@filter false
            val names = if (app.browser && !label.endsWith("browser")) listOf(label, "$label browser") else listOf(label)
            names.any { name ->
                if (rest != null) {
                    rest.startsWith(name) && afterName.find(rest.substring(name.length)) != null &&
                        // Match the whole name, including when followed by a conjunction.
                        (rest.length == name.length || !rest[name.length].isLetterOrDigit())
                } else {
                    Regex("^" + Regex.escape(name) + """\s*[, ]\s*(?:please\s+)?(?:open|launch)\b(?:\s+it\b)?""")
                        .find(speech)?.let { afterName.find(speech.substring(it.range.last + 1)) != null } == true
                }
            }
        }.distinctBy { it.packageName }
        val target = matches.singleOrNull() ?: return null
        val tail = rest?.trimEnd(',', '.', ';') ?: return target
        // A bare 'Open Brave' may still become 'Open Brave Beta'. Wait for a boundary.
        if (apps.any { it.packageName != target.packageName && it.label.lowercase(Locale.ROOT).startsWith("$tail ") }) return null
        return target
    }
}
