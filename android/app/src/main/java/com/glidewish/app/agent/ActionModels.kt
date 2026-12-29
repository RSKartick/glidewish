package com.glidewish.app.agent

data class ActionResult(
    val ok: Boolean,
    val message: String,
    val settleMs: Long = 600L,
    /** Normalized (0..1000) screen point that was tapped, when applicable. */
    val point: Pair<Float, Float>? = null,
    /** False when the tool confirmed the screen is already in the requested state and did nothing. */
    val expectScreenChange: Boolean = true,
    /** Only set when the formula editor could not accept a paste. */
    val keypadFallback: Boolean = false,
    /** The requested local state was read back, beyond dispatch or a changed frame. */
    val verified: Boolean = false,
    /** An input may have taken effect, but a required postcondition could not be confirmed. */
    val uncertain: Boolean = false,
    /** In-memory control identity for duplicate prevention. Never sent to the model. */
    val tapIdentity: String? = null,
)

object ToolSchema {
    fun declarations(): org.json.JSONArray = org.json.JSONArray()
        .put(declaration(
            name = "handle_permission",
            description = "Choose a visible Android runtime permission option only when the user explicitly authorizes it. Ask which option when needed. Device security, settings and screen sharing are outside this tool.",
            properties = org.json.JSONObject().put("choice", property("STRING", "ONCE, WHILE_USING, ALLOW or DENY")),
            required = listOf("choice"),
        ))
        .put(declaration(
            name = "annotate_screen",
            description = "Show a temporary touch-through mark. Use control_id with a current observed control, or coordinates on the latest screenshot. CIRCLE uses opposite corners, ARROW points from start to end, UNDERLINE uses endpoints, NOTE displays short text at start.",
            properties = org.json.JSONObject()
                .put("kind", property("STRING", "CIRCLE, ARROW, UNDERLINE or NOTE"))
                .put("control_id", property("STRING", "Optional exact ID from current observed controls"))
                .put("start", screenPosition()).put("end", screenPosition())
                .put("text", property("STRING", "Short NOTE text or optional caption beside a shape")),
            required = listOf("kind"),
        ))
        .put(declaration(
            name = "clear_annotations",
            description = "Remove the temporary marks on the screen.",
            properties = org.json.JSONObject(),
            required = emptyList(),
        ))
        .put(declaration(
            name = "draw_on_canvas",
            description = "For an explicit drawing request, draw inside the visible whiteboard, sketch or drawing canvas. Identify accessible canvas bounds and inspect the fresh screenshot. Use up to 8 strokes of 2 to 48 points each. Keep each segment inside the canvas and clear of controls. Verify the new image before reporting success.",
            properties = org.json.JSONObject().put("strokes", property("ARRAY", "Ordered pen strokes")
                .put("items", property("ARRAY", "Points in one continuous stroke").put("items", screenPosition()))),
            required = listOf("strokes"),
        ))
        .put(
            declaration(
                name = "resolve_approval",
                description = "Only after asking the pending question aloud and hearing the user's reply. Call alone once. Never repeat the pending action.",
                properties = org.json.JSONObject().put("approved", property("BOOLEAN", "True only for clear user agreement. False for refusal or ambiguity.")),
                required = listOf("approved")
            )
        )
        .put(
            declaration(
                name = "point_at",
                description = "Highlight an area without touching it. Use for show me where or teach me. Coordinates 0..1000.",
                properties = org.json.JSONObject()
                    .put("x", property("NUMBER", "Horizontal center"))
                    .put("y", property("NUMBER", "Vertical center")),
                required = listOf("x", "y")
            )
        )
        .put(
            declaration(
                name = "tap_control",
                description = "Tap one exact control ID from the latest get_ui_tree. Use this for identical labels, unlabeled icons, and when a text tap failed. IDs cannot be reused after a new UI tree. If the screen changed, inspect again. For user-directed positions without an accessible control use tap with the current screenshot.",
                properties = org.json.JSONObject().put("id", property("STRING", "Exact observed control ID")),
                required = listOf("id"),
            )
        )
        .put(
            declaration(
                name = "tap",
                description = "Tap the screen at normalized coordinates on the latest screenshot. x and y are in the range 0..1000 relative to the whole screen image (0,0 is top-left; 1000,1000 is bottom-right; includes any keyboard). Prefer tap_text for labeled buttons and tabs. Avoid the phone's system navigation strip at the very bottom unless the user asked for the system Back/Home/Recents button. Never tap Glidewish's own floating Stop button in the top-right corner.",
                properties = org.json.JSONObject()
                    .put("x", property("NUMBER", "Horizontal position, 0..1000"))
                    .put("y", property("NUMBER", "Vertical position, 0..1000")),
                required = listOf("x", "y")
            )
        )
        .put(
            declaration(
                name = "choose_document",
                description = "Choose a single exact visible filename from the file picker for WhatsApp. Verify Downloads and recipient first. This does not send. Inspect the preview and use tap_text Send to trigger approval.",
                properties = org.json.JSONObject()
                    .put("filename", property("STRING", "Complete visible filename with extension, no path"))
                    .put("recipient", property("STRING", "Exact intended WhatsApp chat name or number")),
                required = listOf("filename", "recipient")
            )
        )
        .put(
            declaration(
                name = "delete_message",
                description = "In the open WhatsApp or Target Lab chat conversation, delete one exact visible message for me. Use this once for a clear local deletion request. Check the correct chat and message first. Do not preselect the message or call tap_text Delete afterward. Use UNIQUE for one visible match or NEWEST or OLDEST after verifying the relevant chat edge. For a relative request such as the message sent before the hi message, target the immediately preceding chronological message (exact body text, or the reference body hi with UNIQUE); the phone resolves and verifies the same reference.",
                properties = deleteMessageProperties(),
                required = listOf("text", "order")
            )
        )
        .put(
            declaration(
                name = "delete_messages",
                description = "Delete multiple explicitly requested messages for me in one supported chat command (WhatsApp or Target Lab chat). Verify the conversation and every requested bubble before calling. Provide one item per visible message. Use UNIQUE for distinct text and NEWEST or OLDEST for identical bubbles at the verified edge. Do not preselect, split the list into tool calls, or repeat after an uncertain result.",
                properties = org.json.JSONObject().put(
                    "messages", property("ARRAY", "The exact list of messages the user asked to delete")
                        .put("items", org.json.JSONObject()
                            .put("type", "OBJECT")
                            .put("properties", deleteMessageProperties())
                            .put("required", org.json.JSONArray(listOf("text", "order"))))
                ),
                required = listOf("messages"),
            )
        )
        .put(
            declaration(
                name = "delete_my_messages_today",
                description = "For an explicit request to delete all messages the user sent today in the current WhatsApp conversation. Open the intended chat first. The phone checks today's date and the sender before each Delete for me. Do not substitute a whole-chat deletion or an unscoped list of messages.",
                properties = org.json.JSONObject(),
                required = emptyList(),
            )
        )
        .put(
            declaration(
                name = "quote_message",
                description = "In a verified Signal conversation, attach a specific visible text message as the quoted reply. Use this before typing or sending a reply to a particular message. Pass exact body text and choose UNIQUE unless you have verified NEWEST or OLDEST among duplicates. This prepares the quote and sends nothing.",
                properties = deleteMessageProperties(),
                required = listOf("text", "order")
            )
        )
        .put(
            declaration(
                name = "select_message",
                description = "Select one exact visible WhatsApp chat message for confirmation-gated deletion. In Target Lab chat, do not use this; use delete_message or delete_messages directly. Use NEWEST for bottommost or OLDEST for topmost only after checking chat order and reaching the requested end. UNIQUE refuses duplicates. Check selection feedback before deletion.",
                properties = org.json.JSONObject()
                    .put("text", property("STRING", "Exact bubble text without sender or timestamp"))
                    .put("order", property("STRING", "NEWEST, OLDEST or UNIQUE")),
                required = listOf("text", "order")
            )
        )
        .put(
            declaration(
                name = "long_press",
                description = "Long-press the screen at normalized coordinates 0..1000. Use for context menus, selecting text, dragging icons, or press-and-hold controls.",
                properties = org.json.JSONObject()
                    .put("x", property("NUMBER", "Horizontal position, 0..1000"))
                    .put("y", property("NUMBER", "Vertical position, 0..1000"))
                    .put("duration_ms", property("INTEGER", "How long to hold, 300..2000 ms, default 600")),
                required = listOf("x", "y")
            )
        )
        .put(
            declaration(
                name = "double_tap",
                description = "Double-tap the screen at normalized coordinates 0..1000. Use to like posts, zoom into maps or photos, or activate controls that need a quick double tap.",
                properties = org.json.JSONObject()
                    .put("x", property("NUMBER", "Horizontal position, 0..1000"))
                    .put("y", property("NUMBER", "Vertical position, 0..1000")),
                required = listOf("x", "y")
            )
        )
        .put(
            declaration(
                name = "pinch",
                description = "Two-finger pinch to zoom. direction IN spreads the fingers apart to zoom in; OUT brings them together to zoom out. x and y are the optional pinch center in normalized 0..1000 coordinates (default 500,500). Use for maps, photos, browser pages and documents.",
                properties = org.json.JSONObject()
                    .put(
                        "direction",
                        property("STRING", "IN = zoom in, OUT = zoom out").put(
                            "enum",
                            org.json.JSONArray().put("IN").put("OUT")
                        )
                    )
                    .put("x", property("NUMBER", "Optional horizontal pinch center, 0..1000, default 500"))
                    .put("y", property("NUMBER", "Optional vertical pinch center, 0..1000, default 500")),
                required = listOf("direction")
            )
        )
        .put(
            declaration(
                name = "swipe",
                description = "Swipe or drag from one normalized point to another. Use for precise gestures: sliders (brightness/volume/seek), pulling the notification shade or quick settings down from the top edge, dismissing cards, or dragging selection handles. For drag-and-drop of an icon or card, use a longer duration_ms (700..1500) starting on the item. A downward swipe in the middle of a page only scrolls up - it is not a refresh. For normal scrolling prefer scroll or scroll_to. Never tap Glidewish's own movable floating Stop button.",
                properties = org.json.JSONObject()
                    .put("x1", property("NUMBER", "Start horizontal position, 0..1000"))
                    .put("y1", property("NUMBER", "Start vertical position, 0..1000"))
                    .put("x2", property("NUMBER", "End horizontal position, 0..1000"))
                    .put("y2", property("NUMBER", "End vertical position, 0..1000"))
                    .put("duration_ms", property("INTEGER", "Swipe duration, 100..2000 ms, default 300; use 700..1500 for drag-and-drop")),
                required = listOf("x1", "y1", "x2", "y2")
            )
        )
        .put(
            declaration(
                name = "scroll",
                description = "Scroll the current screen in the middle content area. direction is the direction the FINGER moves, same as swipe: UP = finger swipes up, revealing content below (scrolls the page down); DOWN = finger swipes down, moving back toward the top of the page, and from the very top a long DOWN pull refreshes feeds; LEFT = finger swipes left, going to the next page/item/carousel slide on the right; RIGHT = finger swipes right, going to the previous page/item on the left. Use times (1-10) to repeat the scroll in one call. For the app's top/bottom or left/right edge use scroll_to instead.",
                properties = org.json.JSONObject()
                    .put(
                        "direction",
                        property("STRING", "Finger swipe direction: UP, DOWN, LEFT or RIGHT").put(
                            "enum",
                            org.json.JSONArray().put("UP").put("DOWN").put("LEFT").put("RIGHT")
                        )
                    )
                    .put("times", property("INTEGER", "How many times to scroll, 1..10, default 1")),
                required = listOf("direction")
            )
        )
        .put(
            declaration(
                name = "scroll_to",
                description = "Scroll toward an edge in a bounded batch, waiting for delayed content. A stall does not confirm an edge. edge: TOP = top of a page/feed/list; BOTTOM = bottom of it; START = leftmost home screen page/carousel item; END = rightmost home screen page/carousel item. To refresh a pull-to-refresh feed: call scroll_to TOP, then call scroll DOWN once. For home screen pages, press_key HOME first, then scroll_to START for the first page or scroll_to END for the last page (for a middle page: scroll_to START, then scroll LEFT once per page).",
                properties = org.json.JSONObject()
                    .put(
                        "edge",
                        property("STRING", "Which edge to reach: TOP, BOTTOM, START or END").put(
                            "enum",
                            org.json.JSONArray().put("TOP").put("BOTTOM").put("START").put("END")
                        )
                    ),
                required = listOf("edge")
            )
        )
        .put(
            declaration(
                name = "tap_text",
                description = "Find a visible UI element by its text or content description and tap it. Prefer exact labels. It searches the topmost window first (the app, an open notification shade, quick settings, a dialog or a system window) and then other visible windows. Use this before raw coordinates whenever a button, tab, menu item, notification action, quick-settings tile or toolbar control is readable (including app tabs like 'Home', formatting controls above the keyboard such as 'Font', 'Bold', 'Italic', and labels like 'Close tab', 'Clear all', 'Tabs', 'Flashlight', 'Wi-Fi'). It does not tap the phone's system navigation buttons or Glidewish's Stop button.",
                properties = org.json.JSONObject()
                    .put("text", property("STRING", "Visible text or label to tap"))
                    .put("delete_scope", property("STRING", "For WhatsApp Delete only, set everyone only when explicitly requested. Default me handles both taps.")),
                required = listOf("text")
            )
        )
        .put(
            declaration(
                name = "set_toggle",
                description = "Turn a quick-settings toggle ON or OFF reliably (Bluetooth, Wi-Fi/Internet, Flashlight, Airplane mode, Auto-rotate, Mobile data, Hotspot, Do Not Disturb, etc.). It opens quick settings if needed, finds the matching tile, reads its current On/Off state, taps it at most once only when a change is needed, and verifies the new state. Use this instead of navigating to Settings for these toggles, and do not tap unrelated options (such as OTG) on settings pages.",
                properties = org.json.JSONObject()
                    .put("name", property("STRING", "Toggle name, e.g. Bluetooth, Wi-Fi, Flashlight, Airplane mode, Auto-rotate, Mobile data, Hotspot, Do Not Disturb"))
                    .put(
                        "state",
                        property("STRING", "Desired state: ON or OFF").put(
                            "enum",
                            org.json.JSONArray().put("ON").put("OFF")
                        )
                    ),
                required = listOf("name", "state")
            )
        )
        .put(
            declaration(
                name = "type_text",
                description = "Replace the contents of the currently focused text field with the given text. Tap the field first if nothing is focused. Use for typing messages, notes, searches, URLs and forms.",
                properties = org.json.JSONObject()
                    .put("text", property("STRING", "Text to enter")),
                required = listOf("text")
            )
        )
        .put(
            declaration(
                name = "clear_text",
                description = "Clear (empty) the currently focused text field. Tap the field first if nothing is focused.",
                properties = org.json.JSONObject(),
                required = emptyList()
            )
        )
        .put(
            declaration(
                name = "press_key",
                description = "Perform a phone system action or the keyboard Enter key. BACK = previous screen; HOME = leave or close the foreground app while preserving its Recents card; RECENTS = recent apps overview; NOTIFICATIONS = open the notification shade; QUICK_SETTINGS = open quick settings/status bar toggles (Wi-Fi, Bluetooth, flashlight, airplane mode, auto-rotate, Do Not Disturb, hotspot, etc.); DISMISS_SHADE = close the notification shade or quick settings; POWER_MENU = power options; SPLIT_SCREEN = toggle split screen; LOCK_SCREEN = lock the phone; SCREENSHOT = take a screenshot; MEDIA_PLAY_PAUSE = play or pause current media; ENTER = search only in chats. To send a message use tap_text on the visible Send button once and follow the tool result. Do NOT use HOME to go to an app's home tab/page (tap the app's own 'Home' tab with tap_text instead).",
                properties = org.json.JSONObject()
                    .put(
                        "key",
                        property("STRING", "Key to press").put(
                            "enum",
                            org.json.JSONArray()
                                .put("BACK")
                                .put("HOME")
                                .put("RECENTS")
                                .put("NOTIFICATIONS")
                                .put("QUICK_SETTINGS")
                                .put("DISMISS_SHADE")
                                .put("POWER_MENU")
                                .put("SPLIT_SCREEN")
                                .put("LOCK_SCREEN")
                                .put("SCREENSHOT")
                                .put("MEDIA_PLAY_PAUSE")
                                .put("ENTER")
                        )
                    ),
                required = listOf("key")
            )
        )
        .put(
            declaration(
                name = "volume",
                description = "Adjust media volume or mute/unmute media playback. UP/DOWN change the media volume in steps (1..10); MUTE/UNMUTE toggle media mute. The system volume panel appears briefly.",
                properties = org.json.JSONObject()
                    .put(
                        "direction",
                        property("STRING", "Volume change: UP, DOWN, MUTE or UNMUTE").put(
                            "enum",
                            org.json.JSONArray().put("UP").put("DOWN").put("MUTE").put("UNMUTE")
                        )
                    )
                    .put("steps", property("INTEGER", "How many volume steps for UP/DOWN, 1..10, default 2")),
                required = listOf("direction")
            )
        )
        .put(
            declaration(
                name = "open_app",
                description = "Launch an installed app by its display name or package name.",
                properties = org.json.JSONObject()
                    .put("app", property("STRING", "App name such as WhatsApp, Chrome, Settings, Calendar, or a package name")),
                required = listOf("app")
            )
        )
        .put(
            declaration(
                name = "open_url",
                description = "Open an http or https URL in the default browser. Good for Google searches, maps or opening a website directly.",
                properties = org.json.JSONObject()
                    .put("url", property("STRING", "The http(s) URL to open")),
                required = listOf("url")
            )
        )
        .put(
            declaration(
                name = "close_recent_task",
                description = "Remove one task only for explicit removal from Recents, background tabs or phone tabs. For 'remove that app' after HOME pass app='that app'. For ordinary close or exit use press_key HOME.",
                properties = org.json.JSONObject()
                    .put("app", property("STRING", "App whose Recents task should be closed, e.g. Chrome, Settings, Notes, Glidewish, or yourself")),
                required = listOf("app")
            )
        )
        .put(
            declaration(
                name = "get_ui_tree",
                description = "Read a compact list of the visible UI: labels, editable fields, clickable elements and [scrollable] containers with normalized (0..1000) tap coordinates. Lists each visible window separately (topmost app/active window first, plus any open notification shade, quick settings or system window, and app windows behind Glidewish's floating Stop button), and notes whether the keyboard is open. Use this when text/icons are hard to read from the screenshot, to find exact labels for tap_text, to read notifications or quick-settings tiles, or to locate formatting/font controls, close buttons, tabs, refresh buttons and toggles.",
                properties = org.json.JSONObject(),
                required = emptyList()
            )
        )
        .put(
            declaration(
                name = "wait",
                description = "Wait briefly for the screen to load, a page to refresh, or an animation to finish before taking the next step.",
                properties = org.json.JSONObject()
                    .put("seconds", property("NUMBER", "Seconds to wait, 0.2..10, default 1")),
                required = listOf("seconds")
            )
        )

    private fun deleteMessageProperties() = org.json.JSONObject()
        .put("text", property("STRING", "Exact bubble text without sender or timestamp"))
        .put("order", property("STRING", "NEWEST, OLDEST or UNIQUE"))

    private fun screenPosition() = property("OBJECT", "Position on the current full-screen screenshot")
        .put("properties", org.json.JSONObject().put("x", property("NUMBER", "Horizontal coordinate, 0..1000"))
            .put("y", property("NUMBER", "Vertical coordinate, 0..1000")))
        .put("required", org.json.JSONArray(listOf("x", "y")))

    private fun property(type: String, description: String): org.json.JSONObject =
        org.json.JSONObject().put("type", type).put("description", description)

    private fun declaration(
        name: String,
        description: String,
        properties: org.json.JSONObject,
        required: List<String>,
    ): org.json.JSONObject {
        val parameters = org.json.JSONObject()
            .put("type", "OBJECT")
            .put("properties", properties)
        val action = name in ActionRisk.tools
        if (action) {
            properties.put("risk", property("STRING", "Risk of this exact action")
                .put("enum", org.json.JSONArray(Risk.entries.map { it.name })))
            properties.put("effect", property("STRING", "Describe the concrete effect and its target in 1–160 characters. Keep this identical only for dialogs continuing the same action."))
            properties.put("user_asked", property("BOOLEAN", "True only if the user's own request explicitly specified this action and target."))
            properties.put("scope", property("STRING", "one for one target, bulk for several, permanent for irreversible deletion")
                .put("enum", org.json.JSONArray(ActionScope.entries.map { it.name.lowercase() })))
        }
        val requiredFields = if (action) required + RiskDeclaration.fields else required
        if (requiredFields.isNotEmpty()) parameters.put("required", org.json.JSONArray(requiredFields))
        return org.json.JSONObject()
            .put("name", name)
            .put("description", description)
            .put("behavior", "BLOCKING")
            .put("parameters", parameters)
    }
}
