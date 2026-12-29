package com.glidewish.app.agent

data class Bubble(val text: String, val top: Int, val bottom: Int, val selected: Boolean = false)

object ChatChecks {
    data class DeleteTarget(val text: String, val order: String)
    data class PreviousTarget(val text: String, val bubble: Bubble, val index: Int, val referenceIndex: Int)

    private val previousReferencePattern = Regex(
        """\b(?:the\s+)?(?:message|one|text)\s+(?:(?:that|which)\s+)?(?:(?:was|is|had\s+been)\s+)?""" +
            """(?:sent|posted|written|shown|displayed)?\s*(?:right\s+|just\s+|immediately\s+)?before\s+""" +
            """(?:the\s+|that\s+|this\s+|my\s+|your\s+)?(?:"(?<quoted>[^"\r\n]+)"|'(?<single>[^'\r\n]+)'|(?<plain>.+?))""" +
            """\s*(?:message|text|one)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Extract the reference body from "the message sent before the <body> message". */
    fun previousReference(request: String): String? {
        val match = previousReferencePattern.find(request) ?: return null
        val body = (match.groups["quoted"] ?: match.groups["single"] ?: match.groups["plain"])
            ?.value?.trim()?.trim('"', '\'', '“', '”') ?: return null
        return body.takeIf { it.isNotEmpty() && it.length <= 80 && it.none(Char::isISOControl) }
    }

    /** Resolve the immediately preceding visible message, failing on missing or ambiguous references. */
    fun resolvePrevious(request: String, messages: List<Bubble>): PreviousTarget? {
        val reference = previousReference(request) ?: return null
        if (messages.isEmpty() || messages.any { it.selected }) return null
        val ordered = messages.sortedBy { it.top }
        if (ordered.zipWithNext().any { (a, b) -> a.bottom > b.top }) return null
        val found = ordered.withIndex().filter { it.value.text.trim().equals(reference, ignoreCase = true) }
            .singleOrNull() ?: return null
        if (found.index == 0) return null
        val target = ordered[found.index - 1]
        return target.text.takeIf { it.isNotBlank() }?.let {
            PreviousTarget(it, target, found.index - 1, found.index)
        }
    }

    /** Verify that exactly the row at [index] disappeared without changing any other visible bubble. */
    fun removedOne(before: List<String>, after: List<String>, index: Int): Boolean {
        if (index !in before.indices || after.size != before.size - 1) return false
        return after == before.filterIndexed { position, _ -> position != index }
    }

    fun canPlanDeletes(targets: List<DeleteTarget>, visible: Map<String, List<Bubble>>): Boolean {
        if (targets.isEmpty()) return false
        val remaining = visible.toMutableMap()
        for (target in targets) {
            val rows = remaining[target.text] ?: return false
            val picked = pick(rows, target.text, target.order) ?: return false
            remaining[target.text] = rows - picked
        }
        return true
    }

    private val composerPlaceholders = setOf(
        "message", "message…", "message...", "type a message", "write a message",
        "chat message", "text message", "send a message",
    )

    fun draft(text: String?, showingHint: Boolean, hint: String?, description: String?, sendVisible: Boolean): String? {
        if (showingHint) return ""
        val value = text?.trim()?.lowercase().orEmpty()
        val placeholder = value in composerPlaceholders ||
            (value.isNotEmpty() && listOf(hint, description).any { it?.trim()?.lowercase() == value })
        return if (placeholder && !sendVisible) "" else text
    }

    fun actionName(label: String): String = when (val value = label.trim().lowercase()) {
        "send message" -> "send"
        "delete message", "delete messages" -> "delete"
        else -> value
    }

    fun sameButton(requested: String, actual: String) =
        requested.isNotBlank() && actionName(requested) == actionName(actual)

    // A request to complete local deletion may name the toolbar or the final dialog
    // button. The actual taps still require those two controls in the correct order.
    fun localDeleteLabel(label: String): Boolean =
        actionName(label) in setOf("delete", "delete for me")

    fun resumesSelection(selected: Bubble, selectedOrder: String, text: String, order: String): Boolean =
        selected.text == text && order == selectedOrder

    fun readyToSend(before: String?, now: String?, sameButton: Boolean) =
        sameButton && !before.isNullOrBlank() && before == now

    data class PendingSend(
        val owner: String, val window: Int, val draft: String,
        val header: String? = null, val quote: String? = null,
    ) {
        fun matches(owner: String, window: Int, draft: String?, sameButton: Boolean): Boolean =
            this.owner == owner && this.window == window && readyToSend(this.draft, draft, sameButton)
    }

    data class VerifiedQuote(val owner: String, val window: Int, val body: String) {
        fun matches(owner: String, window: Int, actual: String?): Boolean =
            this.owner == owner && this.window == window && actual == body
    }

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

    // The keyboard and toolbar can reflow rows independently. Preserve both the
    // clicked Android row and its order among duplicate messages.
    fun selectionAfter(before: List<Bubble>, after: List<Bubble>, target: Bubble, sameRow: Boolean): Bubble? {
        if (!sameRow || before.size != after.size || before.any { it.selected }) return null
        val selected = after.singleOrNull { it.selected } ?: return null
        if (selected.text != target.text) return null
        val original = before.sortedBy { it.top }
        val current = after.sortedBy { it.top }
        if (current.zipWithNext().any { (a, b) -> a.bottom > b.top }) return null
        val index = original.indexOf(target)
        return selected.copy(selected = false).takeIf { index >= 0 && current[index] == selected }
    }

    fun verified(rows: List<Bubble>, target: Bubble): Boolean =
        rows.singleOrNull { it.selected } == target.copy(selected = true)

    fun sameSelectedMessage(expectedText: String, selected: Bubble?, sameRow: Boolean): Boolean =
        sameRow && selected?.selected == true && selected.text == expectedText

    fun hasSingleSelectionCount(labels: List<String>): Boolean {
        val counts = labels.mapNotNull { label ->
            Regex("""^(\d+)(?: (?:messages? )?selected)?$""", RegexOption.IGNORE_CASE)
                .matchEntire(label.trim())?.groupValues?.get(1)?.toIntOrNull()
        }.distinct()
        return counts == listOf(1)
    }

    fun toolbarSelection(matchesBefore: List<Bubble>, matchesAfter: List<Bubble>,
                         sameRow: Boolean, selectedCountIsOne: Boolean): Bubble? {
        if (!sameRow || !selectedCountIsOne) return null
        val original = matchesBefore.singleOrNull()?.takeUnless { it.selected } ?: return null
        return matchesAfter.singleOrNull()?.takeIf { !it.selected && it.text == original.text }
    }

    fun localDeleteVerified(
        matchesBefore: Int, matchesAfter: Int, composerPresent: Boolean, deleteVisible: Boolean,
        remainingRowsMatch: Boolean = matchesBefore == 1,
    ) = matchesBefore > 0 && matchesAfter == matchesBefore - 1 && composerPresent &&
        !deleteVisible && remainingRowsMatch

    fun allowEnter(chat: Boolean, search: Boolean, sendVisible: Boolean) =
        !sendVisible && (!chat || search)

    fun appeared(text: String, draft: String?, before: List<Bubble>, after: List<Bubble>): Boolean =
        text.isNotBlank() && draft == "" && after.maxByOrNull { it.bottom }?.text == text &&
            after.count { it.text == text } == before.count { it.text == text } + 1
}
