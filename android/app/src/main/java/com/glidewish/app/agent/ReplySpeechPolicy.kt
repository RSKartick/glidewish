package com.glidewish.app.agent

import java.util.Locale

/**
 * Decides whether a model reply should be spoken aloud or shown only as a caption.
 *
 * Small action confirmations ("Done.", "Opened Chrome.", "Bluetooth is now on.") are
 * caption-only so the assistant does not chatter after every small task. Real answers
 * to questions, clarifications and failures are still spoken.
 */
object ReplySpeechPolicy {
    private val FAILURE_PHRASES = listOf(
        "couldn't", "could not", "can't", "cannot", "can not", "failed", "unable",
        "not found", "didn't", "did not", "won't", "will not", "sorry", "error",
        "blocked", "not visible", "not sure", "no recent task", "no match", "unavailable",
        "refused", "cancelled", "canceled"
    )

    private val QUESTION_WORDS = listOf(
        "what", "why", "how", "when", "where", "who", "which", "whose",
        "is", "are", "was", "were", "do", "does", "did",
        "can", "could", "should", "would", "will", "shall", "may", "might",
        "have", "has", "had"
    )

    private val REQUEST_QUESTION_STARTS = QUESTION_WORDS + listOf(
        "what's", "who's", "where's", "how's", "when's",
        "tell me", "explain", "read", "describe", "list", "show me", "give me"
    )

    // Polite voice requests ("Can you open Chrome?", "Could you turn on Bluetooth?")
    // are commands, not information questions, so their tiny confirmation stays caption-only.
    private val COMMAND_VERBS = setOf(
        "open", "close", "turn", "set", "switch", "toggle", "play", "pause", "stop",
        "start", "launch", "call", "text", "message", "send", "search", "take", "go",
        "tap", "click", "swipe", "scroll", "lock", "unlock", "mute", "unmute",
        "increase", "decrease", "raise", "lower", "add", "create", "delete", "remove",
        "install", "uninstall", "enable", "disable", "connect", "disconnect", "refresh",
        "clear", "type", "write", "put", "change", "move", "copy", "paste", "share"
    )

    private val ACK_PATTERNS = listOf(
        // Pure acknowledgements
        Regex("^(done|all done|finished|completed|task complete|okay|ok|okey|sure|got it|noted|understood|alright|all right|cool|great|nice|no problem|you'?re welcome|anytime|my pleasure|here you go|there you go|that'?s done|it'?s done|that'?s it)\\b[.!\\s]*$"),
        // "Your tab is closed." / "Glidewish was closed from Recents."
        Regex("^(your|the|it|that|this|glidewish)\\b.{0,48}\\b(is|was|are|were|has been) (now )?(closed|done|opened|turned (on|off)|switched (on|off)|dismissed|removed|deleted|saved|set|updated|enabled|disabled)\\b"),
        // Action confirmations at the start of the reply
        Regex("^(opened|closed|turned|switched|enabled|disabled|tapped|clicked|typed|entered|set|sent|called|played|paused|resumed|increased|lowered|muted|unmuted|scrolled|saved|created|deleted|removed|added|navigated|went|pressed|toggled|cleared|selected|copied|pasted|shared|refreshed|reached|waited|started|stopped|launched|dismissed|swiped|hid|shown|updated|installed|uninstalled|connected|disconnected|copied)\\b"),
        // First-person action confirmations
        Regex("^i (opened|closed|turned|switched|enabled|disabled|tapped|clicked|typed|entered|set|sent|called|played|paused|resumed|started|stopped|launched|dismissed|swiped|cleared|saved|created|deleted|removed|added|found|updated|fixed|copied|pasted|shared|scrolled|toggled|did)\\b"),
        // State-change confirmations such as "Bluetooth is now on." / "Wi-Fi is off."
        Regex("\\b(is|are) (now )?(on|off|done|closed|open|enabled|disabled|connected|disconnected)\\b"),
        Regex("\\balready (on|off|done|enabled|disabled|open|closed|connected)\\b"),
        Regex("\\b(now|has been) (on|off|done|closed|opened|enabled|disabled|turned (on|off)|switched (on|off))\\b"),
        Regex("\\bturned (on|off)\\b")
    )

    fun hasFailure(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        // "No problem." is a friendly acknowledgement, not a failure.
        val cleaned = lower.replace("no problem", " ").replace("no worries", " ")
        return FAILURE_PHRASES.any { cleaned.contains(it) }
    }

    /** True when the reply is a short action/acknowledgement confirmation. */
    fun looksLikeCaptionAck(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty() || hasFailure(lower) || lower.contains('?')) return false
        return ACK_PATTERNS.any { it.containsMatchIn(lower) }
    }

    fun isUserQuestion(request: String): Boolean {
        val clean = request.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return false
        val words = clean.split(Regex("\\s+"))
            .map { it.replace(Regex("[^a-z']"), "") }
            .filter { it.isNotEmpty() }
        val firstWord = words.firstOrNull().orEmpty()
        // Polite action requests such as "Can you open Chrome?" are commands.
        if (firstWord in setOf("can", "could", "would", "will") && words.size >= 3 &&
            words[1] in setOf("you", "u") && words[2] in COMMAND_VERBS
        ) {
            return false
        }
        if (clean.contains('?')) return true
        if (firstWord in QUESTION_WORDS) return true
        return REQUEST_QUESTION_STARTS.any { start ->
            clean == start || clean.startsWith("$start ") || clean.startsWith("$start'")
        }
    }

    /** True once the text looks like a complete sentence or question. */
    fun isSentenceComplete(text: String): Boolean {
        val clean = text.trimEnd()
        if (clean.isEmpty()) return false
        if (clean.contains('?')) return true
        return Regex("[.!…][\"')\\]]?$").containsMatchIn(clean)
    }

    /**
     * Returns true when this reply should be played as audio. Short action confirmations
     * are caption-only; failures, questions/clarifications, and answers to user questions
     * are spoken.
     */
    fun shouldSpeak(reply: String, userRequest: String): Boolean {
        val clean = reply.trim()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase(Locale.ROOT)
        val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
        val firstWord = words.firstOrNull().orEmpty().trimEnd(',', '.', ':', ';')
        // Failures, questions/clarifications and answers to information questions are spoken.
        if (hasFailure(clean)) return true
        if (clean.contains('?')) return true
        if (firstWord in QUESTION_WORDS) return true
        if (isUserQuestion(userRequest)) return true
        // Short action confirmations are caption-only even if the user phrased the
        // request politely as a question ("Can you open Chrome?").
        if (ACK_PATTERNS.any { it.containsMatchIn(lower) }) return false
        // Anything longer than a tiny confirmation is a real answer -> speak.
        if (words.size > 8) return true
        return false
    }
}
