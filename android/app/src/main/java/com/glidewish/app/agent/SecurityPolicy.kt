package com.glidewish.app.agent

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import kotlin.math.hypot

enum class Verdict {
    ALLOW, CONFIRM, BLOCK;

    fun atLeast(other: Verdict): Verdict = if (ordinal >= other.ordinal) this else other
}

/**
 * Tracks the current user request. Tool calls are only allowed while a user request is
 * active (set by speech transcription or a typed command, cleared at turn end or interrupt).
 */
class RequestTracker(private val maxActions: Int = MAX_ACTIONS) {
    @Volatile
    var turnOpen: Boolean = false
        private set

    @Volatile
    private var completedAt: Long = 0L

    @Volatile
    private var interrupted: Boolean = false

    /** Last request text; kept after turn completion so speech policy can inspect it. */
    @Volatile
    var text: String = ""
        private set

    @Volatile
    var actions: Int = 0
        private set

    /** True while the user's request is live or shortly after it, for follow-up tool calls. */
    fun isActive(now: Long, graceMs: Long = FOLLOWUP_GRACE_MS): Boolean =
        if (interrupted) false else turnOpen || (completedAt > 0L && now - completedAt <= graceMs)

    fun onUserText(chunk: String, now: Long = 0L) {
        interrupted = false
        completedAt = 0L
        if (!turnOpen) {
            text = ""
            turnOpen = true
            actions = 0
        }
        append(chunk)
    }

    fun append(chunk: String) {
        if (chunk.isEmpty()) return
        // Speech transcription splits one utterance into chunks. Join them on a word
        // boundary (a chunk split can land mid-word) and strip the addressing phrase
        // from the whole request, so request-anchored parsers always see the task.
        val joined = if (text.isNotEmpty() && !text.endsWith(' ') && !chunk.startsWith(' ')) {
            "$text $chunk"
        } else {
            text + chunk
        }
        text = PolicyRules.stripAddressing(joined).takeLast(400)
    }

    fun complete(now: Long = 0L) {
        if (turnOpen) {
            turnOpen = false
            completedAt = now
        }
    }

    /** Keeps an in-progress follow-up sequence alive while the model/overlay is still working. */
    fun touch(now: Long = 0L) {
        if (!interrupted && !turnOpen && completedAt > 0L) completedAt = now
    }

    fun interrupt() {
        turnOpen = false
        interrupted = true
        completedAt = 0L
    }

    fun reset() {
        turnOpen = false
        interrupted = false
        completedAt = 0L
        text = ""
        actions = 0
    }

    /** Counts one screen-changing action; returns true when the request budget is exceeded. */
    fun overActionLimit(): Boolean {
        actions++
        return actions > maxActions
    }

    /**
     * Extends the current request's budget after the user explicitly confirms continuing past
     * the limit. Resetting the counter grants one fresh batch instead of re-asking on every
     * later action in the same task.
     */
    fun extendAfterLimitConfirmation() {
        if (!interrupted) actions = 0
    }

    companion object {
        const val MAX_ACTIONS = 40
        const val FOLLOWUP_GRACE_MS = 30_000L
    }
}

object PolicyRules {
    const val SLOP_PX = 24f

    // Quick-settings tiles that set_toggle may flip without an extra approval prompt.
    private val QUICK_TILES = setOf(
        "wifi", "internet", "wlan", "wifiinternet", "wi",
        "bluetooth", "flashlight", "torch",
        "airplane", "airplanemode", "flightmode",
        "dnd", "donotdisturb", "donotdisturbmode",
        "autorotate", "autoorientation", "rotate",
        "mobiledata", "cellular", "celldata", "data",
        "hotspot", "wifihotspot", "personaphotspot", "tethering",
        "location", "gps", "nfc", "batterysaver", "darktheme", "nightlight",
        "eyedcomfort", "syncing", "sync", "screencast", "cast",
        "screentimeout", "rotationlock", "volume", "silent", "vibrate"
    )

    fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    fun isQuickTile(name: String): Boolean = normalize(name) in QUICK_TILES

    // A spoken request may begin by addressing the assistant. It is stripped only when a
    // task verb follows (possibly after a contrast lead-in such as "instead of X"), so
    // "glide install telegram" becomes "install telegram" while a sentence using "glide"
    // as its own verb ("glide through my photos") is untouched.
    private const val TASK_VERBS = """open|launch|start|install|download|search|find|look|send|text|message|dm|reply|type|write|""" +
        """delete|remove|erase|clear|play|pause|set|turn|toggle|enable|disable|go|call|dial|show|check|read|""" +
        """close|swipe|scroll|tap|take|give|make|create|add|mark|move|share|post|buy|order|pay"""
    private val addressing = Regex(
        """^\s*(?:(?:hey|hi|ok|okay|please|just|can you|could you|would you)\s+)*""" +
            """(?:glidewish|glide)\b[,:;.!]?\s+(?:(?:please|just|now|actually|so|ok|okay)\s+)*""" +
            """(?=(?:can you\s+|could you\s+|would you\s+)?""" +
            """(?:(?:$TASK_VERBS)\b|(?:instead\s+of|rather\s+than)\b[^.!?]{0,100}?\b(?:$TASK_VERBS)\b))""",
        RegexOption.IGNORE_CASE,
    )

    private val onlyAddressing = Regex(
        """^\s*(?:(?:hey|hi|ok|okay|please|just|can you|could you|would you)\s+)*""" +
            """(?:glidewish|glide)\b[,:;.!]?\s*$""",
        RegexOption.IGNORE_CASE,
    )

    /** True when a partial transcript contains only the wake/addressing phrase. */
    fun isOnlyAddressing(text: String): Boolean = onlyAddressing.matches(text.trim())

    /** Removes a leading phrase addressing the assistant before the actual task. */
    fun stripAddressing(text: String): String {
        val trimmed = text.trim()
        return addressing.replaceFirst(trimmed, "").trim().ifBlank { trimmed }
    }

    fun normalizeLabel(label: String): String =
        label.lowercase(Locale.ROOT)
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd(':', '.', '!', '?')

    /** Exact match for a risky control; "Send" and "Send message" are accepted synonyms. */
    fun exactRiskyMatch(query: String, label: String): Boolean {
        val q = normalizeLabel(query)
        val l = normalizeLabel(label)
        if (q.isEmpty() || l.isEmpty()) return false
        if (q == l) return true
        return q in SEND_SYNONYMS && l in SEND_SYNONYMS
    }

    private val SEND_SYNONYMS = setOf("send", "send message")

    fun swipeIsTap(dxPx: Float, dyPx: Float): Boolean = hypot(dxPx, dyPx) <= SLOP_PX

    /** Judge the real resolved control labels, not the model-supplied query. */
    fun riskyTarget(labels: List<String>, packageName: String): Boolean {
        if (labels.any { RiskyActions.isRisky(it) }) return true
        return labels.none { it.isNotBlank() } && RiskyActions.riskyPackage(packageName)
    }
}

object UrlPolicy {
    private val SEARCH_HOSTS = setOf(
        "google.com", "bing.com", "duckduckgo.com", "search.brave.com", "ecosia.org"
    )

    fun verdict(url: String, request: String): Verdict {
        val parsed = url.trim().toHttpUrlOrNull() ?: return Verdict.CONFIRM
        if (parsed.scheme != "http" && parsed.scheme != "https") return Verdict.CONFIRM
        val host = parsed.host.lowercase(Locale.ROOT).removePrefix("www.")
        val hasQuery = !parsed.query.isNullOrEmpty()
        if (host in spokenHosts(request) && !hasQuery) return Verdict.ALLOW
        if (host in SEARCH_HOSTS && hasQuery) {
            val queryWords = parsed.queryParameterNames
                .flatMap { key -> parsed.queryParameterValues(key).filterNotNull() }
                .flatMap { words(it) }
                .toSet()
            if (queryWords.isNotEmpty() && queryWords.all { it in words(request) }) {
                return Verdict.ALLOW
            }
        }
        return Verdict.CONFIRM
    }

    private fun spokenHosts(request: String): Set<String> =
        Regex("""(?i)\b(?:https?://)?(?:www\.)?([a-z0-9-]+(?:\.[a-z0-9-]+)+)\b""")
            .findAll(request)
            .map { it.groupValues[1].lowercase(Locale.ROOT).removePrefix("www.") }
            .toSet()

    internal fun words(text: String): List<String> =
        text.lowercase(Locale.ROOT)
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.isNotEmpty() }
}

object AddressBarPolicy {
    private val urlLike = Regex("""^(?:https?://|www\.)\S+$""", RegexOption.IGNORE_CASE)
    private val hostLike = Regex("""^[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:[/?#]\S*)?$""", RegexOption.IGNORE_CASE)

    fun verdict(input: String, request: String): Verdict {
        val text = input.trim()
        if (text.isEmpty()) return Verdict.ALLOW
        if (urlLike.matches(text) || hostLike.matches(text)) {
            val normalized = if (text.startsWith("http://", true) || text.startsWith("https://", true)) {
                text
            } else {
                "https://$text"
            }
            return UrlPolicy.verdict(normalized, request)
        }
        val inputWords = UrlPolicy.words(text)
        if (inputWords.isNotEmpty() && inputWords.all { it in UrlPolicy.words(request) }) {
            return Verdict.ALLOW
        }
        return Verdict.CONFIRM
    }
}

/** The real resolved target a tool call would act on, never the model's claimed label. */
data class GateTarget(
    val packageName: String = "",
    val appLabel: String = "",
    val labels: List<String> = emptyList(),
    /** Extra human-readable context for the approval prompt (field hint, switch, coordinates…). */
    val detail: String = "",
    val isAddressBar: Boolean = false,
    val isSearchField: Boolean = false,
    val isSystemUi: Boolean = false,
    val isQuickTile: Boolean = false,
    val partialRisky: Boolean = false,
    val ambiguous: Boolean = false,
    val sliderRisky: Boolean = false,
    val fieldText: String = "",
    val url: String = "",
    /** Stable fingerprint of the resolved target, used to refuse if the screen changed. */
    val key: String = "",
) {
    fun promptLabel(fallback: String = ""): String =
        labels.firstOrNull { it.isNotBlank() }?.trim().orEmpty().ifEmpty {
            detail.trim().ifEmpty { fallback }
        }
}

data class GateCall(
    val name: String,
    val text: String = "",
    val url: String = "",
    val key: String = "",
    val toggleName: String = "",
    val toggleState: String = "",
    val distancePx: Float = Float.MAX_VALUE,
    val x1: Float = 0f,
    val y1: Float = 0f,
    val x2: Float = 0f,
    val y2: Float = 0f,
    val controlId: String? = null,
) {
    val isEnter: Boolean get() = name == "press_key" && key.trim().equals("ENTER", true)
    val isSwipeTap: Boolean get() = name == "swipe" && PolicyRules.swipeIsTap(distancePx, 0f)
}

/**
 * Central policy for every model tool call. Kotlin enforces this on the phone, so no
 * prompt wording or injected screen text can bypass it.
 */
object ToolGate {
    private val OWN_GESTURE_TOOLS = setOf(
        "tap", "tap_text", "long_press", "double_tap", "pinch", "swipe", "scroll",
        "scroll_to", "type_text", "clear_text", "choose_document", "select_message", "quote_message", "delete_message", "delete_messages",
        "delete_my_messages_today"
    )
    private val NODE_TOOLS = setOf("tap", "tap_text", "long_press", "double_tap", "delete_message", "delete_messages",
        "delete_my_messages_today")
    private val OUTBOUND_TOOLS = setOf(
        "open_url", "open_app", "type_text", "open_url_dummy", "choose_document",
        "select_message", "close_recent_task", "set_toggle"
    )

    fun isOwnGesture(call: GateCall): Boolean =
        call.name in OWN_GESTURE_TOOLS || call.isEnter

    fun isInstallerOrPermission(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.ROOT)
        return p.contains("permissioncontroller") || p.contains("packageinstaller") ||
            p.endsWith(".installer") || p == "com.android.vending" || p == "com.google.android.vending"
    }

    fun nodeVerdict(
        labels: List<String>,
        packageName: String,
        userBlocked: Set<String> = emptySet(),
    ): Verdict {
        if (labels.any { RiskyActions.isRisky(it) }) return Verdict.CONFIRM
        if (isInstallerOrPermission(packageName)) return Verdict.CONFIRM
        val pkg = packageName.lowercase(Locale.ROOT)
        val blocked = userBlocked.any { it.equals(pkg, true) }
        if (labels.none { it.isNotBlank() } && (RiskyActions.riskyPackage(pkg) || blocked)) {
            return Verdict.CONFIRM
        }
        return Verdict.ALLOW
    }

    private fun outbound(call: GateCall): Boolean =
        call.isEnter || call.name in OUTBOUND_TOOLS

    fun verdict(
        call: GateCall,
        target: GateTarget,
        request: String,
        ownPackage: String,
        audioUntrusted: Boolean = false,
        overActionLimit: Boolean = false,
        userBlocked: Set<String> = emptySet(),
        confirmRiskyEnabled: Boolean = true,
    ): Verdict {
        if (call.name == "tap_text" && target.partialRisky) return Verdict.BLOCK
        if (call.name == "tap_text" && target.ambiguous &&
            (target.labels.any { RiskyActions.isRisky(it) } || target.packageName.isNotEmpty() && isSensitivePackage(target.packageName, userBlocked))
        ) return Verdict.BLOCK
        if (target.packageName.isNotEmpty() && ownPackage.isNotEmpty() &&
            target.packageName == ownPackage && isOwnGesture(call)
        ) return Verdict.BLOCK

        var base = when (call.name) {
            "open_url" -> UrlPolicy.verdict(target.url.ifBlank { call.url }, request)
            "type_text" -> if (target.isAddressBar) AddressBarPolicy.verdict(call.text, request) else Verdict.ALLOW
            "press_key" -> if (call.isEnter) when {
                target.isAddressBar -> AddressBarPolicy.verdict(target.fieldText, request)
                target.isSearchField -> Verdict.ALLOW
                else -> Verdict.CONFIRM
            } else Verdict.ALLOW
            "set_toggle" -> if (target.isSystemUi && target.isQuickTile) Verdict.ALLOW else Verdict.CONFIRM
            in NODE_TOOLS -> nodeVerdict(target.labels, target.packageName, userBlocked)
            "swipe" -> when {
                PolicyRules.swipeIsTap(call.distancePx, 0f) ->
                    nodeVerdict(target.labels, target.packageName, userBlocked)
                target.sliderRisky -> Verdict.CONFIRM
                else -> Verdict.ALLOW
            }
            else -> Verdict.ALLOW
        }
        if (base == Verdict.ALLOW && audioUntrusted && outbound(call)) base = Verdict.CONFIRM
        if (base == Verdict.CONFIRM && !confirmRiskyEnabled) base = Verdict.ALLOW
        if (base == Verdict.ALLOW && overActionLimit) {
            base = if (confirmRiskyEnabled) Verdict.CONFIRM else Verdict.ALLOW
        }
        return base
    }

    private fun isSensitivePackage(pkg: String, userBlocked: Set<String>): Boolean =
        RiskyActions.riskyPackage(pkg) || userBlocked.any { it.equals(pkg, true) }

    fun prompt(
        call: GateCall,
        target: GateTarget,
        ownPackage: String,
        audioUntrusted: Boolean = false,
        overActionLimit: Boolean = false,
    ): String {
        val app = target.appLabel.ifBlank { target.packageName.ifBlank { "unknown app" } }
        val label = target.promptLabel(call.text.ifBlank { call.toggleName })
        val evidence = buildString {
            append("App: ").append(app)
            if (target.packageName.isNotBlank() && target.packageName != app) append(" (").append(target.packageName).append(')')
            if (target.detail.isNotBlank()) append("\nTarget: ").append(target.detail)
            else if (target.labels.isNotEmpty()) append("\nTarget: ").append(target.labels.joinToString(" | ").take(200))
        }
        val action = when (call.name) {
            "open_url" -> "Open this full URL?\n${target.url.ifBlank { call.url }}"
            "type_text" -> if (target.isAddressBar)
                "Type this into the browser address bar and continue?\n\"${call.text.take(300)}\""
            else "Type this text into the focused field?\n\"${call.text.take(300)}\""
            "press_key" -> if (call.isEnter) "Press Enter to submit this field?" else "Press ${call.key}?"
            "set_toggle" -> "Change quick setting \"${call.toggleName}\" to ${call.toggleState}?"
            "swipe" -> if (call.isSwipeTap) "Allow this tap-like gesture on \"$label\"?"
            else "Allow this swipe${if (label.isNotBlank()) " from \"$label\"" else ""}?\nFrom (${call.x1.toInt()}, ${call.y1.toInt()}) to (${call.x2.toInt()}, ${call.y2.toInt()})"
            in NODE_TOOLS -> "Allow \"$label\" once in $app?"
            else -> "Allow ${call.name} in $app?"
        }
        return buildString {
            append(action)
            append('\n').append(evidence)
            if (audioUntrusted) append("\nMedia is playing on the speaker without headphones, so this request may not be from you.")
            if (overActionLimit) append("\nThis request has already used more than ${RequestTracker.MAX_ACTIONS} actions. Continue?")
        }
    }
}
