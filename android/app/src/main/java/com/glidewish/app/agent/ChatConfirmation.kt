package com.glidewish.app.agent

/** Applied only after the normal tool gate and exact chat target checks. */
internal object ChatConfirmation {
    const val DEFAULT = false

    private val quotedMessage = Regex(""""[^"\r\n]*"|“[^”\r\n]*”|(?<!\w)'[^'\r\n]*'(?!\w)|‘[^’\r\n]*’""")
    private val caution = Regex("""\b(?:no|not|never|don['’]?t|cancel|stop|wait|without|confirm|if|whether|unless|button|everyone)\b""")
    // "Before" is temporal in references such as "the message before the hi message",
    // but still signals a pause/condition in "wait before deleting" or "before I change my mind".
    private val beforeCaution = Regex(
        """\b(?:wait|stop|pause|check|think|ask|confirm)\b[^.!?]{0,40}\bbefore\b|""" +
            """\bbefore\s+(?:you\s+)?(?:do|deleting|sending|typing|writing|entering|changing|acting|proceeding|continuing|tapping|anything)\b|""" +
            """\bbefore\s+(?:i|we|you|he|she|they|anyone|someone)\b""",
        RegexOption.IGNORE_CASE,
    )
    private fun beforeUnclear(request: String, words: String): Boolean =
        beforeCaution.containsMatchIn(words) ||
            (Regex("""\bbefore\b""").containsMatchIn(words) && ChatChecks.previousReference(request) == null)
    // Match a command clause, not a mention such as "read the text" or "type send".
    private const val COMMAND = """(?:^|[,.!]\s*|\b(?:and|then|now)\s+)(?:(?:please|can you|could you|would you|i want you to|just|go ahead and|in (?:this|that|the same|the current) chat)\s+)*"""
    private val send = Regex(COMMAND + """(?:send|text|reply|respond|write back)\b""")
    // "message Sam ..." / "dm Sam ..." is a send command, but "message from Sam" is not.
    private val message = Regex(COMMAND + """(?:message|dm)\s+(?!from\b|history\b|list\b|notifications?\b)\S""")
    private val delete = Regex(COMMAND + """(?:delete|remove|erase)\b""")
    private val bulkDelete = Regex("""\b(?:all|entire|whole|every)\b|\b(?:delete|remove|erase)\s+(?:(?:the|this|that)\s+)?(?:chat|conversation|history|thread)\b""")
    private val messageCount = Regex("""\b(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\s+(?:(?:earlier|older|newer|recent|selected|test|chat)\s+)*messages?\b""")
    private val relativeCount = Regex("""\b(?:delete|remove|erase)\s+(?:the\s+)?(?:first|last|next|newest|oldest)\s+(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\b""")
    private val numbers = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
    private val myMessagesToday = Regex(
        COMMAND + """(?:delete|remove|erase)\s+(?:all\s+(?:the\s+)?|the\s+|every\s+)?(?:messages?\s+(?:that\s+)?i\s+sent|my\s+sent\s+messages?)\s+today\b"""
    )
    private val quotedReply = Regex("""\b(?:reply|respond)\s+(?:directly\s+)?(?:to|on)\s+(?:(?:the|this|that|a|his|her|their|my|your|last|earlier|older|newest|selected|specific)\s+)*messages?\b|\b(?:reply|respond)\s+(?:directly\s+)?(?:to|on)\s+…|\b(?:quote|tag)\s+(?:the|this|that|a)\s+message\b""")
    private val sendCount = Regex("""\b(\d+|one|two|three|four|five|six|seven|eight|nine|ten)\s+(?:separate\s+|different\s+)?messages\b""")
    private val word = Regex("""[\p{L}\p{N}]+""")

    fun needsQuotedReply(request: String): Boolean =
        quotedReply.containsMatchIn(quotedMessage.replace(request.lowercase(), "…"))

    private fun normalizedWords(text: String): String = word.findAll(text.lowercase()).joinToString(" ") {
        val number = numbers.indexOf(it.value)
        if (number >= 0) number.toString() else it.value
    }

    fun allowsAdditionalSend(request: String, prior: Set<String>, draft: String): Boolean {
        if (!direct(request, "send", textChat = true)) return false
        val bodies = (prior + draft).map(::normalizedWords)
        if (bodies.any(String::isBlank) || bodies.distinct().size != prior.size + 1) return false
        val outsideQuotes = quotedMessage.replace(request.lowercase(), "…")
        val count = sendCount.find(outsideQuotes)?.groupValues?.get(1)?.let {
            it.toIntOrNull() ?: numbers.indexOf(it)
        }
        if (count != null) return bodies.size <= count
        val splitRequest = Regex("""\b(?:and|then|followed by)\b""").containsMatchIn(outsideQuotes) ||
            quotedMessage.findAll(request).count() >= 2
        if (!splitRequest) return false
        val spoken = " ${normalizedWords(request)} "
        return bodies.all { spoken.contains(" $it ") }
    }

    fun allowsMyMessagesToday(request: String): Boolean {
        val words = quotedMessage.replace(request.trim().lowercase(), "…")
        return !caution.containsMatchIn(words) && !beforeUnclear(request, words) && myMessagesToday.containsMatchIn(words) &&
            !Regex("""\b(?:across|every chat|all chats|all conversations|yesterday|except|other than)\b""").containsMatchIn(words)
    }

    fun allowsLocalDeleteCount(request: String, count: Int): Boolean {
        if (count < 1 || !direct(request, "delete", localDelete = true)) return false
        val withoutQuotes = quotedMessage.replace(request.lowercase(), "…")
        val requested = (messageCount.find(withoutQuotes) ?: relativeCount.find(withoutQuotes))?.groupValues?.get(1)?.let {
            it.toIntOrNull() ?: numbers.indexOf(it)
        }
        if (requested != null) return requested == count
        if (Regex("""\bboth\b""").containsMatchIn(withoutQuotes)) return count == 2
        val plural = Regex("""\b(?:messages|them|these|those|ones)\b""").containsMatchIn(withoutQuotes) ||
            quotedMessage.findAll(request).count() >= 2
        return count == 1 || plural
    }

    fun direct(
        request: String, action: String, textChat: Boolean = false, localDelete: Boolean = false,
        enabled: Boolean = DEFAULT, extraRisk: Boolean = false,
    ): Boolean {
        // Quoted text is the message body, so it neither grants nor withdraws permission.
        val words = quotedMessage.replace(request.trim().lowercase(), "…")
        if (enabled || extraRisk || caution.containsMatchIn(words) || beforeUnclear(request, words)) return false
        return when (action) {
            "send" -> textChat && (send.containsMatchIn(words) || message.containsMatchIn(words))
            "delete" -> localDelete && delete.containsMatchIn(words) && !bulkDelete.containsMatchIn(words)
            else -> false
        }
    }
}
