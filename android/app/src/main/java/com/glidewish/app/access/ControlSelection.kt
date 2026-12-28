package com.glidewish.app.access

internal data class ControlIdentity(
    val owner: String,
    val window: Int,
    val source: Int,
    val className: String,
    val resourceId: String,
    val label: String,
    val bounds: Box,
)

/** IDs are scoped to one observation. None is a selector that can silently retarget. */
internal class ControlSelection {
    private var revision = 0L
    private var observed = emptyMap<String, ControlIdentity>()

    fun publish(controls: List<ControlIdentity>): List<Pair<String, ControlIdentity>> {
        val entries = controls.distinct().mapIndexed { index, control ->
            "c" + (revision + 1) + "." + (index + 1) to control
        }
        revision++
        observed = entries.toMap()
        return entries
    }

    fun lookup(id: String): ControlIdentity? = observed[id]
    fun clear() { observed = emptyMap() }
}
