package com.glidewish.app.access

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as Node
import com.glidewish.app.agent.PrivacyRules

internal data class ScreenPrivacy(
    val blocked: Boolean = false,
    val masks: List<Rect> = emptyList(),
    val windows: List<Pair<Int, String>> = emptyList()
) {
    fun blocks(x: Float, y: Float) = blocked || masks.any { it.contains(x.toInt(), y.toInt()) }
}

internal fun Node.privateField(): Boolean {
    if (isPassword || PrivacyRules.secretType(inputType)) return true
    if (!isEditable && !className.toString().contains("EditText")) return false
    val hints = listOfNotNull(hintText, contentDescription, viewIdResourceName, text)
        .joinToString(" ").replace('_', ' ')
    return PrivacyRules.hidden(hints, true) || Regex("""(?i)\b(pin|verification|verify|code|pass word)\b""").containsMatchIn(hints)
}

private fun Node.content() = listOfNotNull(text, contentDescription, hintText,
    if (android.os.Build.VERSION.SDK_INT >= 30) stateDescription else null).joinToString(" ")

private fun Node.card(): Boolean {
    val id = viewIdResourceName.orEmpty().substringAfterLast('/')
    return className.toString().contains("NotificationRow", true) ||
        id in setOf("expandableNotificationRow", "expandable_notification_row", "notification_row",
            "notification_card", "heads_up_notification", "notification_main_column",
            "notification_content", "notification_content_container", "status_bar_latest_event_content")
}

// Inspect cards locally. Never pass the original node tree of a private card to tool serializers.
internal fun Node.privateCard(): Boolean {
    if (!card()) return false
    val content = StringBuilder()
    var count = 0
    fun read(n: Node, depth: Int): Boolean {
        if (depth > 40 || ++count > 600 || n.privateField()) return false
        content.append(n.content()).append(' ')
        if (n.viewIdResourceName.orEmpty().contains("messaging", true)) return false
        for (i in 0 until n.childCount) if (!read(n.getChild(i) ?: return false, depth + 1)) return false
        return true
    }
    return !read(this, 0) || content.isBlank() || PrivacyRules.privateNotice(content.toString())
}

internal fun inspectRoot(root: Node, browsing: Boolean, masks: MutableList<Rect>): Boolean {
    val pkg = root.packageName?.toString() ?: return false
    if (PrivacyRules.protectedApp(pkg)) return false
    val system = pkg.contains("systemui", true)
    var count = 0
    fun inspect(n: Node, depth: Int): Boolean {
        if (depth > 48 || ++count > 1600) return false
        if (n.isVisibleToUser && n.privateCard()) {
            val bounds = Rect().also(n::getBoundsInScreen)
            if (bounds.isEmpty) return false
            bounds.inset(-12, -12)
            masks.add(bounds)
            return true
        }
        if (n.isVisibleToUser) {
            val label = n.content()
            if (n.privateField() || PrivacyRules.hidden(label, browsing)) return false
            if (system && PrivacyRules.privateNotice(label) &&
                (n.viewIdResourceName.orEmpty().contains("notification", true) ||
                    n.viewIdResourceName.orEmpty().substringAfterLast('/') in
                    setOf("title", "text", "big_text", "app_name_text", "message_text"))) return false
        }
        for (i in 0 until n.childCount) {
            val child = n.getChild(i) ?: return false
            if (!inspect(child, depth + 1)) return false
        }
        return true
    }
    return inspect(root, 0)
}
