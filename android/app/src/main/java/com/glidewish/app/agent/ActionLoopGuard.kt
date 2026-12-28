package com.glidewish.app.agent

import kotlin.math.hypot

/**
 * Per-turn guard that stops the agent from tapping the same control over and over.
 *
 * Toggles (camera flip, flashlight, play/pause, Wi-Fi tiles, etc.) flip back when tapped
 * twice, so blindly repeating a tap loops forever. This guard remembers which logical
 * controls were already tapped during the current model turn (reset on turnComplete /
 * interrupt / new session) and blocks an identical tap, or a tap on essentially the same
 * screen point, within a short window. Scrolling and swiping are intentionally repeatable
 * and are not guarded.
 */
class ActionLoopGuard(private val windowMs: Long = 8000L) {
    private data class Entry(
        val target: String,
        val point: Pair<Float, Float>?,
        val at: Long,
        val window: Int?,
        val state: Int?,
    )

    private val entries = ArrayDeque<Entry>()

    /**
     * Returns a model-facing explanation if this action would repeat a recent tap in the
     * same turn, or null when the action may run.
     */
    fun blockReason(
        toolName: String,
        args: Map<String, Any?>,
        now: Long,
        point: Pair<Float, Float>? = null,
        window: Int? = null,
        state: Int? = null,
    ): String? {
        if (toolName !in GUARDED_TOOLS) return null
        prune(now)
        val target = targetKey(toolName, args) ?: return null
        val candidatePoint = point ?: pointOf(args)
        for (entry in entries) {
            if (window != null && entry.window != null && entry.window != window) continue
            val stateChanged = state != null && entry.state != null && entry.state != state
            if (stateChanged && !isStateful(entry.target)) continue
            val sameTarget = entry.target == target
            val nearPoint = candidatePoint != null && entry.point != null &&
                hypot(
                    (entry.point.first - candidatePoint.first).toDouble(),
                    (entry.point.second - candidatePoint.second).toDouble()
                ) <= NEAR_POINT
            if (sameTarget || nearPoint) {
                return "Loop prevented: this control was already tapped once during this request. " +
                    "Tapping it again would undo or repeat the action (toggles flip back). " +
                    "Do NOT tap it again. Check the fresh screenshot and finish, or use a different control."
            }
        }
        return null
    }

    fun record(
        toolName: String,
        args: Map<String, Any?>,
        now: Long,
        point: Pair<Float, Float>? = null,
        window: Int? = null,
        state: Int? = null,
    ) {
        if (toolName !in GUARDED_TOOLS) return
        prune(now)
        val target = targetKey(toolName, args) ?: return
        entries.addLast(Entry(target, point ?: pointOf(args), now, window, state))
        while (entries.size > 16) entries.removeFirst()
    }

    fun clear() = entries.clear()

    private fun prune(now: Long) {
        while (entries.isNotEmpty() && now - entries.first().at > windowMs) {
            entries.removeFirst()
        }
    }

    private fun targetKey(toolName: String, args: Map<String, Any?>): String? = when (toolName) {
        "tap_text" -> {
            val text = args["text"]?.toString()?.trim()?.lowercase()?.replace(Regex("\\s+"), " ").orEmpty()
            if (text.isEmpty()) null else "text:$text"
        }
        "tap", "long_press", "double_tap" -> pointOf(args)?.let { (x, y) ->
            "point:${(x / POINT_BUCKET).toInt()}:${(y / POINT_BUCKET).toInt()}"
        }
        "press_key" -> {
            val key = args["key"]?.toString()?.trim()?.uppercase().orEmpty()
            if (key in GUARDED_KEYS) "key:$key" else null
        }
        else -> null
    }

    private fun pointOf(args: Map<String, Any?>): Pair<Float, Float>? {
        val x = (args["x"] as? Number)?.toFloat() ?: return null
        val y = (args["y"] as? Number)?.toFloat() ?: return null
        return x to y
    }

    private fun isStateful(target: String) = target in setOf(
        "key:MEDIA_PLAY_PAUSE", "text:switch camera", "text:switch cameras", "text:flip camera", "text:play/pause",
    )

    companion object {
        private val GUARDED_TOOLS = setOf("tap", "tap_text", "long_press", "double_tap", "press_key")
        private val GUARDED_KEYS = setOf("MEDIA_PLAY_PAUSE", "ENTER")
        private const val POINT_BUCKET = 16f
        private const val NEAR_POINT = 18.0
    }
}
