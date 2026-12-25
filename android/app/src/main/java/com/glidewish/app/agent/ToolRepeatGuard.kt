package com.glidewish.app.agent

import java.util.Locale

/**
 * Remembers recently completed screen-changing actions and flags identical repeat
 * calls that arrive within a short window. This guards against a single voice
 * command being executed twice (for example when trailing audio from the same
 * utterance or a duplicate tool call reaches the agent again).
 */
class ToolRepeatGuard(private val windowMs: Long = 1500L) {
    private data class Entry(val signature: String, val finishedAt: Long)

    private val entries = ArrayDeque<Entry>()

    fun isDuplicate(signature: String, now: Long): Boolean {
        prune(now)
        return entries.any { it.signature == signature }
    }

    fun record(signature: String, now: Long) {
        prune(now)
        entries.addLast(Entry(signature, now))
        while (entries.size > 8) entries.removeFirst()
    }

    fun clear() = entries.clear()

    private fun prune(now: Long) {
        while (entries.isNotEmpty() && now - entries.first().finishedAt > windowMs) {
            entries.removeFirst()
        }
    }

    companion object {
        /** Stable signature for a tool call regardless of JSON key order or int/double form. */
        fun signature(name: String, args: Map<String, Any?>): String {
            val keys = args.keys.sorted()
            return buildString {
                append(name)
                for (key in keys) {
                    append('|').append(key).append('=')
                    val value = args[key]
                    append(
                        when (value) {
                            is Number -> String.format(Locale.US, "%.2f", value.toDouble())
                            null -> ""
                            else -> value.toString()
                        }
                    )
                }
            }
        }
    }
}
