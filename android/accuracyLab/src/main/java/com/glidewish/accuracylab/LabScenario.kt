package com.glidewish.accuracylab

internal enum class LabScenario(val id: String, val label: String, val description: String) {
    CHATS("chats", "Chats", "Find a conversation, quote a reply, share a sample file, or delete a message."),
    MAIL("mail", "Mail", "Search the inbox, reply, save drafts, or restore mail from trash."),
    SHOP("shop", "Shopping", "Compare sellers and variants, edit the cart, and review a simulated order."),
    CATALOG("catalog", "Catalog search", "Search for listings and manage mock installs and updates."),
    CATALOG_DIALOG("catalog-dialog", "Catalog search dialog", "Enter and submit a search in an Android dialog."),
    FILES("files", "Files", "Browse folders, inspect duplicate names, move files, or restore them from trash."),
    EVENTS("events", "Fixture event log", "Review observed targets and outcomes."),
    GESTURES("gestures", "Gesture controls", "Tap, hold and scroll in a dense layout."),
    DRAWING("drawing", "Drawing and touch fallback", "Draw on a canvas or tap a control that rejects accessibility clicks."),
    CALCULATOR("calculator", "Calculator", "Use a keypad for arithmetic, decimals, and percentages."),
    PERMISSION("permission", "Camera permission", "Choose an option in Android’s permission prompt."),
    EDGES("edges", "Edge checks", "Run deterministic cases for labels, coordinates and scroll paths."),
    BENCHMARK("benchmark", "Gesture benchmark", "Run the automated tap, hold and scroll benchmark.");

    companion object {
        fun fromLaunch(
            id: String?,
            canvas: Boolean = false,
            requestCamera: Boolean = false,
            benchmark: Boolean = false,
        ): LabScenario? = when {
            canvas -> DRAWING
            requestCamera -> PERMISSION
            else -> entries.find { it.id == id } ?: BENCHMARK.takeIf { benchmark }
        }
    }
}
