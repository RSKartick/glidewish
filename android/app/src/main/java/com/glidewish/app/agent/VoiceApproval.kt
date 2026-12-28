package com.glidewish.app.agent

internal object VoiceApproval {
    private val reply = Regex(
        """(?i)(?:(?:yes|yeah|yep|sure|ok|okay)(?:[, ]+\s*(?:please|go ahead|do it|i confirm))?|(?:please )?(?:go ahead|do it|proceed|confirm|i confirm))[.!]?"""
    )

    fun accepts(finalReply: String?): Boolean = reply.matches(finalReply.orEmpty().trim())

    fun sameQuestion(expected: String, spoken: String) = UrlPolicy.words(expected) == UrlPolicy.words(spoken)

    fun readBack(request: String, speech: String): Boolean {
        fun words(value: String) = value.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        val spoken = words(speech)
        val expected = words(request).replaceFirst(
            Regex("""^(?:(?:please|can you|could you|would you|i want you to) )+"""), ""
        )
        if (expected.isEmpty() || !" $spoken ".contains(" $expected ")) return false
        return Regex("""\b(?:should i|shall i|may i|do you want me to|would you like me to|do you confirm|can i proceed|please confirm|is that (?:right|correct|okay))\b""")
            .containsMatchIn(spoken) || (speech.trimEnd().endsWith("?") && spoken.startsWith("allow "))
    }

    fun prompt(request: String, detail: String): String? {
        val task = request.trim()
        // ToolGate appends diagnostic window labels after the action. Do not narrate them.
        val action = detail.substringBefore("\nApp: ").trim()
        if (task.isBlank() || task.length >= 400 || action.isBlank() || action.length > 450) return null
        if (PrivacyRules.protectedCommand(task) || PrivacyRules.secretInput(task) ||
            PrivacyRules.protectedCommand(action) || PrivacyRules.secretInput(action)) return null
        return "You asked me to $task. $action Should I proceed?"
    }
}
