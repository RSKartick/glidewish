package com.glidewish.accuracylab

/** The catalog and its install state are synthetic and stay inside Target Lab. */
internal class LabCatalog {
    data class Entry(
        val id: String, val title: String, val publisher: String, val latest: Int = 1,
        val category: String = "Productivity",
    )

    private val entries = listOf(
        Entry("orbit-north", "Orbit Notes", "North Studio"),
        Entry("orbit-south", "Orbit Notes", "South Studio"),
        Entry("orbit-lite", "Orbit Notes Lite", "North Studio"),
        Entry("cafe-map", "Café Map", "Paper Atlas", latest = 2, category = "Travel"),
        Entry("system-settings", "系统设置", "Lab Press", category = "Utilities"),
        Entry("memo", "メモ帳", "Lab Press"),
        Entry("lumen-reader", "Lumen Reader", "Paper Atlas", latest = 3, category = "Books"),
        Entry("lumen-audio", "Lumen Audiobooks", "Sunroom Books", category = "Books"),
        Entry("sky-calendar", "Sky Calendar", "Meadow Works", latest = 2),
        Entry("sky-planner", "Sky Planner", "North Studio"),
        Entry("field-weather", "Field Weather", "Blue Harbor", latest = 4, category = "Utilities"),
        Entry("quiet-timer", "Quiet Timer", "Meadow Works", category = "Utilities"),
        Entry("metro-guide", "Metro Guide", "Blue Harbor", category = "Travel"),
        Entry("trail-atlas", "Trail Atlas", "Paper Atlas", category = "Travel"),
        Entry("pocket-sketch", "Pocket Sketch", "Lab Press", category = "Creativity"),
        Entry("pocket-brush", "Pocket Brush", "South Studio", category = "Creativity"),
        Entry("pocket-recorder", "Pocket Recorder", "Harbor Media", category = "Utilities"),
        Entry("tabletop-puzzles", "Tabletop Puzzles", "Meadow Works", category = "Games"),
        Entry("word-weave", "Word Weave", "Sunroom Books", category = "Games"),
        Entry("tidal-blocks", "Tidal Blocks", "Blue Harbor", category = "Games"),
    )
    private val installed = mutableMapOf("cafe-map" to 1, "lumen-reader" to 3, "sky-calendar" to 1)

    fun discover(category: String? = null): List<Entry> = entries.filter { category == null || it.category == category }
    fun categories(): List<String> = entries.map { it.category }.distinct().sorted()

    fun search(query: String): List<Entry> {
        val name = query.trim()
        if (name.isEmpty()) return emptyList()
        return entries.filter { it.title.contains(name, ignoreCase = true) ||
            it.publisher.contains(name, ignoreCase = true) }
    }

    fun isInstalled(entry: Entry): Boolean = entry.id in installed

    fun installedEntries(): List<Entry> = entries.filter(::isInstalled)

    fun version(entry: Entry): Int? = installed[entry.id]

    fun install(entry: Entry): Boolean = installed.putIfAbsent(entry.id, entry.latest) == null

    fun update(entry: Entry): Boolean {
        val current = installed[entry.id] ?: return false
        if (current >= entry.latest) return false
        installed[entry.id] = entry.latest
        return true
    }

    fun uninstall(entry: Entry): Boolean = installed.remove(entry.id) != null
}
