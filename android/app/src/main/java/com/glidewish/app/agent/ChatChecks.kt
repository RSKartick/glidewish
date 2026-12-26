package com.glidewish.app.agent

data class Bubble(val text: String, val top: Int, val bottom: Int, val selected: Boolean = false)

object ChatChecks {
    fun consistentOrder(request: String, order: String): Boolean {
        val newest = Regex("""\b(newest|latest|most recent|newer)\b""", RegexOption.IGNORE_CASE)
        val oldest = Regex("""\b(oldest|earliest|older)\b""", RegexOption.IGNORE_CASE)
        return (!newest.containsMatchIn(request) || order == "NEWEST") &&
            (!oldest.containsMatchIn(request) || order == "OLDEST")
    }

    fun pick(rows: List<Bubble>, text: String, order: String): Bubble? {
        if (text.isBlank() || rows.any { it.selected }) return null
        val matches = rows.filter { it.text == text }.sortedBy { it.top }
        if (matches.zipWithNext().any { (a, b) -> a.bottom > b.top }) return null
        return when (order) {
            "NEWEST" -> matches.lastOrNull()
            "OLDEST" -> matches.firstOrNull()
            "UNIQUE" -> matches.singleOrNull()
            else -> null
        }
    }

    fun verified(rows: List<Bubble>, target: Bubble): Boolean =
        rows.singleOrNull { it.selected } == target.copy(selected = true)

    fun allowEnter(chat: Boolean, search: Boolean, sendVisible: Boolean) =
        !sendVisible && (!chat || search)

    fun appeared(text: String, draft: String?, before: List<Bubble>, after: List<Bubble>): Boolean =
        text.isNotBlank() && draft == "" && after.maxByOrNull { it.bottom }?.text == text &&
            after.count { it.text == text } == before.count { it.text == text } + 1
}
