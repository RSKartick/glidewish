package com.glidewish.app.access

import com.glidewish.app.overlay.Area
import com.glidewish.app.overlay.CaptionScene
import com.glidewish.app.agent.PrivacyRules
import com.glidewish.app.settings.AppSettings
import androidx.core.net.toUri
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.WindowManager
import com.glidewish.app.agent.TaskSafety
import com.glidewish.app.agent.LastHomeApp
import com.glidewish.app.overlay.PointerOverlay
import com.glidewish.app.overlay.PointerStroke
import com.glidewish.app.agent.ActionResult
import com.glidewish.app.util.Coordinates
import com.glidewish.app.agent.PolicyRules
import com.glidewish.app.agent.RiskyActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume

/** A real control resolved from the accessibility tree, used by the tool security gate. */
internal data class ResolvedTarget(
    val packageName: String,
    val labels: List<String>,
    val matchedLabel: String,
    val detail: String,
    val key: String,
    val point: Pair<Float, Float>,
    val tapX: Int,
    val tapY: Int,
    val clickable: AccessibilityNodeInfo?,
    val clickAreaFraction: Float,
    val ambiguous: Boolean = false,
    val partialRisky: Boolean = false,
)

internal data class ToggleInfo(
    val packageName: String,
    val label: String,
    val isOn: Boolean?,
    val key: String,
)

internal data class FieldState(
    val packageName: String,
    val hint: String,
    val isAddressBar: Boolean,
    val isSearchField: Boolean,
    val fieldText: String = "",
)

class GlidewishAccessibilityService : AccessibilityService() {

    private val pointer = lazy { PointerOverlay(this) }
    fun pointerShowing() = pointer.isInitialized() && pointer.value.showing

    /** Visual demonstration only. Never dispatch an input from the preview. */
    fun previewPointer() {
        val size = realSize()
        val x = size.x * 0.5f
        indicate(listOf(
            PointerStroke(x, size.y * 0.68f, duration = 160),
            PointerStroke(x, size.y * 0.68f, x, size.y * 0.32f, 850, 550)
        ))
    }

    fun clearPointer() {
        focusPoint = null
        if (pointer.isInitialized()) pointer.value.clear()
    }

    @Volatile private var focusPoint: Pair<Long, Area>? = null

    // Only geometry leaves this method. No labels, pixels or chat content are retained.
    internal fun captionScene(): CaptionScene {
        val controls = mutableListOf<Area>()
        val content = mutableListOf<Area>()
        val size = realSize()
        val gap = (resources.displayMetrics.density * 6).toInt()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo, depth: Int) {
            if (++visited > 350 || depth > 32) return
            if (node.isVisibleToUser) {
                val r = Rect().also(node::getBoundsInScreen)
                if (!r.isEmpty && r.height() < size.y * 0.55f && r.intersects(0, 0, size.x, size.y)) {
                    val area = Area(r.left - gap, r.top - gap, r.right + gap, r.bottom + gap)
                    if (node.isFocused || node.isEditable || node.isClickable || node.isCheckable) controls.add(area)
                    else if (node.childCount == 0 || node.text != null || node.contentDescription != null) content.add(area)
                }
            }
            for (i in 0 until node.childCount) {
                if (visited >= 350) break
                node.getChild(i)?.let { visit(it, depth + 1) }
            }
        }
        for ((_, root) in allWindowRoots()) {
            if (root.packageName?.toString() != packageName) visit(root, 0)
        }
        return CaptionScene(recentTarget(), controls, content, imeTopInsetPx())
    }

    internal fun recentTarget() = focusPoint?.takeIf {
        android.os.SystemClock.elapsedRealtime() - it.first < 5000L
    }?.second

    private fun indicate(strokes: List<PointerStroke>) {
        strokes.lastOrNull()?.let {
            val r = (resources.displayMetrics.density * 36).toInt()
            val x = it.toX.toInt()
            val y = it.toY.toInt()
            focusPoint = android.os.SystemClock.elapsedRealtime() to Area(x - r, y - r, x + r, y + r)
        }
        // A display failure must never trigger a second input.
        runCatching { pointer.value.show(strokes) }
    }

    fun clickNode(node: AccessibilityNodeInfo, hold: Boolean = false): Boolean {
        val bounds = Rect().also(node::getBoundsInScreen)
        if (node.privateField() || privacy().blocks(bounds.exactCenterX(), bounds.exactCenterY())) return false
        val action = if (hold) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        val accepted = node.performAction(action)
        if (accepted && !bounds.isEmpty) indicate(listOf(PointerStroke(
            bounds.exactCenterX(), bounds.exactCenterY(), duration = if (hold) 480 else 60
        )))
        return accepted
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen frames come from MediaProjection; the UI tree is read on demand by tool calls.
    }

    override fun onInterrupt() = clearPointer()

    override fun onUnbind(intent: Intent?): Boolean {
        clearPointer()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearPointer()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun realSize(): Point {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val point = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(point)
            point
        }
    }

    private suspend fun performGesture(vararg strokes: PointerStroke): Boolean =
        suspendCancellableCoroutine { continuation ->
            val guard = privacy()
            if (guard.blocked || strokes.any { stroke ->
                    guard.blocks(stroke.fromX, stroke.fromY) || guard.blocks(stroke.toX, stroke.toY)
                }) {
                continuation.resume(false)
                return@suspendCancellableCoroutine
            }
            val builder = GestureDescription.Builder()
            for (s in strokes) {
                val path = Path().apply {
                    moveTo(s.fromX, s.fromY)
                    if (s.moving) lineTo(s.toX, s.toY)
                }
                builder.addStroke(GestureDescription.StrokeDescription(path, s.start, s.duration))
            }
            val gesture = builder.build()
            val dispatched = try {
                dispatchGesture(
                    gesture,
                    object : GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (continuation.isActive) continuation.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            clearPointer()
                            if (continuation.isActive) continuation.resume(false)
                        }
                    },
                    Handler(Looper.getMainLooper())
                )
            } catch (_: Exception) {
                false
            }
            if (dispatched) indicate(strokes.toList())
            if (!dispatched && continuation.isActive) continuation.resume(false)
        }

    fun pointAt(nx: Float, ny: Float): ActionResult {
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x).toFloat()
        val y = Coordinates.toPx(ny, size.y).toFloat()
        indicate(listOf(PointerStroke(x, y, duration = 1700)))
        return if (pointerShowing()) ActionResult(true, "Highlight shown. No tap dispatched.", 0L)
            else ActionResult(false, "Pointer unavailable or disabled. Explain the location verbally.", 0L)
    }

    suspend fun tapNormalized(nx: Float, ny: Float): ActionResult {
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x)
        val y = Coordinates.toPx(ny, size.y)
        val ok = performGesture(PointerStroke(x.toFloat(), y.toFloat(), duration = 60L))
        return if (ok) ActionResult(true, "Tapped ($x, $y)", 420L, nx to ny)
        else ActionResult(false, "Tap gesture was cancelled", 150L)
    }

    suspend fun longPressNormalized(nx: Float, ny: Float, durationMs: Long): ActionResult {
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x)
        val y = Coordinates.toPx(ny, size.y)
        val ok = performGesture(PointerStroke(x.toFloat(), y.toFloat(), duration = durationMs.coerceIn(300L, 2000L)))
        return if (ok) ActionResult(true, "Long-pressed ($x, $y)", 420L, nx to ny)
        else ActionResult(false, "Long-press gesture was cancelled", 150L)
    }

    suspend fun doubleTapNormalized(nx: Float, ny: Float): ActionResult {
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x).toFloat()
        val y = Coordinates.toPx(ny, size.y).toFloat()
        val ok = performGesture(PointerStroke(x, y, duration = 50), PointerStroke(x, y, duration = 50, start = 150))
        return if (ok) ActionResult(true, "Double-tapped ($x, $y)", 480L, nx to ny)
        else ActionResult(false, "Double-tap gesture was cancelled", 150L)
    }

    suspend fun pinchNormalized(nx: Float, ny: Float, zoomIn: Boolean): ActionResult {
        val size = realSize()
        val cx = Coordinates.toPx(nx, size.x).toFloat()
        val cy = Coordinates.toPx(ny, size.y).toFloat()
        val minDim = minOf(size.x, size.y).toFloat()
        val limit = minOf(cx - 4f, size.x - cx - 4f).coerceAtLeast(minDim * 0.02f)
        val rawFrom = minDim * (if (zoomIn) 0.08f else 0.28f)
        val rawTo = minDim * (if (zoomIn) 0.28f else 0.08f)
        val from = minOf(rawFrom, limit * 0.45f)
        val to = minOf(rawTo, limit * 0.95f)
        val ok = performGesture(
            PointerStroke(cx - from, cy, cx - to, cy, 320),
            PointerStroke(cx + from, cy, cx + to, cy, 320)
        )
        return if (ok) {
            ActionResult(true, if (zoomIn) "Pinched to zoom in" else "Pinched to zoom out", 450L)
        } else {
            ActionResult(false, "Pinch gesture was cancelled", 150L)
        }
    }

    suspend fun swipeNormalized(
        nx1: Float, ny1: Float, nx2: Float, ny2: Float, durationMs: Long
    ): ActionResult {
        val size = realSize()
        val x1 = Coordinates.toPx(nx1, size.x)
        val y1 = Coordinates.toPx(ny1, size.y)
        val x2 = Coordinates.toPx(nx2, size.x)
        val y2 = Coordinates.toPx(ny2, size.y)
        val ok = performGesture(PointerStroke(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(),
            durationMs.coerceIn(100L, 2000L)))
        return if (ok) ActionResult(true, "Swiped ($x1,$y1) to ($x2,$y2)", 450L)
        else ActionResult(false, "Swipe gesture was cancelled", 150L)
    }

    /** Scroll one step in [direction] where direction is the finger swipe direction. */
    suspend fun scrollDirection(direction: String): ActionResult {
        val dir = direction.trim().uppercase(Locale.ROOT)
        val coords = when (dir) {
            "UP" -> floatArrayOf(500f, 720f, 500f, 280f)
            "DOWN" -> floatArrayOf(500f, 280f, 500f, 720f)
            "LEFT" -> floatArrayOf(800f, 500f, 200f, 500f)
            "RIGHT" -> floatArrayOf(200f, 500f, 800f, 500f)
            else -> return ActionResult(false, "Unknown scroll direction: $direction. Use UP, DOWN, LEFT or RIGHT.", 150L)
        }
        val swipe = swipeNormalized(coords[0], coords[1], coords[2], coords[3], 260L)
        return if (swipe.ok) ActionResult(true, "Swiped $dir", 420L) else swipe
    }

    /**
     * Root of the topmost app/system window (active app, notification shade, quick settings,
     * dialog, split-screen pane), skipping the keyboard and Glidewish's own overlay windows.
     */
    private fun topAppRoot(): AccessibilityNodeInfo? {
        try {
            val imePackages = imeRootPackages()
            for (window in windows) {
                if (window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                    window.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                ) continue
                val root = try {
                    window.root
                } catch (_: Exception) {
                    null
                } ?: continue
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg == packageName) continue
                // Ignore extra helper windows belonging to the keyboard app (e.g. an emoji
                // panel or keyboard toolbar) that some IMEs expose as non-IME system windows.
                if (pkg in imePackages && window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                return root
            }
        } catch (_: Exception) {
        }
        return rootInActiveWindow
    }

    /** Packages of the currently visible keyboard windows. */
    private fun imeRootPackages(): Set<String> {
        val result = HashSet<String>()
        try {
            for (window in windows) {
                if (window.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                val root = try {
                    window.root
                } catch (_: Exception) {
                    null
                } ?: continue
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg.isNotEmpty()) result.add(pkg)
            }
        } catch (_: Exception) {
        }
        return result
    }

    /** The on-screen keyboard window if it is currently shown. */
    private fun imeWindow(): AccessibilityWindowInfo? {
        return try {
            val all = windows.filter { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            all.firstOrNull { it.isActive } ?: all.firstOrNull { window ->
                val bounds = Rect()
                window.getBoundsInScreen(bounds)
                bounds.height() > 80
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Largest visible scrollable container in the top window, if any. */
    private fun findScrollableNode(): AccessibilityNodeInfo? {
        val root = topAppRoot() ?: return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 0)
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        for (node in nodes) {
            if (!node.isVisibleToUser || !node.isScrollable) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val area = bounds.width().toLong() * bounds.height()
            if (area > bestArea) {
                bestArea = area
                best = node
            }
        }
        return best
    }

    fun hasScrollableContainer(): Boolean = findScrollableNode() != null

    /**
     * Scroll a scrollable container through accessibility (no touch gesture, so it never
     * triggers pull-to-refresh or overscroll). Returns false if nothing could be scrolled.
     */
    fun accessibilityScroll(forward: Boolean, horizontal: Boolean): Boolean {
        val node = findScrollableNode() ?: return false
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        return try {
            val bounds = Rect().also(node::getBoundsInScreen)
            val ok = node.performAction(action)
            if (ok && !bounds.isEmpty) {
                val scale = if (forward) 0.2f else -0.2f
                val dx = if (horizontal) bounds.width() * scale else 0f
                val dy = if (horizontal) 0f else bounds.height() * scale
                val x = bounds.exactCenterX()
                val y = bounds.exactCenterY()
                indicate(listOf(PointerStroke(x + dx, y + dy, x - dx, y - dy, 180)))
            }
            ok
        } catch (_: Exception) {
            false
        }
    }

    private data class TextTarget(
        val label: String,
        val clickable: AccessibilityNodeInfo?,
        val tapX: Int,
        val tapY: Int,
        val point: Pair<Float, Float>,
        val clickAreaFraction: Float,
        val node: AccessibilityNodeInfo? = null,
        val rootPackage: String = "",
        val rootWindowId: Int = 0,
        val ambiguous: Boolean = false,
    )

    /** Normalized point of the element tap_text would tap, or null when nothing matches. */
    fun locateText(query: String): Pair<Float, Float>? = findTextTarget(query)?.point

    fun screenSizePx(): Pair<Int, Int> = realSize().let { it.x to it.y }

    fun topPackageName(): String = try {
        topAppRoot()?.packageName?.toString().orEmpty()
    } catch (_: Exception) {
        ""
    }

    /**
     * True when Glidewish's own main UI is the focused application window. Overlays and
     * helper windows are ignored; gestures on Glidewish itself are blocked by the gate.
     */
    fun ownAppInFront(): Boolean = try {
        val active = rootInActiveWindow?.packageName?.toString()
        if (active == packageName) true
        else windows.any { w ->
            try {
                w.isFocused && w.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    w.root?.packageName?.toString() == packageName
            } catch (_: Exception) {
                false
            }
        }
    } catch (_: Exception) {
        false
    }

    fun appLabel(pkg: String): String {
        if (pkg.isEmpty()) return ""
        return try {
            val pm = packageManager
            @Suppress("DEPRECATION")
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString().ifBlank { pkg }
        } catch (_: Exception) {
            pkg
        }
    }

    /**
     * Real labels that identify a control: its own text/contentDescription, the clickable
     * ancestor's label and one level of labelled children (for icon buttons or container
     * buttons whose label sits on a child Text/Image). Never a model-supplied string.
     */
    private fun collectTargetLabels(vararg starts: AccessibilityNodeInfo?): List<String> {
        val labels = LinkedHashSet<String>()
        fun add(n: AccessibilityNodeInfo?) {
            if (n == null || n.isPassword) return
            try {
                n.text?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 140 }?.let { labels.add(it) }
                n.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() && it.length <= 180 }?.let { labels.add(it) }
            } catch (_: Exception) {
            }
        }
        fun addDescendants(start: AccessibilityNodeInfo, maxDepth: Int) {
            var visited = 0
            fun walk(n: AccessibilityNodeInfo, depth: Int) {
                if (depth > maxDepth || visited >= 30) return
                visited++
                add(n)
                val count = try {
                    n.childCount
                } catch (_: Exception) {
                    0
                }
                for (i in 0 until minOf(count, 12)) {
                    val child = try {
                        n.getChild(i)
                    } catch (_: Exception) {
                        null
                    } ?: continue
                    try {
                        if (child.isVisibleToUser) walk(child, depth + 1)
                    } catch (_: Exception) {
                    }
                }
            }
            walk(start, 0)
        }
        for (start in starts) {
            if (start == null) continue
            add(start)
            // Labelled children matter: icon/container buttons often expose their label on a
            // child Text/Image. Never trust only the model-supplied query string.
            addDescendants(start, 3)
            // Walk a couple of ancestors: the clickable row's label identifies the control.
            var parent = try {
                start.parent
            } catch (_: Exception) {
                null
            }
            var depth = 0
            while (parent != null && depth < 3) {
                add(parent)
                if (depth == 0) addDescendants(parent, 1)
                parent = try {
                    parent.parent
                } catch (_: Exception) {
                    null
                }
                depth++
            }
        }
        return labels.toList()
    }

    /** Resolves the real control tap_text(query) would hit, for the tool security gate. */
    internal fun resolveTextTarget(query: String, blockedApps: Set<String> = emptySet()): ResolvedTarget? {
        val wanted = query.trim()
        if (wanted.isEmpty()) return null
        val roots = allWindowRoots().map { it.second }.ifEmpty { listOfNotNull(topAppRoot()) }
        for (root in roots) {
            val target = findTextTargetInRoot(root, wanted) ?: continue
            val labels = collectTargetLabels(target.node, target.clickable)
            // A fuzzy match onto a risky control (e.g. "sen" -> "Send") is what gets blocked.
            // Risky words in neighbouring/ancestor text only raise a confirmation prompt.
            val matchedRisky = RiskyActions.isRisky(target.label)
            val exact = labels.any { PolicyRules.exactRiskyMatch(wanted, it) }
            val bounds = Rect()
            try {
                (target.node ?: target.clickable)?.getBoundsInScreen(bounds)
            } catch (_: Exception) {
            }
            val key = listOf(
                target.rootPackage, target.rootWindowId.toString(), bounds.flattenToString(),
                target.label, labels.joinToString("|")
            ).joinToString("~")
            return ResolvedTarget(
                packageName = target.rootPackage,
                labels = labels,
                matchedLabel = target.label,
                detail = "button \"${target.label.take(80)}\"",
                key = key,
                point = target.point,
                tapX = target.tapX,
                tapY = target.tapY,
                clickable = target.clickable,
                clickAreaFraction = target.clickAreaFraction,
                ambiguous = target.ambiguous,
                partialRisky = matchedRisky && !exact,
            )
        }
        return null
    }

    /** Resolves the real control under a normalized screen point, for the tool security gate. */
    internal fun resolvePointTarget(nx: Float, ny: Float, blockedApps: Set<String> = emptySet()): ResolvedTarget? {
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x)
        val y = Coordinates.toPx(ny, size.y)
        val root = topAppRoot() ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        if (truncated[0]) {
            // Tree too large to resolve reliably: keep labels empty so sensitive packages
            // fall back to confirmation instead of trusting an incomplete label set.
            return ResolvedTarget(
                packageName = pkg,
                labels = emptyList(),
                matchedLabel = "",
                detail = "screen position (${nx.toInt()}, ${ny.toInt()})",
                key = "$pkg~truncated~${nx.toInt()}~${ny.toInt()}",
                point = nx to ny,
                tapX = x,
                tapY = y,
                clickable = null,
                clickAreaFraction = 1f,
            )
        }
        var clickNode: AccessibilityNodeInfo? = null
        var clickArea = Long.MAX_VALUE
        var anyNode: AccessibilityNodeInfo? = null
        var anyArea = Long.MAX_VALUE
        val bounds = Rect()
        for (n in nodes) {
            if (!n.isVisibleToUser) continue
            bounds.setEmpty()
            try {
                n.getBoundsInScreen(bounds)
            } catch (_: Exception) {
                continue
            }
            if (bounds.width() <= 0 || bounds.height() <= 0 || !bounds.contains(x, y)) continue
            val area = bounds.width().toLong() * bounds.height()
            val clickable = if (n.isClickable) n else clickableAncestor(n)
            if (clickable != null && area < clickArea) {
                clickArea = area
                clickNode = n
            }
            if (area < anyArea) {
                anyArea = area
                anyNode = n
            }
        }
        val node = clickNode ?: anyNode
        val clickable = node?.let { if (it.isClickable) it else clickableAncestor(it) }
        val labels = collectTargetLabels(node, clickable)
        val targetBounds = Rect()
        try {
            (clickable ?: node)?.getBoundsInScreen(targetBounds)
        } catch (_: Exception) {
        }
        val key = listOf(
            pkg, targetBounds.flattenToString(), labels.joinToString("|")
        ).joinToString("~")
        return ResolvedTarget(
            packageName = pkg,
            labels = labels,
            matchedLabel = labels.firstOrNull().orEmpty(),
            detail = "screen position (${nx.toInt()}, ${ny.toInt()})",
            key = key,
            point = normalizedPoint(x, y),
            tapX = x,
            tapY = y,
            clickable = clickable,
            clickAreaFraction = if (bounds.width() > 0 && bounds.height() > 0) 1f else 1f,
        )
    }

    /** State of the focused text field for the gate (address bar vs search vs ordinary). */
    internal fun fieldState(): FieldState? {
        val field = focusedField() ?: return null
        val node = field.node
        val pkg = try {
            node.packageName?.toString()?.takeIf { it.isNotEmpty() } ?: field.packageName
        } catch (_: Exception) {
            field.packageName
        }
        val cls = node.className?.toString().orEmpty()
        val id = node.viewIdResourceName.orEmpty()
        val hint = try {
            node.hintText?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val desc = try {
            node.contentDescription?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val text = try {
            if (node.isPassword) "" else node.text?.toString().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val haystack = listOf(hint, desc, id, cls).joinToString(" ").replace('_', ' ').lowercase(Locale.ROOT)
        val browser = PrivacyRules.browserApp(pkg)
        val isAddressBar = browser && (
            id.contains("url_bar", true) || id.contains("omnibox", true) || id.contains("address", true) ||
                haystack.contains("search or type url") || haystack.contains("search or type a url") ||
                haystack.contains("type a url") || haystack.contains("enter url") ||
                haystack.contains("address bar") || haystack.contains("address and search")
            )
        val isSearchField = isAddressBar || haystack.contains("search") || cls.contains("SearchAutoComplete", true)
        val shown = hint.ifEmpty { desc }.ifEmpty { id.substringAfterLast('/') }.ifEmpty { cls.substringAfterLast('.') }
        return FieldState(pkg, shown, isAddressBar, isSearchField, text)
    }

    /**
     * Act on a control previously resolved and checked by the security gate, so the gate's
     * label/verdict and the tapped node are one and the same.
     */
    internal suspend fun tapResolved(target: ResolvedTarget): ActionResult {
        if (PrivacyRules.secretInput(target.matchedLabel)) return ActionResult(false, "Protected input")
        val clickable = target.clickable
        if (clickable != null && clickable.isClickable && target.clickAreaFraction <= 0.35f) {
            val clicked = try {
                clickNode(clickable)
            } catch (_: Exception) {
                false
            }
            if (clicked) {
                return ActionResult(
                    true,
                    "Tapped '${target.matchedLabel}' at (${target.tapX}, ${target.tapY})",
                    480L,
                    target.point
                )
            }
        }
        val ok = performGesture(PointerStroke(target.tapX.toFloat(), target.tapY.toFloat()))
        return if (ok) {
            ActionResult(
                true,
                "Tapped '${target.matchedLabel}' at (${target.tapX}, ${target.tapY})",
                480L,
                target.point
            )
        } else {
            ActionResult(false, "Tap gesture was cancelled", 150L)
        }
    }

    suspend fun tapText(query: String): ActionResult {
        val wanted = query.trim()
        if (wanted.isEmpty()) return ActionResult(false, "No text to tap", 200L)
        if (PrivacyRules.secretInput(wanted)) return ActionResult(false, "Protected input")
        val target = findTextTarget(wanted)
            ?: return ActionResult(false, "No visible element matched '$wanted'", 200L)
        if (target.label.lowercase().let { it == "send" || it.startsWith("send message") || it.startsWith("delete") } &&
            chatScreen()?.whatsapp == true) {
            return ActionResult(false, "Use the exact chat button label. No fuzzy matches.", 0L)
        }
        val clickable = target.clickable
        if (clickable != null && clickable.isClickable && target.clickAreaFraction <= 0.35f) {
            val clicked = try {
                clickNode(clickable)
            } catch (_: Exception) {
                false
            }
            if (clicked) {
                return ActionResult(
                    true,
                    "Tapped '${target.label}' at (${target.tapX}, ${target.tapY})",
                    480L,
                    target.point
                )
            }
        }
        val ok = performGesture(PointerStroke(target.tapX.toFloat(), target.tapY.toFloat()))
        return if (ok) {
            ActionResult(
                true,
                "Tapped '${target.label}' at (${target.tapX}, ${target.tapY})",
                480L,
                target.point
            )
        } else {
            ActionResult(false, "Tap gesture was cancelled", 150L)
        }
    }

    private fun findTextTarget(query: String): TextTarget? {
        val wanted = query.trim()
        if (wanted.isEmpty()) return null
        // Search the topmost window first (app, shade, quick settings, dialog), then other
        // visible windows (e.g. the app behind an open notification shade).
        val roots = allWindowRoots().map { it.second }.ifEmpty { listOfNotNull(topAppRoot()) }
        for (root in roots) {
            val target = findTextTargetInRoot(root, wanted)
            if (target != null) return target
        }
        return null
    }

    private fun findTextTargetInRoot(root: AccessibilityNodeInfo, wanted: String): TextTarget? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        // Never resolve/tap from an incomplete tree.
        if (truncated[0]) return null
        val screenArea = realSize().let { it.x.toLong() * it.y.toLong() }.coerceAtLeast(1L)

        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestLabel = ""
        var tied = false
        for (node in nodes) {
            if (!node.isVisibleToUser) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() <= 0 || bounds.height() <= 0) continue
            val labels = if (node.isPassword) {
                listOfNotNull(
                    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                    node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ).distinct()
            } else {
                listOfNotNull(
                    node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                    node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ).distinct()
            }
            // Prefer the nearest clickable node/item, and judge its size instead of the
            // label's size so adjacent compact controls (bottom nav icons, toolbars) win.
            val clickableNode = if (node.isClickable) node else clickableAncestor(node)
            val actionBounds = Rect()
            if (clickableNode != null) {
                clickableNode.getBoundsInScreen(actionBounds)
            }
            val sizedBounds = if (clickableNode != null && actionBounds.width() > 0 && actionBounds.height() > 0) {
                actionBounds
            } else {
                bounds
            }
            val areaFraction = (sizedBounds.width().toLong() * sizedBounds.height()) / screenArea.toFloat()
            val className = node.className?.toString().orEmpty()
            val toggleLike = node.isCheckable || className.contains("Switch", true) ||
                className.contains("CheckBox", true) || className.contains("ToggleButton", true)
            for (label in labels) {
                val base = matchScore(label, wanted)
                if (base <= 0) continue
                var score = base
                if (clickableNode != null) score += 200 else score -= 300
                // Prefer the control that labels itself over static text inside a clickable row.
                if (node.isClickable) score += 60
                // Quick-settings / settings switches label themselves via contentDescription
                // ("Bluetooth.") while their visible text is just On/Off; make sure the real
                // switch tile beats static label text and "Expand ... list" helper buttons.
                if (toggleLike && clickableNode != null) score += 320
                val lowerLabel = label.lowercase(Locale.ROOT)
                val lowerQuery = wanted.lowercase(Locale.ROOT)
                if ((lowerLabel.contains("expand") || lowerLabel.contains("settings list") ||
                        lowerLabel.contains("details pop")) &&
                    !lowerQuery.contains("expand") && !lowerQuery.contains("details")
                ) {
                    score -= 180
                }
                // Heavy penalty for large containers so small exact controls beat wrappers.
                score -= (areaFraction * 600).toInt().coerceAtMost(560)
                if (score > bestScore) {
                    bestScore = score
                    best = node
                    bestLabel = label
                    tied = false
                } else if (score == bestScore && best != null && best !== node && label != bestLabel) {
                    tied = true
                }
            }
        }
        val target = best ?: return null

        val clickable = if (target.isClickable) target else clickableAncestor(target)
        val targetBounds = Rect()
        target.getBoundsInScreen(targetBounds)
        val clickBounds = Rect()
        if (clickable != null) clickable.getBoundsInScreen(clickBounds)
        val clickAreaFraction = if (clickBounds.width() > 0 && clickBounds.height() > 0) {
            (clickBounds.width().toLong() * clickBounds.height()) / screenArea.toFloat()
        } else {
            1f
        }
        // Use the clickable item's own bounds unless it is a huge wrapper; in that case
        // fall back to the label's bounds so the center does not land on a neighbour.
        val tapBounds = if (clickable != null && clickBounds.width() > 0 && clickBounds.height() > 0 &&
            clickAreaFraction <= 0.35f
        ) clickBounds else targetBounds
        val tapX = tapBounds.centerX()
        val tapY = tapBounds.centerY()
        val point = normalizedPoint(tapX, tapY)
        val windowId = try {
            root.windowId
        } catch (_: Exception) {
            0
        }
        return TextTarget(
            bestLabel, clickable, tapX, tapY, point, clickAreaFraction,
            node = target,
            rootPackage = root.packageName?.toString().orEmpty(),
            rootWindowId = windowId,
            ambiguous = tied,
        )
    }

    private data class ToggleCandidate(
        val node: AccessibilityNodeInfo,
        val clickNode: AccessibilityNodeInfo,
        val label: String,
        val isOn: Boolean?,
        val score: Int,
        val bounds: Rect,
        val packageName: String = "",
    )

    /** Read-only snapshot of the switch set_toggle would act on, for the security gate. */
    internal fun inspectToggle(name: String): ToggleInfo? {
        val query = name.trim().trimEnd('.')
        if (query.isEmpty()) return null
        val candidate = findToggleCandidate(toggleQueryAliases(query)) ?: return null
        val bounds = Rect()
        try {
            candidate.clickNode.getBoundsInScreen(bounds)
        } catch (_: Exception) {
        }
        return ToggleInfo(
            packageName = candidate.packageName,
            label = candidate.label,
            isOn = candidate.isOn,
            key = "${candidate.packageName}~${bounds.flattenToString()}~${candidate.label}",
        )
    }

    /**
     * Reliably turn a quick-settings toggle (Bluetooth, Wi-Fi, flashlight, etc.) ON or OFF.
     * Opens quick settings if needed, finds the matching switch tile (never a nearby "Expand
     * ... list" helper or an unrelated settings row such as OTG), reads its real state, taps
     * it at most once only when a change is needed, and verifies the resulting state.
     */
    suspend fun setToggle(name: String, desiredOn: Boolean): ActionResult {
        val query = name.trim().trimEnd('.')
        if (query.isEmpty()) return ActionResult(false, "No toggle name provided", 200L)
        val aliases = toggleQueryAliases(query)
        var candidate = findToggleCandidate(aliases)
        if (candidate == null) {
            val opened = quickSettings()
            if (!opened.ok) {
                return ActionResult(false, "Could not open quick settings to find '$query'", 150L)
            }
            delay(550L)
            candidate = findToggleCandidate(aliases)
            if (candidate == null) {
                // Some phones open a compact shade first; pull it down once to reveal the tiles.
                swipeNormalized(500f, 350f, 500f, 900f, 250L)
                delay(500L)
                candidate = findToggleCandidate(aliases)
            }
        }
        if (candidate == null) {
            return ActionResult(
                false,
                "Could not find a '$query' toggle in quick settings. Do not tap unrelated tiles or settings such as OTG. Open quick settings and check visible_controls/get_ui_tree.",
                150L
            )
        }
        val current = candidate.isOn
        if (current == null) {
            return ActionResult(
                false,
                "Found '$query' in quick settings but could not read whether it is On or Off. Check the fresh screenshot and visible_controls before tapping it once.",
                150L
            )
        }
        if (current == desiredOn) {
            return ActionResult(
                true,
                "$query is already ${if (desiredOn) "On" else "Off"}; no tap was needed.",
                0L,
                null,
                false
            )
        }
        val bounds = candidate.bounds
        val clicked = try {
            clickNode(candidate.clickNode)
        } catch (_: Exception) {
            false
        }
        val tapped = clicked || performGesture(
            PointerStroke(bounds.exactCenterX(), bounds.exactCenterY())
        )
        if (!tapped) {
            return ActionResult(false, "Could not tap the '$query' toggle", 150L)
        }
        val point = normalizedPoint(bounds.centerX(), bounds.centerY())
        delay(500L)
        val verified = findToggleCandidate(aliases)?.isOn
        return when (verified) {
            desiredOn -> ActionResult(
                true,
                "$query turned ${if (verified) "On" else "Off"} and was verified.",
                350L,
                point
            )
            null -> ActionResult(
                true,
                "Tapped '$query' once (was ${if (current) "On" else "Off"}). Check the fresh screenshot to confirm the new state.",
                350L,
                point
            )
            else -> ActionResult(
                false,
                "Tapped '$query' once, but it now reads ${if (verified) "On" else "Off"}. Do not tap it again; check the fresh screenshot.",
                350L,
                point
            )
        }
    }

    private fun toggleQueryAliases(name: String): Set<String> {
        val q = normalize(name)
        val aliases = linkedSetOf(q)
        when (q) {
            "wifi", "wi", "internet", "wlan", "wifiinternet" ->
                aliases += listOf("wifi", "internet", "wlan")
            "torch" -> aliases += "flashlight"
            "flashlight" -> aliases += "torch"
            "dnd", "donotdisturb", "donotdisturbmode" ->
                aliases += listOf("dnd", "donotdisturb")
            "airplane", "airplanemode", "flightmode" ->
                aliases += listOf("airplane", "airplanemode", "flightmode")
            "autorotate", "autoorientation", "rotate" ->
                aliases += listOf("autorotate", "autoorientation")
            "mobiledata", "cellular", "celldata", "data" ->
                aliases += listOf("mobiledata", "cellular")
            "hotspot", "wifihotspot", "personaphotspot", "tethering" ->
                aliases += listOf("hotspot", "tethering")
            "bluetooth" -> aliases += "bluetooth"
        }
        aliases.remove("")
        return aliases
    }

    private fun toggleLabelScore(label: String, aliases: Set<String>): Int {
        if (label.isEmpty()) return 0
        var best = 0
        for (alias in aliases) {
            val score = when {
                label == alias -> 1000
                alias.length >= 4 && label.startsWith(alias) -> 800
                alias.length >= 5 && label.contains(alias) -> 600
                else -> 0
            }
            if (score > best) best = score
        }
        return best
    }

    private fun findToggleCandidate(aliases: Set<String>): ToggleCandidate? {
        val roots = allWindowRoots().map { it.second }.ifEmpty { listOfNotNull(topAppRoot()) }
        var best: ToggleCandidate? = null
        for (root in roots) {
            val rootPackage = root.packageName?.toString().orEmpty()
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            collectNodes(root, nodes, 0)
            for (node in nodes) {
                if (!node.isVisibleToUser || !node.isEnabled) continue
                val className = node.className?.toString().orEmpty()
                val switchLike = node.isCheckable || className.contains("Switch", true) ||
                    className.contains("CheckBox", true) || className.contains("ToggleButton", true)
                if (!switchLike) continue
                val clickNode = when {
                    node.isClickable -> node
                    else -> clickableAncestor(node)
                } ?: continue
                val bounds = Rect()
                clickNode.getBoundsInScreen(bounds)
                if (bounds.width() <= 0 || bounds.height() <= 0) continue
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val text = node.text?.toString()?.trim().orEmpty()
                val stateDesc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    node.stateDescription?.toString()?.trim().orEmpty()
                } else {
                    ""
                }
                val labels = listOf(
                    normalize(desc),
                    if (text.equals("on", true) || text.equals("off", true)) "" else normalize(text)
                ).filter { it.isNotEmpty() }
                var score = 0
                for (label in labels) {
                    val s = toggleLabelScore(label, aliases)
                    if (s > score) score = s
                }
                if (score == 0) continue
                val isOn = when {
                    node.isCheckable -> node.checkedOnDevice()
                    text.equals("on", true) || stateDesc.equals("on", true) -> true
                    text.equals("off", true) || stateDesc.equals("off", true) -> false
                    else -> null
                }
                val candidate = ToggleCandidate(
                    node,
                    clickNode,
                    desc.ifEmpty { text },
                    isOn,
                    score,
                    bounds,
                    rootPackage
                )
                if (best == null || candidate.score > best.score) best = candidate
            }
        }
        return best
    }

    private data class RecentsCard(
        val label: String,
        val bounds: Rect,
    )

    /** Label shown for your own Glidewish task in Recents. */
    private fun ownAppLabel(): String = try {
        val info = packageManager.getApplicationInfo(packageName, 0)
        packageManager.getApplicationLabel(info).toString().ifBlank { "Glidewish" }
    } catch (_: Exception) {
        "Glidewish"
    }

    private fun findRecentsCards(): List<RecentsCard> {
        val cards = mutableListOf<RecentsCard>()
        val screenHeight = realSize().y.coerceAtLeast(1)
        val screenWidth = realSize().x.coerceAtLeast(1)
        val roots = listOfNotNull(rootInActiveWindow)
        for (root in roots) {
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            collectNodes(root, nodes, 0)
            for (node in nodes) {
                if (!node.isVisibleToUser) continue
                val rid = try {
                    node.viewIdResourceName.orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (!rid.endsWith(":id/task_description") && !rid.endsWith(":id/task_view")) continue
                val subtree = mutableListOf<AccessibilityNodeInfo>()
                collectNodes(node, subtree, 1)
                val label = subtree.firstOrNull { child ->
                    val childId = try {
                        child.viewIdResourceName.orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    (childId.endsWith(":id/label") || childId.endsWith(":id/task_title")) && !child.text.isNullOrBlank()
                }?.text?.toString()?.trim().orEmpty()
                if (label.isEmpty()) continue
                // The card is the clickable container wrapping the task header + snapshot.
                var cardNode: AccessibilityNodeInfo? = node
                var parent = try {
                    node.parent
                } catch (_: Exception) {
                    null
                }
                var depth = 0
                while (parent != null && depth < 4) {
                    val pb = Rect()
                    parent.getBoundsInScreen(pb)
                    if (parent.isClickable && pb.width() > screenWidth * 0.4f && pb.width() < screenWidth * 0.98f &&
                        pb.height() > screenHeight * 0.25f
                    ) {
                        cardNode = parent
                        break
                    }
                    parent = try {
                        parent.parent
                    } catch (_: Exception) {
                        null
                    }
                    depth++
                }
                val bounds = Rect()
                cardNode?.getBoundsInScreen(bounds)
                if (bounds.width() <= 0 || bounds.height() <= 0) {
                    node.getBoundsInScreen(bounds)
                }
                if (bounds.width() <= 0 || bounds.height() <= 0) continue
                // In the horizontal Recents carousel only a small strip of a neighbouring
                // card is visible at the edges. Ignore those clipped slivers (they are not
                // actionable cards and their tiny bounds would look like "off-screen").
                val minCardWidth = screenWidth * 0.22f
                if (bounds.width() < minCardWidth) continue
                if (bounds.left < 0 && bounds.right < screenWidth * 0.22f) continue
                if (bounds.right > screenWidth && bounds.left > screenWidth * 0.78f) continue
                if (cards.none { it.label.equals(label, true) && it.bounds == bounds }) {
                    cards.add(RecentsCard(label, bounds))
                }
            }
        }
        return cards
    }

    /** True when the Recents / app-switcher overview is currently on screen. */
    fun isRecentsVisible(): Boolean {
        val roots = listOfNotNull(rootInActiveWindow)
        for (root in roots) {
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            collectNodes(root, nodes, 0)
            for (node in nodes) {
                val rid = try {
                    node.viewIdResourceName.orEmpty()
                } catch (_: Exception) {
                    ""
                }
                if (node.isVisibleToUser && (rid.endsWith(":id/overview_panel") ||
                    rid.endsWith(":id/task_description") || rid.endsWith(":id/task_view"))) return true
            }
        }
        return false
    }

    /** Wait for card positions to settle, including when the carousel is still snapping. */
    private suspend fun settledCards(): List<RecentsCard> {
        var last = findRecentsCards()
        repeat(6) {
            delay(110)
            val current = findRecentsCards()
            if (current.isNotEmpty() && current == last) return current
            last = current
        }
        return emptyList()
    }

    fun recentCardLabels(): List<String> = findRecentsCards().sortedBy { it.bounds.left }.map { it.label }

    fun appBeforeHome(): String? {
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (pkg == packageName || pkg == "com.android.systemui" || isRecentsVisible()) return null
        return runCatching {
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            if (home.resolveActivity(packageManager)?.packageName == pkg) return null
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString().trim().takeIf { it.isNotEmpty() && it != pkg }
        }.getOrNull()
    }

    internal fun recentAppName(proposal: String): String {
        if (!proposal.contains('.') || proposal.contains(' ')) return proposal
        return runCatching {
            @Suppress("DEPRECATION")
            val info = packageManager.getApplicationInfo(proposal, 0)
            packageManager.getApplicationLabel(info).toString().trim().ifBlank { proposal }
        }.getOrDefault(proposal)
    }

    suspend fun closeRecentTask(
        appName: String, request: String, last: LastHomeApp?, stillRequested: () -> Boolean
    ): ActionResult {
        val resolved = TaskSafety.resolve(request, appName, last, android.os.SystemClock.elapsedRealtime())
        if (resolved == null) {
            return ActionResult(false, "No explicit request to remove this app from Recents. For ordinary close use press_key HOME and leave the card intact.", 0L)
        }
        val own = ownAppLabel()
        val query = if (TaskSafety.selfAlias(resolved)) own else resolved
        fun stop(reason: String) = ActionResult(false, "$reason Do not swipe manually or close another card.", 0L)
        if (TaskSafety.key(query).isEmpty()) return stop("Specify an app.")
        if (TaskSafety.matches(own, query) && !TaskSafety.selfRequested(request)) {
            return stop("Glidewish was not explicitly requested.")
        }
        if (!isRecentsVisible()) {
            if (!performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)) return stop("Cannot open Recents.")
            delay(500)
        }
        var cards = settledCards()
        if (cards.isEmpty() && stillRequested()) {
            delay(250)
            cards = settledCards()
        }
        if (cards.isEmpty()) return stop("Recents has no readable card labels yet.")
        val size = realSize()
        fun target() = TaskSafety.index(cards.map { it.label }, query)?.let { cards[it] }
        fun visibleTarget() = cards.any { TaskSafety.matches(it.label, query) }
        fun signature() = cards.sortedBy { it.bounds.left }.map { it.label to it.bounds.centerX() / 20 }
        // Move one card at a time. Reversing must cover the return trip as well.
        val found = TaskSafety.scan(::visibleTarget, ::signature) { right ->
            if (!stillRequested() || !isRecentsVisible()) return@scan false
            val from = if (right) 320f else 680f
            if (!swipeNormalized(from, 550f, 1000f - from, 550f, 390L).ok) return@scan false
            delay(300)
            cards = settledCards()
            cards.isNotEmpty()
        }
        if (!found) return stop("Card not found in the scanned pages. Nothing closed.")
        val candidate = target() ?: return stop("No unique matching card found in the scanned pages. Nothing closed.")
        val center = candidate.bounds.exactCenterX() / size.x
        if (!stillRequested()) return stop("Request changed.")
        if (center !in 0.32f..0.68f) {
            val from = if (center < 0.5f) 300f else 700f
            if (!swipeNormalized(from, 550f, 1000f - from, 550f, 390L).ok) return stop("Could not center the card.")
            delay(350)
        }
        cards = settledCards()
        val card = target() ?: return stop("The requested card moved out of view.")
        val bounds = card.bounds
        val x = bounds.centerX()
        val y = bounds.top + (bounds.height() * 0.62f).toInt()
        if (card.label != candidate.label || bounds.width() < size.x * 0.4f || bounds.height() < size.y * 0.25f ||
            bounds.width() > size.x * 0.98f || x.toFloat() !in size.x * 0.32f..size.x * 0.68f ||
            y !in 1 until size.y || cards.any { it != card && it.bounds.contains(x, y) } ||
            !isRecentsVisible() || findRecentsCards() != cards || !stillRequested()) {
            return stop("Card position or identity uncertain.")
        }
        val ok = performGesture(PointerStroke(x.toFloat(), y.toFloat(), x.toFloat(), size.y * 0.08f, 320))
        if (!ok) return stop("Dismissal gesture failed.")
        delay(550)
        cards = settledCards()
        if (cards.isEmpty() || !isRecentsVisible()) return stop("Dismissal attempted. Recents unavailable for verification.")
        if (visibleTarget()) return stop("The requested card remains visible.")
        return ActionResult(true, "Dismissed '${card.label}' from Recents. Its card is no longer visible.", 150L)
    }

    private fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var parent = try {
            node.parent
        } catch (_: Exception) {
            null
        }
        var depth = 0
        while (parent != null && depth < 4) {
            if (parent.isClickable) return parent
            parent = try {
                parent.parent
            } catch (_: Exception) {
                null
            }
            depth++
        }
        return null
    }

    private fun normalizedPoint(x: Int, y: Int): Pair<Float, Float> {
        val size = realSize()
        val nx = (x * 1000f / size.x.coerceAtLeast(1)).coerceIn(0f, 1000f)
        val ny = (y * 1000f / size.y.coerceAtLeast(1)).coerceIn(0f, 1000f)
        return nx to ny
    }

    private data class FocusedField(
        val node: AccessibilityNodeInfo,
        val packageName: String,
    )

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean {
        val cls = node.className?.toString().orEmpty()
        return node.isEditable || cls.contains("EditText", true) ||
            cls.contains("AutoCompleteTextView", true) ||
            cls.contains("TextInputEditText", true) ||
            cls.contains("TextField", true)
    }

    /**
     * Find the focused text field across every visible window, not just the topmost one.
     * Some phones (e.g. vivo) expose an extra keyboard/helper window above the app while
     * typing; looking only at the top window then misses the app's focused EditText.
     */
    private fun focusedField(): FocusedField? {
        val roots = LinkedHashMap<Int, AccessibilityNodeInfo>()
        for ((_, root) in allWindowRoots()) {
            roots[System.identityHashCode(root)] = root
        }
        topAppRoot()?.let { roots.putIfAbsent(System.identityHashCode(it), it) }
        rootInActiveWindow?.let { roots.putIfAbsent(System.identityHashCode(it), it) }
        if (roots.isEmpty()) return null
        // First collect all focused nodes, preferring genuine editable fields over focused
        // containers (vivo Notes focuses its CustomScrollView wrapping the LinedEditText).
        var firstFocused: AccessibilityNodeInfo? = null
        for (root in roots.values) {
            val all = mutableListOf<AccessibilityNodeInfo>()
            collectNodes(root, all, 0)
            val pkg = root.packageName?.toString().orEmpty()
            val focus = try {
                root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            } catch (_: Exception) {
                null
            }
            if (focus != null) {
                if (isEditableNode(focus)) {
                    Log.i(TAG, "focusedField: findFocus pkg=$pkg class=${focus.className} editable=${focus.isEditable}")
                    return FocusedField(focus, pkg)
                }
                if (focus.isFocused && firstFocused == null) firstFocused = focus
            }
            val focusedEditable = all.firstOrNull { it.isFocused && isEditableNode(it) }
            if (focusedEditable != null) {
                Log.i(TAG, "focusedField: isFocused pkg=$pkg class=${focusedEditable.className} editable=${focusedEditable.isEditable}")
                return FocusedField(focusedEditable, pkg)
            }
            val focused = all.firstOrNull { it.isFocused }
            if (focused != null && firstFocused == null) firstFocused = focused
        }
        // Keyboard is visibly open: the app's real input field is the editable node on the
        // top app window, even when the accessibility focus flag sits on its scroll wrapper.
        if (imeWindow() != null) {
            val top = topAppRoot()
            val orderedRoots = listOfNotNull(top) + roots.values.filter { it !== top }
            for (root in orderedRoots) {
                val all = mutableListOf<AccessibilityNodeInfo>()
                collectNodes(root, all, 0)
                val editable = all.firstOrNull {
                    it.isVisibleToUser && it.isEnabled && isEditableNode(it)
                }
                if (editable != null) {
                    val pkg = root.packageName?.toString().orEmpty()
                    Log.i(TAG, "focusedField: ime editable pkg=$pkg class=${editable.className}")
                    return FocusedField(editable, pkg)
                }
            }
        }
        if (firstFocused != null) {
            val pkg = firstFocused.packageName?.toString().orEmpty()
            return FocusedField(firstFocused, pkg)
        }
        return null
    }

    private fun focusedInputNode(): AccessibilityNodeInfo? = focusedField()?.node

    fun typeText(text: String): ActionResult {
        if (PrivacyRules.secretInput(text)) return ActionResult(false, "Possible code or credential blocked")
        if (text.isEmpty()) return ActionResult(false, "No text to type", 200L)
        if (topAppRoot() == null && rootInActiveWindow == null) {
            return ActionResult(false, "Could not read the active window", 200L)
        }
        val field = focusedField()
        if (field == null) {
            Log.i(TAG, "type_text: no focused field. imeOpen=${imeWindow() != null} foreground=${foregroundSummary()}")
            return ActionResult(false, "No focused text field. Tap the text field first.", 200L)
        }
        val focused = field.node
        if (focused.privateField() || isSensitiveScreen()) return ActionResult(false, "Protected field")

        val arguments = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        val set = try {
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } catch (_: Exception) {
            false
        }
        Log.i(
            TAG,
            "type_text: pkg=${field.packageName} class=${focused.className} editable=${focused.isEditable} " +
                "focused=${focused.isFocused} setText=$set"
        )
        if (set) return ActionResult(true, "Entered text into the focused field", 400L)

        if (isSensitiveScreen() || focused.privateField()) return ActionResult(false, "Protected field")
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipSet = try {
            if (clipboard == null) false else {
                val clip = ClipData.newPlainText("Glidewish", text)
                if (Build.VERSION.SDK_INT >= 33) {
                    val extras = android.os.PersistableBundle()
                    extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                    clip.description.extras = extras
                }
                clipboard.setPrimaryClip(clip)
                true
            }
        } catch (_: Exception) {
            false
        }
        if (clipSet) {
            val pasted = try {
                !isSensitiveScreen() && !focused.privateField() && focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (_: Exception) {
                false
            }
            // Never leave typed text sitting on the shared clipboard.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboard?.clearPrimaryClip()
                } else {
                    clipboard?.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            } catch (_: Exception) {
            }
            Log.i(TAG, "type_text: paste=$pasted")
            if (pasted) return ActionResult(true, "Pasted text into the focused field", 400L)
        }
        return ActionResult(
            false,
            "Could not type into this field. The editor refused accessibility text input; try tapping the field again or use the on-screen keyboard.",
            150L
        )
    }

    fun clearText(): ActionResult {
        if (topAppRoot() == null && rootInActiveWindow == null) {
            return ActionResult(false, "Could not read the active window", 200L)
        }
        val focused = focusedInputNode()
            ?: return ActionResult(false, "No focused text field. Tap the text field first.", 150L)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        if (focused.privateField() || isSensitiveScreen()) return ActionResult(false, "Protected field")
        val cleared = try {
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } catch (_: Exception) {
            false
        }
        return if (cleared) ActionResult(true, "Cleared the focused text field", 400L)
        else ActionResult(false, "Could not clear this field. Try selecting the text and deleting it.", 150L)
    }

    suspend fun pressKey(key: String): ActionResult {
        return when (key.trim().uppercase(Locale.ROOT)) {
            "BACK" -> global(AccessibilityService.GLOBAL_ACTION_BACK, "Pressed Back")
            "HOME" -> global(AccessibilityService.GLOBAL_ACTION_HOME, "Pressed Home")
            "RECENTS" -> global(AccessibilityService.GLOBAL_ACTION_RECENTS, "Opened recent apps")
            "NOTIFICATIONS" -> global(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Opened notifications")
            "QUICK_SETTINGS" -> quickSettings()
            "DISMISS_SHADE" -> dismissShade()
            "POWER_MENU" -> global(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG, "Opened power menu")
            "SPLIT_SCREEN" -> splitScreen()
            "LOCK_SCREEN" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "Locked the screen")
            } else {
                ActionResult(false, "Locking the screen needs Android 9 or newer.", 150L)
            }
            "SCREENSHOT" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                global(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT, "Took a screenshot")
            } else {
                ActionResult(false, "Taking a screenshot needs Android 9 or newer.", 150L)
            }
            "MEDIA_PLAY_PAUSE" -> if (Build.VERSION.SDK_INT >= 36) {
                global(AccessibilityService.GLOBAL_ACTION_MEDIA_PLAY_PAUSE, "Toggled media play/pause")
            } else {
                ActionResult(false, "System media play/pause needs Android 16 or newer.", 150L)
            }
            "ENTER" -> pressEnter()
            else -> ActionResult(
                false,
                "Unknown key: $key. Use BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, DISMISS_SHADE, POWER_MENU, SPLIT_SCREEN, LOCK_SCREEN, SCREENSHOT, MEDIA_PLAY_PAUSE or ENTER.",
                200L
            )
        }
    }

    /** Adjust media volume (or mute/unmute it) and show the system volume panel. */
    fun adjustVolume(direction: String, steps: Int): ActionResult {
        val audio = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return ActionResult(false, "Audio service is unavailable", 150L)
        val n = steps.coerceIn(1, 10)
        return try {
            when (direction.trim().uppercase(Locale.ROOT)) {
                "UP" -> {
                    repeat(n) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    }
                    ActionResult(true, "Increased media volume to ${mediaVolumePercent(audio)}%", 350L)
                }
                "DOWN" -> {
                    repeat(n) {
                        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    }
                    ActionResult(true, "Lowered media volume to ${mediaVolumePercent(audio)}%", 350L)
                }
                "MUTE" -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                    ActionResult(true, "Muted media", 350L)
                }
                "UNMUTE" -> {
                    audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                    ActionResult(true, "Unmuted media (volume ${mediaVolumePercent(audio)}%)", 350L)
                }
                else -> ActionResult(false, "Unknown volume direction: $direction. Use UP, DOWN, MUTE or UNMUTE.", 150L)
            }
        } catch (_: Exception) {
            ActionResult(false, "Could not adjust the volume", 150L)
        }
    }

    private fun mediaVolumePercent(audio: AudioManager): Int {
        return try {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val level = audio.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
            (level * 100f / max).toInt()
        } catch (_: Exception) {
            0
        }
    }

    private suspend fun quickSettings(): ActionResult {
        val ok = try {
            performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
        } catch (_: Exception) {
            false
        }
        if (ok) return ActionResult(true, "Opened quick settings", 500L)
        // Fallback for phones that refuse the global action: swipe down from the top edge.
        val swipe = swipeNormalized(500f, 8f, 500f, 640f, 280L)
        return if (swipe.ok) ActionResult(true, "Swiped down from the top edge to open the notification shade", 520L)
        else swipe
    }

    private fun dismissShade(): ActionResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val ok = try {
                performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
            } catch (_: Exception) {
                false
            }
            if (ok) return ActionResult(true, "Closed the notification shade / quick settings", 420L)
        }
        return global(AccessibilityService.GLOBAL_ACTION_BACK, "Pressed Back to close the shade")
    }

    private fun splitScreen(): ActionResult {
        val ok = try {
            performGlobalAction(AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        } catch (_: Exception) {
            false
        }
        return if (ok) ActionResult(true, "Toggled split screen", 650L)
        else ActionResult(
            false,
            "Split screen is not available on this screen right now. Open the app from Recents and use its split-screen menu instead.",
            150L
        )
    }

    private fun global(action: Int, successMessage: String): ActionResult {
        val ok = try {
            performGlobalAction(action)
        } catch (_: Exception) {
            false
        }
        return if (ok) ActionResult(true, successMessage, 450L)
        else ActionResult(false, "System refused the action \"$successMessage\".", 150L)
    }

    internal fun chatScreen(): ChatScreen? {
        val root = rootInActiveWindow ?: return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 0)
        return ChatScreen(root, nodes)
    }

    private fun pressEnter(): ActionResult {
        if (chatScreen()?.canEnter != true) return ActionResult(false,
            "Enter blocked. Inspect the composer and use tap_text on the visible Send button after confirmation.", 0L)
        val root = rootInActiveWindow
            ?: return ActionResult(false, "Could not read the active window", 200L)
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: return ActionResult(false, "No focused text field for Enter", 200L)
        val ok = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
        return if (ok) ActionResult(true, "Pressed Enter", 480L)
        else ActionResult(false, "Could not press Enter on this field. Tap the search or submit button instead.", 150L)
    }

    fun openApp(app: String): ActionResult {
        val query = app.trim().trimEnd('.')
        if (query.isEmpty()) return ActionResult(false, "No app name provided", 200L)
        val pm = packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, android.content.pm.PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }
        data class Candidate(val label: String, val packageName: String, val activityName: String)

        val seen = mutableSetOf<String>()
        val candidates = activities.mapNotNull { resolve ->
            val packageName = resolve.activityInfo?.packageName ?: return@mapNotNull null
            val activityName = resolve.activityInfo?.name ?: return@mapNotNull null
            val key = "$packageName/$activityName"
            if (!seen.add(key)) return@mapNotNull null
            val label = try {
                resolve.loadLabel(pm)?.toString() ?: packageName
            } catch (_: Exception) {
                packageName
            }
            Candidate(label, packageName, activityName)
        }
        val normalizedQuery = normalize(query)
        val exactMatches = candidates.filter {
            normalize(it.label) == normalizedQuery ||
                normalize(it.packageName) == normalizedQuery ||
                normalize(it.packageName.substringAfterLast('.')) == normalizedQuery
        }
        val fuzzyMatches = candidates.filter {
            normalize(it.label).startsWith(normalizedQuery) ||
                normalize(it.label).contains(normalizedQuery) ||
                normalize(it.packageName).contains(normalizedQuery)
        }
        val match = when {
            exactMatches.size == 1 -> exactMatches[0]
            exactMatches.size > 1 -> return ActionResult(
                false,
                "Several apps match \"$app\": ${exactMatches.take(4).joinToString(", ") { it.label }}. Ask which one.",
                150L
            )
            fuzzyMatches.map { it.packageName }.distinct().size > 1 -> return ActionResult(
                false,
                "Several apps match \"$app\": ${fuzzyMatches.take(4).joinToString(", ") { it.label }}. Ask which one before opening.",
                150L
            )
            fuzzyMatches.isNotEmpty() -> fuzzyMatches[0]
            else -> return ActionResult(false, "App not found: $app", 200L)
        }
        val blocked = AppSettings.blockedApps(this)

        return try {
            if (PrivacyRules.protectedApp(match.packageName, blocked) || PrivacyRules.protectedApp(match.label, blocked))
                return ActionResult(false, "Protected app")
            val launch = pm.getLaunchIntentForPackage(match.packageName)
                ?: Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(match.packageName, match.activityName)
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(launch)
            ActionResult(true, "Opened ${match.label}", 900L)
        } catch (_: Exception) {
            ActionResult(false, "Could not open ${match.label}", 150L)
        }
    }

    fun openUrl(url: String): ActionResult {
        val trimmed = url.trim()
        val uri = try {
            trimmed.toUri()
        } catch (_: Exception) {
            return ActionResult(false, "Invalid URL", 200L)
        }
        if (PrivacyRules.protectedApp(uri.host.orEmpty())) return ActionResult(false, "Protected site")
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") {
            return ActionResult(false, "Only http and https URLs are allowed", 200L)
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            ActionResult(true, "Opened $trimmed", 900L)
        } catch (_: Exception) {
            ActionResult(false, "No browser could open that URL", 150L)
        }
    }

    fun labelAtNormalized(nx: Float, ny: Float): String? {
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x)
        val y = Coordinates.toPx(ny, size.y)
        val root = topAppRoot() ?: return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 0)
        var bestLabel: String? = null
        var bestArea = Long.MAX_VALUE
        for (node in nodes) {
            if (!node.isVisibleToUser || node.isPassword) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() <= 0 || bounds.height() <= 0 || !bounds.contains(x, y)) continue
            val label = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: continue
            if (!node.isClickable && !hasClickableAncestor(node)) continue
            val area = bounds.width().toLong() * bounds.height()
            if (area < bestArea) {
                bestArea = area
                bestLabel = label
            }
        }
        return bestLabel
    }

    internal fun privacy(): ScreenPrivacy {
        val hidden = ScreenPrivacy(blocked = true)
        return try {
            val masks = mutableListOf<Rect>()
            val owners = mutableListOf<Pair<Int, String>>()
            val browsing = AppSettings.allowPrivateBrowsing(this)
            val blockedApps = AppSettings.blockedApps(this)
            val allWindows = try {
                windows
            } catch (_: Exception) {
                emptyList()
            }
            var sawOwn = false
            for (window in allWindows) {
                val type = try {
                    window.type
                } catch (_: Exception) {
                    -1
                }
                val windowBounds = Rect()
                try {
                    window.getBoundsInScreen(windowBounds)
                } catch (_: Exception) {
                }
                if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    // Keyboard suggestions may contain copied codes and personal text.
                    if (!windowBounds.isEmpty) masks.add(windowBounds)
                    continue
                }
                val active = try {
                    window.isActive || window.isFocused
                } catch (_: Exception) {
                    false
                }
                var root = try {
                    window.root
                } catch (_: Exception) {
                    null
                }
                if (root == null && active) {
                    // Window transitions can momentarily yield a null root. Try the active
                    // root once more before failing closed.
                    root = try {
                        rootInActiveWindow
                    } catch (_: Exception) {
                        null
                    }
                }
                if (root == null) {
                    // Inactive system windows (wallpaper, status bar helpers, hidden panes)
                    // often have no readable root. Only the active app window must be
                    // readable; otherwise fail closed.
                    if (active && !windowBounds.isEmpty) return hidden
                    continue
                }
                val pkg = try {
                    root.packageName?.toString()
                } catch (_: Exception) {
                    null
                }
                if (pkg.isNullOrEmpty()) {
                    if (active && !windowBounds.isEmpty) return hidden
                    continue
                }
                if (pkg == packageName) {
                    sawOwn = true
                    if (type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                }
                val id = try {
                    root.windowId
                } catch (_: Exception) {
                    try {
                        window.id
                    } catch (_: Exception) {
                        0
                    }
                }
                owners.add(id to pkg)
                if (pkg != packageName && !inspectRoot(root, browsing, masks, blockedApps)) return hidden
            }
            if (owners.isEmpty() && !sawOwn) hidden else ScreenPrivacy(false, masks, owners)
        } catch (_: Exception) {
            hidden
        }
    }

    fun isSensitiveScreen() = privacy().blocked

    fun foregroundSummary(): String {
        val root = topAppRoot() ?: return ""
        val pkg = root.packageName?.toString().orEmpty()
        if (pkg.isEmpty()) return ""
        val label = try {
            val pm = packageManager
            @Suppress("DEPRECATION")
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            null
        }
        return if (label.isNullOrBlank() || label == pkg) pkg else "$label ($pkg)"
    }

    /**
     * Visible windows in z-order (topmost first), skipping the keyboard and Glidewish's
     * own overlays. Includes the notification shade / quick settings and app windows.
     */
    private fun allWindowRoots(): List<Pair<String, AccessibilityNodeInfo>> {
        val result = mutableListOf<Pair<String, AccessibilityNodeInfo>>()
        try {
            for (window in windows) {
                if (window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue
                val root = try {
                    window.root
                } catch (_: Exception) {
                    null
                } ?: continue
                val pkg = root.packageName?.toString().orEmpty()
                if (pkg == packageName) continue
                val title = try {
                    if (window.type == AccessibilityWindowInfo.TYPE_SYSTEM) "" else window.title?.toString()?.trim().orEmpty()
                } catch (_: Exception) {
                    ""
                }
                val label = when {
                    window.isActive || window.isFocused -> "top / active"
                    title.isNotEmpty() -> title
                    window.type == AccessibilityWindowInfo.TYPE_SYSTEM -> "system window (e.g. notification shade / quick settings)"
                    else -> "other window"
                }
                result.add(label to root)
                if (result.size >= 4) break
            }
        } catch (_: Exception) {
        }
        if (result.isEmpty()) {
            rootInActiveWindow?.let { result.add("active" to it) }
        }
        return result
    }

    private fun nodeMasked(node: AccessibilityNodeInfo, masks: List<Rect>): Boolean {
        if (masks.isEmpty()) return false
        val bounds = Rect()
        try {
            node.getBoundsInScreen(bounds)
        } catch (_: Exception) {
            return false
        }
        if (bounds.width() <= 0 || bounds.height() <= 0) return false
        return masks.any { Rect.intersects(bounds, it) }
    }

    fun dumpUiTree(): String {
        val privacy = privacy()
        if (privacy.blocked) return "(protected)"
        val roots = allWindowRoots()
        if (roots.isEmpty()) return "(no active window)"
        val builder = StringBuilder()
        val foreground = foregroundSummary()
        if (foreground.isNotEmpty()) builder.append("Foreground: ").append(foreground).append('\n')
        if (imeWindow() != null) {
            builder.append("Keyboard: open (the app's formatting toolbar sits just above it).\n")
        }
        val size = realSize()
        val sw = size.x.coerceAtLeast(1)
        val sh = size.y.coerceAtLeast(1)
        builder.append("Coordinates below are normalized 0..1000 for tap/long_press/swipe; the keyboard and toolbar above it are included. [scrollable] marks scroll containers; read the page and the notification shade/system window when both are listed.\n")
        val seen = HashSet<String>()
        for ((windowLabel, root) in roots) {
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            val truncated = BooleanArray(1)
            collectNodes(root, nodes, 0, truncated)
            // Fail closed: a partial tree could omit a sensitive node.
            if (truncated[0]) return "(protected)"
            var headerWritten = roots.size == 1
            for (node in nodes) {
                if (!node.isVisibleToUser) continue
                if (nodeMasked(node, privacy.masks)) continue
                val text = node.text?.toString()?.trim().orEmpty()
                val description = node.contentDescription?.toString()?.trim().orEmpty()
                val className = node.className?.toString().orEmpty()
                val toggleLike = node.isCheckable || className.contains("Switch", true) ||
                    className.contains("CheckBox", true) || className.contains("ToggleButton", true)
                val label = if (node.isPassword) {
                    "[password field]"
                } else when {
                    toggleLike && description.isNotEmpty() && text.isNotEmpty() && text != description ->
                        "$description | $text"
                    text.isNotEmpty() && description.isNotEmpty() && text != description -> "$text | $description"
                    text.isNotEmpty() -> text
                    description.isNotEmpty() -> description
                    else -> ""
                }
                val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    node.stateDescription?.toString()?.trim().orEmpty()
                } else {
                    ""
                }
                val flags = mutableListOf<String>()
                if (node.isEditable) flags.add("editable")
                if (node.isClickable) flags.add("clickable")
                if (node.isLongClickable) flags.add("long-clickable")
                if (node.isScrollable) flags.add("scrollable")
                if (node.isFocused) flags.add("focused")
                if (node.checkedOnDevice()) flags.add("checked")
                if (node.isSelected) flags.add("selected")
                val interactive = node.isLongClickable || node.isClickable || node.isEditable || node.isScrollable || hasClickableAncestor(node)
                if (label.isBlank() && flags.isEmpty() && state.isEmpty() && !node.isClickable && !node.isScrollable) continue
                val role = node.className?.toString()?.substringAfterLast('.') ?: "Node"
                var coords = ""
                if (interactive || label.isNotBlank()) {
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        val cx = (bounds.centerX() * 1000f / sw).toInt().coerceIn(0, 1000)
                        val cy = (bounds.centerY() * 1000f / sh).toInt().coerceIn(0, 1000)
                        coords = "@($cx,$cy)"
                    }
                }
                val dedupeKey = "$role|${flags.joinToString(",")}|${label.take(160)}|$coords"
                if (!seen.add(dedupeKey)) continue
                if (!headerWritten) {
                    builder.append("— window: ").append(windowLabel).append(" —\n")
                    headerWritten = true
                }
                builder.append(role)
                if (flags.isNotEmpty()) builder.append('[').append(flags.joinToString(",")).append(']')
                if (label.isNotBlank()) builder.append(": ").append(label.take(160))
                if (state.isNotBlank()) builder.append(" [state: ").append(state.take(40)).append(']')
                if (coords.isNotEmpty()) builder.append(' ').append(coords)
                if (node.isEnabled.not()) builder.append(" (disabled)")
                builder.append('\n')
                if (builder.length > 6500) break
            }
            if (builder.length > 6500) break
        }
        return if (builder.isBlank()) "(no readable UI elements)" else builder.toString().trim()
    }

    /**
     * Concise list of visible tap targets for automatic screen feedback after each action.
     * Keeps both a control's descriptive label (contentDescription) and its short visible
     * text/state, so quick-settings tiles read like "Bluetooth., Off" instead of just "Off".
     */
    fun controlsSummary(maxChars: Int = 1200): String {
        val root = topAppRoot() ?: return ""
        val privacy = privacy()
        if (privacy.blocked) return ""
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        if (truncated[0]) return ""
        val labels = LinkedHashSet<String>()
        // First pass: switches and toggle tiles (most important on quick settings / settings).
        // Give each one a single readable "Name = On/Off" entry, e.g. "Bluetooth. = Off".
        for (node in nodes) {
            if (!node.isVisibleToUser) continue
            if (nodeMasked(node, privacy.masks)) continue
            val className = node.className?.toString().orEmpty()
            val toggleLike = node.isCheckable || className.contains("Switch", true) ||
                className.contains("CheckBox", true) || className.contains("ToggleButton", true)
            if (!toggleLike) continue
            if (!node.isClickable && !hasClickableAncestor(node)) continue
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val text = node.text?.toString()?.trim().orEmpty()
            val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.stateDescription?.toString()?.trim().orEmpty()
            } else {
                ""
            }
            val name = when {
                desc.isNotEmpty() && text.isNotEmpty() && !text.equals("on", true) &&
                    !text.equals("off", true) && !desc.contains(text, ignoreCase = true) -> "$desc / $text"
                desc.isNotEmpty() -> desc
                text.isNotEmpty() && !text.equals("on", true) && !text.equals("off", true) -> text
                else -> ""
            }
            val on = when {
                node.isCheckable -> node.checkedOnDevice()
                text.equals("on", true) || state.equals("on", true) -> true
                text.equals("off", true) || state.equals("off", true) -> false
                else -> null
            }
            val cleanName = name.replace(Regex("\\s+"), " ").take(64)
            val entry = when {
                cleanName.isNotEmpty() && on != null -> "$cleanName = ${if (on) "On" else "Off"}"
                cleanName.isNotEmpty() -> cleanName
                on != null -> if (on) "Toggle = On" else "Toggle = Off"
                else -> ""
            }
            if (entry.isNotEmpty()) labels.add(entry)
            if (labels.size >= 24) break
        }
        // Second pass: ordinary clickable/editable controls and their visible labels.
        outer@ for (node in nodes) {
            if (!node.isVisibleToUser) continue
            if (nodeMasked(node, privacy.masks)) continue
            val className = node.className?.toString().orEmpty()
            val editable = node.isEditable || className.contains("EditText", true)
            val clickable = node.isClickable || hasClickableAncestor(node)
            if (!clickable && !editable) continue
            val toggleLike = node.isCheckable || className.contains("Switch", true) ||
                className.contains("CheckBox", true) || className.contains("ToggleButton", true)
            if (toggleLike && (node.isClickable || hasClickableAncestor(node))) continue
            val pieces = mutableListOf<String>()
            if (node.isPassword) {
                pieces.add("[password field]")
            } else {
                val desc = node.contentDescription?.toString()?.trim().orEmpty()
                val text = node.text?.toString()?.trim().orEmpty()
                val hint = node.hintText?.toString()?.trim().orEmpty()
                if (desc.isNotEmpty()) pieces.add(desc)
                if (text.isNotEmpty() && !desc.equals(text, ignoreCase = true) &&
                    !desc.contains(text, ignoreCase = true)
                ) {
                    pieces.add(text)
                }
                if (hint.isNotEmpty() && pieces.none { it.contains(hint, ignoreCase = true) }) {
                    pieces.add(hint)
                }
                val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    node.stateDescription?.toString()?.trim().orEmpty()
                } else {
                    ""
                }
                if (state.isNotEmpty() && pieces.none { it.contains(state, ignoreCase = true) }) {
                    pieces.add(state)
                }
                if (pieces.isEmpty() && editable) pieces.add("[text field]")
            }
            for (piece in pieces) {
                val clean = piece.replace(Regex("\\s+"), " ").take(64)
                if (clean.isNotEmpty()) labels.add(clean)
                if (labels.size >= 60) break@outer
            }
        }
        if (labels.isEmpty()) return ""
        val joined = labels.joinToString(", ")
        return if (joined.length <= maxChars) joined else joined.take(maxChars).trimEnd() + "…"
    }

    /** Stable-ish fingerprint of what is visible, including windows and keyboard state. */
    fun screenSignature(): String {
        val root = topAppRoot() ?: return "no-root"
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 0)
        val builder = StringBuilder(root.packageName?.toString().orEmpty())
        try {
            // Window stack (types/packages of other windows) makes opening the shade,
            // quick settings, a dialog or split screen count as a visible screen change.
            val windowInfo = windows
                .filter { it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                .mapNotNull { window ->
                    val pkg = try {
                        window.root?.packageName?.toString().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    if (pkg == packageName) null else "${window.type}:$pkg"
                }
                .joinToString(",")
            builder.append("|windows=").append(windowInfo)
        } catch (_: Exception) {
        }
        var count = 0
        for (node in nodes) {
            if (!node.isVisibleToUser || count >= 120) continue
            val text = if (node.isPassword) "[pw]" else node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.stateDescription?.toString()?.trim().orEmpty()
            } else {
                ""
            }
            if (text.isEmpty() && desc.isEmpty() && state.isEmpty() && !node.isSelected && !node.checkedOnDevice()) continue
            val rect = Rect().also(node::getBoundsInScreen)
            builder.append(rect.flattenToString())
            builder.append('|').append(text.take(60)).append('~').append(desc.take(60))
                .append('~').append(state.take(40))
                .append(if (node.checkedOnDevice()) "*" else "").append(if (node.isSelected) "^" else "")
            count++
        }
        builder.append("|ime=").append(imeWindow() != null)
        return builder.toString()
    }

    /** Height in pixels of the on-screen keyboard, or 0 when it is closed. */
    fun imeTopInsetPx(): Int {
        return try {
            val ime = imeWindow() ?: return 0
            val bounds = Rect()
            ime.getBoundsInScreen(bounds)
            val screenHeight = realSize().y
            (screenHeight - bounds.top).coerceIn(0, screenHeight)
        } catch (_: Exception) {
            0
        }
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int,
        truncated: BooleanArray? = null,
    ) {
        if (node == null) return
        if (depth > MAX_TREE_DEPTH || out.size >= MAX_TREE_NODES) {
            truncated?.set(0, true)
            return
        }
        if (node.privateField() || node.privateCard()) return
        out.add(node)
        val count = try {
            node.childCount
        } catch (_: Exception) {
            0
        }
        for (i in 0 until count) {
            if (out.size >= MAX_TREE_NODES) {
                truncated?.set(0, true)
                return
            }
            val child = try {
                node.getChild(i)
            } catch (_: Exception) {
                null
            }
            if (child != null) collectNodes(child, out, depth + 1, truncated)
        }
    }

    private fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var parent = try {
            node.parent
        } catch (_: Exception) {
            null
        }
        var depth = 0
        while (parent != null && depth < 4) {
            if (parent.isClickable) return true
            parent = try {
                parent.parent
            } catch (_: Exception) {
                null
            }
            depth++
        }
        return false
    }

    private fun normalize(value: String): String =
        value.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")

    private fun matchScore(label: String, query: String): Int {
        val l = label.lowercase(Locale.ROOT).trim()
        val q = query.lowercase(Locale.ROOT).trim()
        if (l.isEmpty() || q.isEmpty()) return 0
        val normalizedL = normalize(l)
        val normalizedQ = normalize(q)
        return when {
            l == q -> 1000
            normalizedL == normalizedQ -> 950
            l.startsWith(q) -> 750 - minOf(200, l.length - q.length)
            l.contains(q) -> 550 - minOf(200, l.length - q.length)
            normalizedQ.length >= 3 && normalizedL.contains(normalizedQ) -> 500
            q.split(Regex("\\s+")).all { it.length >= 2 && l.contains(it) } -> 350
            else -> 0
        }
    }

    companion object {
        private const val TAG = "GlidewishService"
        private const val MAX_TREE_NODES = 1500
        private const val MAX_TREE_DEPTH = 60
        @Volatile
        var instance: GlidewishAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
                ?: return false
            val enabled = try {
                manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            } catch (_: Exception) {
                emptyList()
            }
            if (enabled.any { info ->
                    val id = info.id ?: ""
                    id.contains(context.packageName) && id.contains("GlidewishAccessibilityService")
                }
            ) return true
            return try {
                val secure = android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ) ?: return false
                secure.split(':').any { entry ->
                    entry.contains(context.packageName) && entry.contains("GlidewishAccessibilityService")
                }
            } catch (_: Exception) {
                false
            }
        }
    }
}
