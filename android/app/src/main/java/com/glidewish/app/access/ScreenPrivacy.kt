package com.glidewish.app.access

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as Node
import com.glidewish.app.agent.PrivacyRules

internal data class ScreenPrivacy(
    val blocked: Boolean = false,
    val masks: List<Rect> = emptyList(),
    val windows: List<Pair<Int, String>> = emptyList(),
    val truncated: Boolean = false,
    val blockReason: PrivacyBlockReason? = null,
    val outsideText: Boolean = false,
) {
    fun blocks(x: Float, y: Float) = blocked || masks.any { it.contains(x.toInt(), y.toInt()) }
    fun intersects(bounds: Rect): Boolean =
        bounds.width() > 0 && bounds.height() > 0 && masks.any { Rect.intersects(bounds, it) }
}

internal enum class PrivacyBlockReason { UNREADABLE_WINDOW, SENSITIVE_CONTENT, NO_VISIBLE_OWNER, INSPECTION_ERROR }

internal fun Node.privateField(): Boolean {
    if (isPassword || PrivacyRules.secretType(inputType)) return true
    if (!isEditable && !className.toString().contains("EditText")) return false
    val hints = listOfNotNull(hintText, contentDescription, viewIdResourceName, text)
        .joinToString(" ").replace('_', ' ')
    return PrivacyRules.secretField(hints)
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

private fun Node.notificationLabel(): Boolean {
    val id = viewIdResourceName.orEmpty()
    return id.contains("notification", true) ||
        id.substringAfterLast('/') in setOf("title", "text", "big_text", "app_name_text", "message_text")
}

private fun Node.mask(masks: MutableList<Rect>, pad: Int = 12) {
    val bounds = Rect()
    try {
        getBoundsInScreen(bounds)
    } catch (_: Exception) {
        return
    }
    if (bounds.isEmpty) return
    bounds.inset(-pad, -pad)
    masks.add(bounds)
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

// Trees from big launchers / Compose screens can easily exceed a few hundred nodes. Only
// genuinely sensitive content should hide a screen; tree size alone must never do that.
private const val MAX_INSPECT_NODES = 8000
private val controlChrome = setOf("back", "home", "menu", "cancel", "close", "ok", "okay", "confirm", "next",
    "continue", "done", "send", "send message", "search", "save", "delete", "allow", "deny", "more options")

internal fun inspectRoot(
    root: Node,
    browsing: Boolean,
    masks: MutableList<Rect>,
    userBlocked: Set<String> = emptySet(),
    onOutsideText: () -> Unit = {},
): Boolean {
    val pkg = root.packageName?.toString() ?: return false
    if (PrivacyRules.protectedApp(pkg, userBlocked)) return false
    val system = pkg.contains("systemui", true)
    val browser = PrivacyRules.browserApp(pkg)
    val stack = ArrayDeque<Pair<Node, Int>>()
    stack.add(root to 0)
    var count = 0
    var aadhaarContext = false
    var validAadhaar = false
    while (stack.isNotEmpty()) {
        val (n, depth) = stack.removeLast()
        // A scan that cannot finish must hide the screen, never report it as safe.
        if (++count > MAX_INSPECT_NODES) return false
        val visible = try {
            n.isVisibleToUser
        } catch (_: Exception) {
            false
        }
        if (!visible) continue
        // A sensitive notification card is covered individually; the rest of the shade
        // (quick settings, other notifications) stays usable.
        if (n.privateCard()) {
            n.mask(masks)
            continue
        }
        val label = n.content()
        val hasNumber = PrivacyRules.hasTwelveDigits(label)
        if (n.isPassword || PrivacyRules.secretType(n.inputType) || (!hasNumber && n.privateField())) return false
        val role = n.className.toString().substringAfterLast('.')
        if (browser || n.card() || role in setOf("WebView", "SurfaceView", "TextureView", "ImageView")) onOutsideText()
        if (label.isNotBlank()) {
            if (PrivacyRules.screenSensitive(label)) return false
            if (!browsing && browser && PrivacyRules.privateBrowsingLabel(label, n.viewIdResourceName.orEmpty())) return false
            aadhaarContext = aadhaarContext || PrivacyRules.hasAadhaarContext(label)
            if (hasNumber) {
                validAadhaar = validAadhaar || PrivacyRules.hasValidAadhaarNumber(label)
                n.mask(masks)
            }
            if (validAadhaar && aadhaarContext) return false
            if (system && PrivacyRules.privateNotice(label) && n.notificationLabel()) {
                n.mask(masks, 8)
                continue
            }
            if (!hasNumber && (!system || n.notificationLabel()) && label.trim().lowercase() !in controlChrome)
                onOutsideText()
        }
        val childCount = try {
            n.childCount
        } catch (_: Exception) {
            0
        }
        if (childCount > 0 && depth >= 250) return false
        if (depth < 250) {
            for (i in 0 until childCount) {
                val child = try {
                    n.getChild(i)
                } catch (_: Exception) {
                    null
                } ?: continue
                stack.add(child to depth + 1)
            }
        }
    }
    return true
}
