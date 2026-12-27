package com.glidewish.app.access

import java.util.Locale

/**
 * Deterministic label matching for tap_text. Exact and whole-word matches dominate; loose
 * substring matching is only allowed for longer queries so short words like "in" do not
 * accidentally select "Sign in" or "Invite".
 */
internal object LabelMatch {
    private val nonAlnum = Regex("""[^\p{L}\p{M}\p{N}]""")
    private val whitespace = Regex("\\s+")
    private val wordSplit = Regex("""[^\p{L}\p{M}\p{N}]+""")

    fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(nonAlnum, "")

    private fun clean(value: String): String =
        value.lowercase(Locale.ROOT).trim().replace(whitespace, " ")

    private fun words(value: String): List<String> =
        clean(value).split(wordSplit).filter { it.isNotEmpty() }

    fun score(label: String, query: String): Int {
        val l = clean(label)
        val q = clean(query)
        if (l.isEmpty() || q.isEmpty()) return 0
        if (l == q) return 1000
        val nl = normalize(l)
        val nq = normalize(q)
        if (nl.isEmpty() || nq.isEmpty()) return 0
        if (nl == nq) return 960
        val lWords = words(l)
        val qWords = words(q)
        if (qWords.isEmpty() || lWords.isEmpty()) return 0
        if (nq.length < 3) return 0
        // Query is a whole-word prefix of the label: "Send" -> "Send message".
        if (lWords.size >= qWords.size && lWords.take(qWords.size) == qWords) {
            return (820 - minOf(180, (l.length - q.length) * 2)).coerceAtLeast(620)
        }
        // Query appears as whole word(s) inside the label.
        if (q.length >= 3 && lWords.windowed(qWords.size).any { it == qWords }) {
            return (640 - minOf(160, (l.length - q.length) * 2)).coerceAtLeast(460)
        }
        // Query is a prefix of the first word (e.g. "Bluet" -> "Bluetooth").
        if (q.length >= 3 && lWords.first().startsWith(q)) {
            return (600 - minOf(160, (l.length - q.length) * 2)).coerceAtLeast(420)
        }
        // Substring only for reasonably long queries.
        if (q.length >= 4 && l.contains(q)) {
            return (520 - minOf(160, (l.length - q.length) * 2)).coerceAtLeast(340)
        }
        if (nq.length >= 4 && nl.contains(nq)) {
            return (480 - minOf(160, (nl.length - nq.length) * 2)).coerceAtLeast(320)
        }
        // All query words are prefixes of label words (e.g. "set" -> "Settings").
        if (lWords.windowed(qWords.size).any { span -> qWords.indices.all { qWords[it].length >= 3 && span[it].startsWith(qWords[it]) } }) {
            return 380
        }
        return 0
    }
}
