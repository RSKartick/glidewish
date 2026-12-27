package com.glidewish.app.agent

object TaskSafety {
    fun key(value: String) = value.lowercase().filter { it.isLetterOrDigit() }
    fun matches(label: String, query: String): Boolean {
        val name = key(label)
        val trimmed = query.trim().replace(Regex("""(?i)\s+(app|tabs?|tasks?)$"""), "")
        return name.isNotEmpty() && (name == key(query) || name == key(trimmed))
    }

    fun index(labels: List<String>, query: String): Int? =
        labels.indices.singleOrNull { matches(labels[it], query) }

    // A single unchanged frame can mean a slow animation. Confirm the edge twice.
    suspend fun scan(
        found: () -> Boolean,
        signature: () -> List<Pair<String, Int>>,
        move: suspend (Boolean) -> Boolean
    ): Boolean {
        if (found()) return true
        for (right in listOf(true, false)) {
            var unchanged = 0
            for (step in 0 until if (right) 12 else 24) {
                val before = signature()
                if (before.isEmpty() || !move(right)) return false
                if (found()) return true
                unchanged = if (before == signature()) unchanged + 1 else 0
                if (unchanged >= 2) break
            }
        }
        return false
    }

    private val action = Regex("""\b(?:close|dismiss|remove|clear|swipe away)\b""")
    private val destination = Regex("""\s+(?:from|out of|in)\s+(?:the\s+|my\s+)?(?:recents|recent apps?|phone tabs?|back\s*ground(?: apps?| tabs?| tasks?|(?=\s*(?:$|[.,!?])))|app switcher)\b""")
    private val negative = Regex("""\b(?:not|never|cancel|stop|never mind|don't|dont|do not|keep|leave|without|except)\b""")

    private val references = setOf("it", "that", "thatapp", "thisapp", "theapp", "lastapp", "previousapp", "app")

    fun resolve(request: String, proposed: String, last: LastHomeApp?, now: Long): String? {
        val reference = key(proposed) in references
        if (!reference && removalRequested(request, proposed)) return proposed.trim()
        if (last == null || now - last.time !in 0L..90000L) return null
        if (!reference && !matches(last.name, proposed)) return null
        return last.name.takeIf {
            listOf("that app", "this app", "it", "the app", "last app", "previous app", "that")
                .any { phrase -> removalRequested(request, phrase) }
        }
    }

    /** Only the user's current transcript can authorize removing a named card. */
    fun removalRequested(request: String, app: String): Boolean {
        val spoken = request.lowercase().replace('’', '\'').replace(Regex("""\s+"""), " ")
        if (key(app).isEmpty() || negative.containsMatchIn(spoken)) return false
        val verb = action.find(spoken) ?: return false
        val clause = spoken.substring(verb.range.last + 1)
        val end = destination.find(clause) ?: return false
        val names = action.split(clause.take(end.range.first)).last()
        return names.split(Regex("""\band\b|,|&""")).any { part ->
            val name = part.trim().removePrefix("the ").removeSuffix(" card")
            matches(name, app) || matches(app, name) || ((key(app) == "glidewish" || selfAlias(app)) && selfAlias(name))
        }
    }

    fun selfRequested(request: String): Boolean =
        Regex("""(?i)\b(close|dismiss|remove)\s+(?:the\s+)?(glidewish|yourself|your (?:own )?(?:task|app|tab))\b""")
            .containsMatchIn(request)

    fun selfAlias(query: String) = key(query) in setOf(
        "yourself", "yourapp", "yourtab", "yourtask", "comglidewishapp"
    )
}

data class LastHomeApp(val name: String, val time: Long)
data class DeleteDialog(val owner: String, val window: Int, val signature: String)

object LocalDeleteFlow {
    suspend fun run(
        approve: suspend () -> Boolean,
        open: suspend () -> Boolean,
        read: () -> DeleteDialog?,
        clickLocal: suspend (DeleteDialog) -> Boolean,
        pause: suspend () -> Unit
    ): Boolean {
        if (!approve() || !open()) return false
        var previous: DeleteDialog? = null
        repeat(16) {
            pause()
            val current = read()
            if (current != null && current == previous) return clickLocal(current)
            previous = current
        }
        return false
    }
}

class LocalDeleteApproval(
    private val owner: String, private val window: Int,
    private val signature: String, private val expires: Long
) {
    fun covers(label: String, app: String, id: Int, screen: String, now: Long) =
        label.equals("delete for me", true) && app == owner && id == window &&
            signature != "no-root" && signature == screen && now < expires
}
