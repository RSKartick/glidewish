package com.glidewish.app.access

import java.text.Normalizer
import java.util.Locale

/**
 * Deterministic label matching for tap_text. Exact and whole-word matches dominate; loose
 * substring matching accepts shorter CJK queries while still excluding short Latin words
 * such as "in" from matching "Sign in" or "Invite".
 */
internal object LabelMatch {
    private val nonAlnum = Regex("""[^\p{L}\p{M}\p{N}]""")
    private val whitespace = Regex("\\s+")
    private val wordSplit = Regex("""[^\p{L}\p{M}\p{N}]+""")
    private val cjk = Regex("[\u3400-\u9FFF\uF900-\uFAFF\u3040-\u30FF\uAC00-\uD7AF]")

    /**
     * Case-fold and remove combining marks only from Latin letters, so labels such as
     * "Café" match "cafe" and full-width text matches ASCII while Indic vowel signs and
     * other scripts keep their meaning.
     */
    private fun fold(value: String): String {
        val decomposed = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        val out = StringBuilder(decomposed.length)
        var latin = false
        for (ch in decomposed) {
            val type = Character.getType(ch)
            if (type == Character.NON_SPACING_MARK.toInt()) {
                if (latin) continue
            } else if (ch.isLetter()) {
                latin = ch.code < 0x0250
            } else {
                latin = false
            }
            out.append(ch)
        }
        return out.toString()
    }

    fun normalize(value: String): String = fold(value).replace(nonAlnum, "")

    private fun clean(value: String): String =
        fold(value).trim().replace(whitespace, " ")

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
        // Recompose before counting because folding can expand Hangul syllables and voiced kana.
        val composedQuery = Normalizer.normalize(nq, Normalizer.Form.NFC)
        val cjkLength = if (cjk.containsMatchIn(composedQuery)) {
            composedQuery.codePointCount(0, composedQuery.length)
        } else {
            0
        }
        val cjkSubstring = cjkLength >= 2
        val lWords = words(l)
        val qWords = words(q)
        if (qWords.isEmpty() || lWords.isEmpty()) return 0
        if (nq.length < 3 && !cjkSubstring) return 0
        // Two-character CJK matches use substring scores below whole-word prefixes.
        if (cjkLength != 2) {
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
        }
        if ((q.length >= 4 || cjkSubstring) && l.contains(q)) {
            return (520 - minOf(160, (l.length - q.length) * 2)).coerceAtLeast(340)
        }
        if ((nq.length >= 4 || cjkSubstring) && nl.contains(nq)) {
            return (480 - minOf(160, (nl.length - nq.length) * 2)).coerceAtLeast(320)
        }
        // All query words are prefixes of label words (e.g. "set" -> "Settings").
        if (lWords.windowed(qWords.size).any { span -> qWords.indices.all { qWords[it].length >= 3 && span[it].startsWith(qWords[it]) } }) {
            return 380
        }
        return 0
    }

    /**
     * Apply control-layout preferences after the text score: real clickable controls beat
     * static text, self-labelled controls beat labelled containers, switches beat helper
     * rows, and large containers lose to compact controls.
     */
    fun adjustScore(
        base: Int,
        clickable: Boolean,
        selfClickable: Boolean,
        toggleLike: Boolean,
        helper: Boolean,
        areaFraction: Float,
    ): Int {
        var score = base
        score += if (clickable) 200 else -300
        if (selfClickable) score += 60
        if (toggleLike && clickable) score += 320
        if (helper) score -= 180
        score -= (areaFraction.coerceIn(0f, 1f) * 600).toInt().coerceAtMost(560)
        return score
    }

    /** Exact clickable matches rank above exact static text, which ranks above fuzzy matches. */
    fun quality(base: Int, clickable: Boolean): Int = when {
        base >= 960 && clickable -> 3
        base >= 960 -> 2
        else -> 1
    }

    /** Coarse confidence bucket for a raw label score. */
    fun confidence(score: Int): Int = when {
        score >= 960 -> 100
        score >= 820 -> 90
        score >= 620 -> 80
        score >= 460 -> 70
        score >= 420 -> 60
        score >= 380 -> 50
        score >= 320 -> 40
        else -> 0
    }
}
