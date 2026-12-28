package com.glidewish.app.access

import com.glidewish.app.overlay.Area
import com.glidewish.app.overlay.CaptionScene
import com.glidewish.app.agent.PrivacyRules
import com.glidewish.app.settings.AppSettings
import androidx.core.net.toUri
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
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
import com.glidewish.app.agent.OutcomeChecks
import com.glidewish.app.agent.ChatChecks
import com.glidewish.app.util.Coordinates
import com.glidewish.app.agent.PolicyRules
import com.glidewish.app.agent.PlayStoreSearch
import com.glidewish.app.agent.RiskyActions
import com.glidewish.app.agent.PermissionChoice
import com.glidewish.app.agent.RuntimePermission
import com.glidewish.app.overlay.MarkKind
import com.glidewish.app.overlay.ScreenMark
import com.glidewish.app.overlay.ScreenMarks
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
    val ambiguous: Boolean = false,
    val partialRisky: Boolean = false,
    /** True when the resolved control is compact enough to activate with ACTION_CLICK. */
    val useClickAction: Boolean = false,
    val windowId: Int? = clickable?.windowId,
    /** Coarse label-match confidence (0..100) used for diagnostics and ambiguity decisions. */
    val confidence: Int = 0,
)

internal data class ToggleInfo(
    val packageName: String,
    val label: String,
    val isOn: Boolean?,
    val key: String,
)

internal data class FieldState(
    val node: AccessibilityNodeInfo,
    val packageName: String,
    val hint: String,
    val isAddressBar: Boolean,
    val isSearchField: Boolean,
    val fieldText: String = "",
)

class GlidewishAccessibilityService : AccessibilityService() {

    private val controlSelection = ControlSelection()

    private val pointer = lazy { PointerOverlay(this) }
    fun pointerShowing() = pointer.isInitialized() && pointer.value.showing
    private val marks = lazy { ScreenMarks(this) }
    private var markWindow: Int? = null
    private var markOwner: String? = null
    fun marksShowing() = marks.isInitialized() && marks.value.showing
    fun clearMarks() {
        if (marks.isInitialized()) marks.value.clear()
        markWindow = null
        markOwner = null
    }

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

    internal suspend fun holdChatMessage(node: AccessibilityNodeInfo): Boolean {
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || !node.isLongClickable ||
            node.privateField() || node.windowId != rootInActiveWindow?.windowId) return false
        if (node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK }) {
            return clickNode(node, hold = true)
        }
        // Some custom rows support touch long-press without advertising an accessibility action.
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds.isEmpty || rootAt(bounds.centerX(), bounds.centerY())?.windowId != node.windowId) return false
        return performGesture(PointerStroke(bounds.exactCenterX(), bounds.exactCenterY(), duration = 650L))
    }

    internal suspend fun swipeSignalReply(text: String, order: String, row: AccessibilityNodeInfo): Boolean {
        if (chatScreen()?.signalMessage(text, order)?.second != row || !row.refresh() ||
            !row.isVisibleToUser || row.windowId != rootInActiveWindow?.windowId) return false
        val bounds = Rect().also(row::getBoundsInScreen)
        val density = resources.displayMetrics.density
        val edge = (24 * density).toInt()
        val distance = (104 * density).toInt()
        val screen = realSize()
        if (bounds.isEmpty || !bounds.intersect(edge, 0, screen.x - edge, screen.y) ||
            bounds.width() <= distance) return false
        val direction = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1 else 1
        val start = bounds.centerX() - direction * distance / 2
        val end = start + direction * distance
        val y = bounds.centerY()
        if (rootAt(start, y)?.windowId != row.windowId || rootAt(end, y)?.windowId != row.windowId) return false
        return performGesture(PointerStroke(start.toFloat(), y.toFloat(), end.toFloat(), y.toFloat(), duration = 240L))
    }

    /** Pick exactly one input method. Never follow a rejected or uncertain click with another tap. */
    internal suspend fun activateButton(node: AccessibilityNodeInfo, label: String): Boolean {
        val refreshed = node.refresh()
        val rootId = rootInActiveWindow?.windowId ?: topAppRoot()?.windowId
        if (!refreshed || !node.isVisibleToUser || !node.isEnabled || !node.isClickable ||
            node.privateField() || rootId != node.windowId) return false
        if (node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) return clickNode(node)
        val target = resolveTextTarget(label)
        if (target == null || target.ambiguous || target.partialRisky || target.clickable != node ||
            !ChatChecks.sameButton(label, target.matchedLabel) ||
            rootAt(target.tapX, target.tapY)?.windowId != node.windowId ||
            privacy().blocks(target.tapX.toFloat(), target.tapY.toFloat())) return false
        return performGesture(PointerStroke(target.tapX.toFloat(), target.tapY.toFloat()))
    }

    /** A contextual chat action can be touchable while rejecting ACTION_CLICK. */
    internal suspend fun activateDeleteControl(node: AccessibilityNodeInfo, label: String): Boolean {
        val current = chatScreen()?.takeIf { it.whatsapp && it.window == node.windowId } ?: return false
        if (current.button(label) != node || !node.refresh() || !node.isVisibleToUser ||
            !node.isEnabled || !node.isClickable || node.privateField()) return false
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds.isEmpty) return false
        val x = bounds.centerX()
        val y = bounds.centerY()
        if (rootAt(x, y)?.windowId != node.windowId || privacy().blocks(x.toFloat(), y.toFloat())) return false
        val point = normalizedPoint(x, y)
        val hit = resolvePointTarget(point.first, point.second, adjust = false)
        // Choose the input method before sending anything. Never issue a second tap.
        if (hit?.clickable == node && !hit.ambiguous) {
            return performGesture(PointerStroke(x.toFloat(), y.toFloat()))
        }
        return node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK } && clickNode(node)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!marksShowing()) return
        if (event?.eventType in setOf(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
                AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED)) {
            val active = rootInActiveWindow
            val movedWindow = active?.windowId != markWindow
            val movedApp = active != null && markOwner != null &&
                active.packageName?.toString() != markOwner
            if (event?.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED ||
                movedWindow || movedApp || privacy().blocked) clearMarks()
        }
    }

    override fun onInterrupt() {
        clearPointer()
        clearMarks()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clearPointer()
        clearMarks()
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearPointer()
        clearMarks()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun realSize(): Point {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Match ScreenCapture, which sizes the virtual display from maximumWindowMetrics.
            val bounds = wm.maximumWindowMetrics.bounds
            Point(bounds.width(), bounds.height())
        } else {
            val point = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(point)
            point
        }
    }

    private suspend fun performGesture(vararg strokes: PointerStroke): Boolean {
        val guard = privacy()
        if (guard.blocked || strokes.any { stroke ->
                guard.blocks(stroke.fromX, stroke.fromY) || guard.blocks(stroke.toX, stroke.toY)
            }) return false
        val builder = GestureDescription.Builder()
        for (s in strokes) {
            val path = Path().apply {
                moveTo(s.fromX, s.fromY)
                if (s.moving) lineTo(s.toX, s.toY)
            }
            builder.addStroke(GestureDescription.StrokeDescription(path, s.start, s.duration))
        }
        return dispatchPath(builder.build(), strokes.toList())
    }

    private suspend fun dispatchPath(gesture: GestureDescription, preview: List<PointerStroke> = emptyList()): Boolean =
        suspendCancellableCoroutine { continuation ->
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
            if (dispatched && preview.isNotEmpty()) indicate(preview)
            if (!dispatched && continuation.isActive) continuation.resume(false)
        }

    fun pointAt(nx: Float, ny: Float): ActionResult {
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x).toFloat()
        val y = Coordinates.toPx(ny, size.y).toFloat()
        if (privacy().blocks(x, y) || rootAt(x.toInt(), y.toInt()) == null)
            return ActionResult(false, "That position is covered or private.", 0L)
        indicate(listOf(PointerStroke(x, y, duration = 1700)))
        return if (pointerShowing()) ActionResult(true, "Highlight shown. No tap dispatched.", 0L)
            else ActionResult(false, "Pointer unavailable or disabled. Explain the location verbally.", 0L)
    }

    internal fun annotate(kind: MarkKind, start: ScreenPosition, end: ScreenPosition, note: String): ActionResult {
        val size = realSize()
        val from = start.pixels(size.x, size.y) ?: return ActionResult(false, "Invalid mark coordinates.", 0L)
        val to = end.pixels(size.x, size.y) ?: return ActionResult(false, "Invalid mark coordinates.", 0L)
        val root = rootAt(from.x, from.y) ?: return ActionResult(false, "The mark needs a visible window.", 0L)
        val guard = privacy()
        val mark = ScreenMark(kind, from, to, note)
        val density = resources.displayMetrics.density
        val margin = (16 * density).toInt().coerceAtLeast(1)
        val footprint = Rect(minOf(from.x, to.x) - margin, minOf(from.y, to.y) - margin,
            maxOf(from.x, to.x) + margin, maxOf(from.y, to.y) + margin)
        val noteHeight = (36 * density).toInt()
        val noteGap = (12 * density).toInt()
        val noteAnchor = mark.noteAnchor(noteGap)
        val noteY = noteAnchor.y.coerceIn(0, (size.y - noteHeight).coerceAtLeast(0))
        val noteCovered = note.isNotBlank() && guard.intersects(Rect(0, noteY, size.x, noteY + noteHeight))
        if (guard.blocked || guard.intersects(footprint) || noteCovered || root.windowId != rootAt(to.x, to.y)?.windowId ||
            root.windowId != rootInActiveWindow?.windowId ||
            kind == MarkKind.NOTE && note.isBlank() || PrivacyRules.secretInput(note) ||
            kind != MarkKind.NOTE && from == to || kind == MarkKind.CIRCLE && (from.x == to.x || from.y == to.y)) {
            return ActionResult(false, "Choose a visible, unmasked area of the active window for the mark.", 0L)
        }
        markWindow = root.windowId
        markOwner = root.packageName?.toString()
        return if (marks.value.show(mark))
            ActionResult(true, "Mark displayed on the screen. No input dispatched.", 0L, expectScreenChange = false, verified = true)
        else ActionResult(false, "Could not display the mark.", 0L)
    }

    internal fun markControl(
        id: String, kind: MarkKind, origin: ScreenPosition?, note: String,
    ): ActionResult {
        val target = resolveIndexedControl(id)
            ?: return ActionResult(false, "The marked control changed. Read the current controls.", 0L)
        val size = realSize()
        val screen = Box(0, 0, size.x, size.y)
        val bounds = target.clickable?.let(::nodeBox)?.intersect(screen)
            ?: return ActionResult(false, "The control has no visible bounds.", 0L)
        fun at(x: Int, y: Int) = normalizedPoint(x, y).let { ScreenPosition(it.first, it.second) }
        fun visibleAt(x: Int, y: Int) = x in 0 until size.x && y in 0 until size.y &&
            rootAt(x, y)?.windowId == target.windowId
        val left = at(bounds.left, bounds.top)
        val right = at(bounds.right - 1, bounds.bottom - 1)
        val center = at(target.tapX, target.tapY)
        val density = resources.displayMetrics.density
        val pad = (52 * density).toInt().coerceAtLeast(24)
        return when (kind) {
            MarkKind.CIRCLE -> annotate(kind, left, right, note)
            MarkKind.UNDERLINE -> annotate(kind, at(bounds.left, bounds.bottom - 1), right, note)
            MarkKind.ARROW -> {
                // Default to a visible approach from outside the control so the arrowhead
                // does not hide under the target's own bounds.
                val approach = sequenceOf(
                    bounds.centerX to bounds.top - pad,
                    bounds.left - pad to bounds.centerY,
                    bounds.right + pad to bounds.centerY,
                    bounds.centerX to bounds.bottom + pad,
                ).firstOrNull { (x, y) -> visibleAt(x, y) }
                val start = origin ?: approach?.let { (x, y) -> at(x, y) }
                    ?: at(bounds.centerX, bounds.top)
                annotate(kind, start, center, note)
            }
            MarkKind.NOTE -> {
                val noteGap = (36 * density).toInt().coerceAtLeast(12)
                val anchor = sequenceOf(
                    bounds.left to bounds.top - noteGap,
                    bounds.left to bounds.bottom + noteGap / 4,
                    bounds.left to bounds.top,
                ).firstOrNull { (x, y) -> visibleAt(x, y) }
                val start = origin ?: anchor?.let { (x, y) -> at(x, y) } ?: left
                annotate(kind, start, start, note)
            }
        }
    }

    private data class DrawingSurface(val identity: ControlIdentity, val obstacles: List<Box>)

    private fun drawingSurface(): DrawingSurface? {
        val root = rootInActiveWindow ?: return null
        val owner = root.packageName?.toString().orEmpty()
        val guard = privacy()
        if (guard.blocked || owner.isEmpty() || owner == packageName || owner in RuntimePermission.controllers) return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        if (truncated[0]) return null
        val size = realSize()
        val screen = Box(0, 0, size.x, size.y)
        val canvas = nodes.filter { node ->
            val role = node.className?.toString()?.substringAfterLast('.').orEmpty().lowercase(Locale.ROOT)
            val id = node.viewIdResourceName.orEmpty().substringAfterLast('/')
            val label = node.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT)
            !node.isEditable && !node.isPassword && node.isEnabled && node.isVisibleToUser &&
                (label in drawLabels || id in drawIds || role in drawRoles)
        }.singleOrNull() ?: return null
        val area = nodeBox(canvas)?.intersect(screen) ?: return null
        if (area.width < 48 || area.height < 48 || rootAt(area.centerX, area.centerY)?.windowId != root.windowId) return null
        val parents = ancestors(canvas)
        val controls = nodes.filter { it != canvas && it !in parents && it.isVisibleToUser &&
            (it.isClickable || it.isLongClickable || it.isEditable || it.privateField()) }.mapNotNull(::nodeBox)
        val ownWindow = windows.firstOrNull { it.id == root.windowId }
        val overlays = if (ownWindow == null) emptyList() else windows.filter {
            it.layer > ownWindow.layer && it.root?.packageName?.toString() != packageName
        }.map { window -> Rect().also(window::getBoundsInScreen).let { Box(it.left, it.top, it.right, it.bottom) } }
        val masks = guard.masks.map { Box(it.left, it.top, it.right, it.bottom) }
        return DrawingSurface(ControlIdentity(owner, root.windowId, canvas.hashCode(), canvas.className.toString(),
            canvas.viewIdResourceName.orEmpty(), canvas.contentDescription?.toString().orEmpty(), area), controls + masks + overlays)
    }

    internal suspend fun drawOnCanvas(positions: List<List<ScreenPosition>>): ActionResult {
        val size = realSize()
        val strokes = positions.map { stroke ->
            stroke.map { it.pixels(size.x, size.y) ?: return ActionResult(false, "Invalid stroke coordinates.", 0L) }
        }
        val observed = drawingSurface()
            ?: return ActionResult(false, "No unique accessible drawing canvas is visible. Open a blank canvas and inspect the screen.", 0L)
        fun DrawingSurface.fits(stroke: List<ScreenPoint>) = StrokePlan.fits(stroke, identity.bounds, obstacles)
        if (strokes.any { !observed.fits(it) })
            return ActionResult(false, "A stroke leaves the drawing canvas or crosses another control.", 0L)
        var drawn = 0
        for (stroke in strokes) {
            val now = drawingSurface()
            if (now == null || now.identity != observed.identity || !now.fits(stroke) || realSize() != size) {
                return ActionResult(false, "Canvas changed after $drawn stroke(s). Inspect the result.", 0L, uncertain = drawn > 0)
            }
            val start = stroke.first()
            val path = Path().apply {
                moveTo(start.x.toFloat(), start.y.toFloat())
                for (point in stroke.drop(1)) lineTo(point.x.toFloat(), point.y.toFloat())
            }
            val duration = StrokePlan.durationMs(stroke, resources.displayMetrics.density)
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, duration)).build()
            if (!dispatchPath(gesture)) return ActionResult(false, "Stroke interrupted after $drawn completed. Inspect the canvas.", 0L, uncertain = true)
            drawn++
        }
        return ActionResult(true, "Dispatched $drawn stroke(s). Check the new canvas image before reporting the drawing.", 260L)
    }

    private val drawLabels = setOf("drawing canvas", "whiteboard canvas", "drawing surface", "sketch canvas", "canvas")
    private val drawIds = setOf("drawing_canvas", "whiteboard_canvas", "sketch_canvas", "drawing_surface")
    private val drawRoles = setOf("drawingview", "whiteboardview", "sketchview", "canvasview")

    internal data class PermissionDialog(
        val owner: String,
        val windowId: Int,
        val message: String,
        val choices: Map<PermissionChoice, ControlIdentity>,
    )

    private fun runtimePermissionRoot(): AccessibilityNodeInfo? {
        fun trusted(node: AccessibilityNodeInfo) = node.packageName?.toString() in RuntimePermission.controllers
        return rootInActiveWindow?.takeIf(::trusted)
            ?: windows.asSequence().filter { it.isActive || it.isFocused }
                .mapNotNull { it.root }.firstOrNull(::trusted)
    }

    internal fun permissionPromptActive(): Boolean {
        val root = runtimePermissionRoot() ?: return false
        val pkg = root.packageName?.toString() ?: return false
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 0)
        val markers = PermissionChoice.entries.map { it.id } + "permission_message"
        return nodes.any { node ->
            node.isVisibleToUser && markers.any { RuntimePermission.matchesResource(pkg, node.viewIdResourceName, it) }
        }
    }

    internal fun permissionDialog(): PermissionDialog? {
        val root = runtimePermissionRoot() ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (pkg !in RuntimePermission.controllers || privacy().blocked) return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        if (truncated[0]) return null
        val message = nodes.singleOrNull { it.isVisibleToUser &&
            RuntimePermission.matchesResource(pkg, it.viewIdResourceName, "permission_message") }?.text?.toString()?.trim()
        if (message.isNullOrBlank() || PrivacyRules.secretInput(message)) return null
        val buttons = PermissionChoice.entries.mapNotNull { choice ->
            val node = nodes.singleOrNull { RuntimePermission.matchesResource(pkg, it.viewIdResourceName, choice.id) &&
                it.isVisibleToUser && it.isEnabled && it.isClickable } ?: return@mapNotNull null
            val bounds = nodeBox(node) ?: return@mapNotNull null
            if (rootAt(bounds.centerX, bounds.centerY)?.windowId != root.windowId) return@mapNotNull null
            choice to ControlIdentity(pkg, root.windowId, node.hashCode(), node.className.toString(),
                node.viewIdResourceName.orEmpty(), node.text?.toString().orEmpty(), bounds)
        }.toMap()
        if (PermissionChoice.DENY !in buttons || buttons.size < 2) return null
        return PermissionDialog(pkg, root.windowId, message, buttons)
    }

    internal suspend fun choosePermission(observed: PermissionDialog, choice: PermissionChoice): ActionResult {
        val identity = observed.choices[choice] ?: return ActionResult(false, "That option is unavailable.", 0L)
        if (permissionDialog() != observed) return ActionResult(false, "Permission dialog changed. Read it again.", 0L)
        val root = runtimePermissionRoot()?.takeIf { it.windowId == observed.windowId }
            ?: return ActionResult(false, "Permission dialog closed.", 0L)
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 0)
        val button = nodes.singleOrNull { it.hashCode() == identity.source && it.viewIdResourceName == identity.resourceId }
            ?: return ActionResult(false, "Permission option changed.", 0L)
        val x = identity.bounds.centerX
        val y = identity.bounds.centerY
        val target = ResolvedTarget(identity.owner, listOf(identity.label), identity.label, "Android permission option",
            "permission:${identity.window}:${identity.resourceId}", normalizedPoint(x, y), x, y, button,
            useClickAction = true)
        val result = tapResolved(target)
        if (!result.ok) return result
        var changed = 0
        repeat(8) {
            delay(100)
            changed = if (rootInActiveWindow != null && permissionDialog() != observed && !privacy().blocked) changed + 1 else 0
            if (changed >= 2) return ActionResult(true, "Selected the requested option and verified that the Android dialog advanced.",
                0L, result.point, verified = true)
        }
        return ActionResult(false, "Android did not confirm that this dialog advanced. Inspect it before doing anything else.",
            0L, uncertain = true)
    }

    internal suspend fun longPressResolved(target: ResolvedTarget, durationMs: Long): ActionResult {
        val x = target.tapX
        val y = target.tapY
        if (target.ambiguous) return ActionResult(false, "Ambiguous long press. Inspect controls.")
        val ok = performGesture(PointerStroke(x.toFloat(), y.toFloat(), duration = durationMs.coerceIn(300L, 2000L)))
        return if (ok) ActionResult(true, "Long-pressed ($x, $y)", 420L, target.point)
        else ActionResult(false, "Long-press gesture was cancelled", 150L)
    }

    internal suspend fun doubleTapResolved(target: ResolvedTarget): ActionResult {
        if (target.ambiguous) return ActionResult(false, "Ambiguous double tap. Inspect controls.")
        val x = target.tapX.toFloat()
        val y = target.tapY.toFloat()
        val ok = performGesture(PointerStroke(x, y, duration = 50), PointerStroke(x, y, duration = 50, start = 150))
        return if (ok) ActionResult(true, "Double-tapped ($x, $y)", 480L, target.point)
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
        if (PolicyRules.swipeIsTap((x2 - x1).toFloat(), (y2 - y1).toFloat())) {
            return ActionResult(false, "Swipe too short to distinguish from a tap. Inspect and use tap or tap_text.")
        }
        val ok = performGesture(PointerStroke(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(),
            durationMs.coerceIn(100L, 2000L)))
        return if (ok) ActionResult(true, "Swiped ($x1,$y1) to ($x2,$y2)", 450L)
        else ActionResult(false, "Swipe gesture was cancelled", 150L)
    }

    /** Scroll one step in [direction] where direction is the finger swipe direction. */
    suspend fun scrollDirection(direction: String): ActionResult {
        val dir = direction.trim().uppercase(Locale.ROOT)
        if (dir !in setOf("UP", "DOWN", "LEFT", "RIGHT")) {
            return ActionResult(false, "Unknown scroll direction: $direction. Use UP, DOWN, LEFT or RIGHT.", 150L)
        }
        val size = realSize()
        val screen = Box(0, 0, size.x, size.y)
        val imeTop = (size.y - imeTopInsetPx()).coerceAtLeast(0)
        val boxes = scrollableNodes(dir == "LEFT" || dir == "RIGHT").mapNotNull { nodeBox(it)?.intersect(screen.copy(bottom = imeTop)) }
        if (imeTop == 0) return ActionResult(false, "No room to scroll above the keyboard.")
        val container = UiGeometry.pickScrollContainer(boxes, dir, screen)
        val segment = UiGeometry.scrollSegment(
            direction = dir,
            screen = screen,
            container = container,
            imeTop = imeTop,
            density = resources.displayMetrics.density,
        ) ?: return ActionResult(false, "Could not find a safe area to scroll", 150L)
        val ok = performGesture(PointerStroke(
            segment.x1.toFloat(), segment.y1.toFloat(),
            segment.x2.toFloat(), segment.y2.toFloat(),
            segment.durationMs,
        ))
        return if (ok) ActionResult(true, "Swiped $dir", 420L) else ActionResult(false, "Swipe gesture was cancelled", 150L)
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

    private fun ancestors(node: AccessibilityNodeInfo?): Set<AccessibilityNodeInfo> =
        generateSequence(node?.parent) { it.parent }.take(60).toSet()

    private fun nodeBox(node: AccessibilityNodeInfo): Box? {
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds.isEmpty) return null
        return Box(bounds.left, bounds.top, bounds.right, bounds.bottom)
    }

    private fun identity(node: AccessibilityNodeInfo, label: String, bounds: Box) = ControlIdentity(
        node.packageName?.toString().orEmpty(), node.windowId, node.hashCode(),
        node.className?.toString().orEmpty(), node.viewIdResourceName.orEmpty(), label, bounds,
    )

    private data class IndexedNode(
        val node: AccessibilityNodeInfo, val identity: ControlIdentity, val labels: List<String>,
    )

    private fun indexedNodes(
        root: AccessibilityNodeInfo,
        privacy: ScreenPrivacy,
    ): List<IndexedNode> {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        if (truncated[0]) return emptyList()
        val children = HashMap<AccessibilityNodeInfo, MutableList<String>>()
        fun labels(node: AccessibilityNodeInfo) = listOfNotNull(node.contentDescription, node.text)
            .map { it.toString().trim() }.filter { it.isNotEmpty() }.distinct()
        for (node in nodes) {
            if (node.isClickable || !node.isVisibleToUser || node.isEditable || node.privateField() ||
                nodeMasked(node, privacy.masks)) continue
            val words = labels(node)
            if (words.isNotEmpty()) clickableAncestor(node)?.let { children.getOrPut(it) { mutableListOf() }.addAll(words) }
        }
        return nodes.mapNotNull { node ->
            if (!node.isVisibleToUser || !node.isEnabled || !node.isClickable || node.isEditable ||
                node.privateField() || nodeMasked(node, privacy.masks)) return@mapNotNull null
            val bounds = nodeBox(node) ?: return@mapNotNull null
            val words = (labels(node) + children[node].orEmpty()).distinct()
            if (words.any(PrivacyRules::secretInput)) return@mapNotNull null
            val label = words.joinToString(" | ")
            IndexedNode(node, identity(node, label, bounds), words)
        }
    }

    internal fun indexedControls(): String {
        val policy = privacy()
        if (policy.blocked) {
            controlSelection.clear()
            return ""
        }
        val size = realSize()
        val screen = Box(0, 0, size.x, size.y)
        val available = allWindowRoots().asSequence().flatMap { (_, root) -> indexedNodes(root, policy).asSequence() }
            .filter { row ->
                val bounds = row.identity.bounds.intersect(screen) ?: return@filter false
                rootAt(bounds.centerX, bounds.centerY)?.windowId == row.identity.window
            }.take(72).map { it.identity }.toList()
        return controlSelection.publish(available).joinToString("\n") { (id, item) ->
            val bounds = item.bounds.intersect(screen) ?: item.bounds
            val (left, top) = normalizedPoint(bounds.left, bounds.top)
            val (right, bottom) = normalizedPoint(bounds.right - 1, bounds.bottom - 1)
            "$id ${item.label.take(100).ifBlank { item.className.substringAfterLast('.') }} " +
                "[${left.toInt()},${top.toInt()}..${right.toInt()},${bottom.toInt()}]"
        }
    }

    internal fun resolveIndexedControl(id: String): ResolvedTarget? {
        val expected = controlSelection.lookup(id) ?: return null
        val policy = privacy()
        if (policy.blocked) return null
        val root = allWindowRoots().firstOrNull {
            it.second.windowId == expected.window && it.second.packageName?.toString() == expected.owner
        }?.second ?: return null
        val nodes = indexedNodes(root, policy)
        val match = nodes.singleOrNull { it.identity == expected } ?: return null
        val size = realSize()
        val screen = Box(0, 0, size.x, size.y)
        val parents = ancestors(match.node)
        val obstacles = nodes.filter { it.node != match.node && it.node !in parents }.map { it.identity.bounds }
        val (x, y) = UiGeometry.tapPoint(expected.bounds, screen, obstacles = obstacles) ?: return null
        if (rootAt(x, y)?.windowId != expected.window || policy.blocks(x.toFloat(), y.toFloat())) return null
        val label = match.labels.firstOrNull().orEmpty()
        return ResolvedTarget(expected.owner, match.labels, label, "observed control", id,
            normalizedPoint(x, y), x, y, match.node, useClickAction = true, windowId = expected.window)
    }

    internal fun invalidateControls() = controlSelection.clear()

    /** Only the actionable node and its own label contribute to the local risk floor. */
    internal fun riskLabels(target: ResolvedTarget?): List<String> {
        val node = target?.clickable ?: return emptyList()
        val labels = linkedSetOf<String>()
        fun read(current: AccessibilityNodeInfo, depth: Int) {
            if (!current.isVisibleToUser || current.isEditable || current.isScrollable || depth > 2) return
            listOfNotNull(current.text, current.contentDescription).map(CharSequence::toString)
                .filter { it.isNotBlank() && it.length <= 100 }.forEach(labels::add)
            for (index in 0 until minOf(current.childCount, 8)) {
                val child = current.getChild(index) ?: continue
                if (!child.isClickable && !child.isLongClickable) read(child, depth + 1)
            }
        }
        read(node, 0)
        node.viewIdResourceName?.takeIf { it.startsWith("${target.packageName}:id/") }
            ?.substringAfterLast('/')?.let(labels::add)
        return labels.toList()
    }

    internal fun actionControlKey(target: ResolvedTarget): String {
        val node = target.clickable
        return listOf(target.packageName, target.windowId, node?.viewIdResourceName,
            node?.let(::nodeBox) ?: (target.tapX to target.tapY), node?.className).joinToString("/")
    }

    internal fun actionScene(): String? {
        val root = rootInActiveWindow ?: topAppRoot() ?: return null
        return "${root.packageName}/${root.windowId}"
    }

    /** A modal must be visible in the active window and expose real dialog structure. */
    internal fun dialogKey(owner: String, targetWindow: Int? = null): String? {
        val root = rootInActiveWindow ?: return null
        if (root.packageName?.toString() != owner || (targetWindow != null && root.windowId != targetWindow)) return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        if (truncated[0]) return null
        val activeModal = nodes.any { node ->
            if (!node.isVisibleToUser) return@any false
            val id = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
            node.className.toString().endsWith("Dialog") ||
                id in setOf("alertTitle", "buttonPanel", "parentPanel", "bottom_sheet", "design_bottom_sheet") ||
                id.startsWith("dialog_") || id.endsWith("_dialog")
        }
        val separateWindow = windows.any { it.id != root.windowId &&
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == owner }
        if (!activeModal && !separateWindow) return null
        return "${root.windowId}/${screenSignature()}"
    }

    private fun scrollableNodes(horizontal: Boolean): List<AccessibilityNodeInfo> {
        val root = rootInActiveWindow ?: topAppRoot() ?: return emptyList()
        if (root.packageName?.toString() == packageName) return emptyList()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, nodes, 0)
        val candidates = nodes.filter { it.isVisibleToUser && it.isEnabled && it.isScrollable }
        val horizontalIds = setOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id)
        val verticalIds = setOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id,
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id)
        val wanted = if (horizontal) horizontalIds else verticalIds
        val other = if (horizontal) verticalIds else horizontalIds
        // Prefer the axis Android advertises. Older/custom views expose only forward/back.
        val explicit = candidates.filter { node -> node.actionList.any { it.id in wanted } }
        return explicit.ifEmpty { candidates.filter { node -> node.actionList.none { it.id in other } } }
    }

    fun hasScrollableContainer(horizontal: Boolean): Boolean = scrollableNodes(horizontal).isNotEmpty()

    /**
     * Scroll a scrollable container through accessibility (no touch gesture, so it never
     * triggers pull-to-refresh or overscroll). Returns false if nothing could be scrolled.
     */
    fun accessibilityScroll(forward: Boolean, horizontal: Boolean): Boolean {
        val size = realSize()
        val screen = Box(0, 0, size.x, size.y)
        val viewport = screen.copy(bottom = size.y - imeTopInsetPx())
        val candidates = scrollableNodes(horizontal).mapNotNull { node ->
            nodeBox(node)?.intersect(viewport)?.let { it to node }
        }
        val box = UiGeometry.pickScrollContainer(candidates.map { it.first },
            if (horizontal) "LEFT" else "UP", screen) ?: return false
        val node = candidates.first { it.first == box }.second
        val directional = when {
            horizontal && forward -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
            horizontal -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT
            forward -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
            else -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
        }
        val action = when {
            node.actionList.any { it.id == directional.id } -> directional.id
            forward -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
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
        val node: AccessibilityNodeInfo? = null,
        val rootPackage: String = "",
        val rootWindowId: Int = 0,
        val ambiguous: Boolean = false,
        val useClick: Boolean = false,
        val confidence: Int = 0,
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
    private fun collectTargetLabels(vararg starts: AccessibilityNodeInfo?, keypadKey: Boolean = false): List<String> {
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
                // A keypad grid groups independent buttons. Don't attribute a sibling's
                // Delete label to a digit. Keep the key's subtree and ancestor labels.
                if (depth == 0 && !keypadKey) addDescendants(parent, 1)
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
        val windowBoxes = HashMap<Int, Box>()
        try {
            for (w in windows) {
                val rect = Rect().also(w::getBoundsInScreen)
                if (rect.width() > 0 && rect.height() > 0) {
                    windowBoxes[w.id] = Box(rect.left, rect.top, rect.right, rect.bottom)
                }
            }
        } catch (_: Exception) {
        }
        val covering = mutableListOf<Box>()
        for (root in roots) {
            val target = findTextTargetInRoot(root, wanted)
            if (target == null) {
                val rootWindowId = try {
                    root.windowId
                } catch (_: Exception) {
                    -1
                }
                // Use the overlay window's actual bounds, not its root node's (often
                // full-screen) bounds, so status-bar/system windows do not hide app text.
                (windowBoxes[rootWindowId] ?: nodeBox(root))?.let(covering::add)
                continue
            }
            if (covering.any { it.contains(target.tapX, target.tapY) }) return null
            val id = target.clickable?.viewIdResourceName
            val independent = id != null && target.clickable == target.node &&
                (id.substringAfterLast('/').startsWith("digit_") || id.endsWith("/clr")) &&
                keypad()?.buttons?.values?.any { it.first == id } == true
            val labels = collectTargetLabels(target.node, target.clickable, keypadKey = independent)
            // A fuzzy match onto a risky control (e.g. "sen" -> "Send") is what gets blocked.
            // Risky words in neighbouring/ancestor text only raise a confirmation prompt.
            val matchedRisky = RiskyActions.isRisky(target.label)
            val exact = labels.any { PolicyRules.exactRiskyMatch(wanted, it) } ||
                (isWhatsApp(root) && ChatChecks.sameButton(wanted, target.label))
            val bounds = Rect()
            try {
                (target.node ?: target.clickable)?.getBoundsInScreen(bounds)
            } catch (_: Exception) {
            }
            val key = listOf(
                target.rootPackage, target.rootWindowId.toString(), bounds.flattenToString(),
                target.label, labels.joinToString("|"), target.clickable?.viewIdResourceName.orEmpty(),
                target.clickable?.let(::nodeBox).toString(), target.point.toString(), target.ambiguous.toString()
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
                ambiguous = target.ambiguous,
                partialRisky = matchedRisky && !exact,
                useClickAction = target.useClick,
                windowId = target.rootWindowId,
                confidence = target.confidence,
            )
        }
        return null
    }

    /** Bars outside the touch point must not substitute for the app beneath them. */
    private fun rootAt(x: Int, y: Int): AccessibilityNodeInfo? {
        val ordered = windows
        if (ordered.isEmpty()) return rootInActiveWindow?.takeIf { nodeBox(it)?.contains(x, y) == true }
        for (window in ordered) {
            val bounds = Rect().also(window::getBoundsInScreen)
            if (!bounds.contains(x, y)) continue
            val root = window.root ?: return null
            if (root.packageName?.toString() == packageName) continue
            return root
        }
        return null
    }

    /** Resolves the real control under a normalized screen point, for the tool security gate. */
    internal fun resolvePointTarget(
        nx: Float, ny: Float, blockedApps: Set<String> = emptySet(), adjust: Boolean = true
    ): ResolvedTarget? {
        if (nx !in 0f..1000f || ny !in 0f..1000f) return null
        val size = realSize()
        val x = Coordinates.toPx(nx, size.x)
        val y = Coordinates.toPx(ny, size.y)
        val root = rootAt(x, y) ?: return null
        val pkg = root.packageName?.toString().orEmpty()
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        // A truncated tree still resolves what was collected; unresolved areas fall back to
        // the raw point instead of blocking taps on large feeds or web pages.
        val screen = Box(0, 0, size.x, size.y)
        val visible = nodes.filter { it.isVisibleToUser }.mapNotNull { node ->
            nodeBox(node)?.intersect(screen)?.let { node to it }
        }
        val controls = visible.filter { it.first.isClickable || it.first.isLongClickable }
        val hits = controls.filter { it.second.contains(x, y) }.sortedBy { it.second.area }
        val under = visible.filter { it.second.contains(x, y) }.minByOrNull { it.second.area }?.first
        val tolerance = 6f * resources.displayMetrics.density
        // Never snap away from an existing control or an editable/labelled surface.
        val allowNear = adjust && hits.isEmpty() && under?.isEditable != true &&
            under?.text.isNullOrBlank() && under?.contentDescription.isNullOrBlank()
        val nearby = if (allowNear) controls.filter { (n, box) ->
            n.isClickable && n.isEnabled && UiGeometry.isCompactControl(box, screen) &&
                box.distanceTo(x, y) <= tolerance
        } else emptyList()
        val nearest = UiGeometry.nearestCompactControl(x, y, nearby.map { it.second }, screen, tolerance)
        val first = hits.firstOrNull()
        val hit = hits.firstOrNull { candidate ->
            candidate.second.area == first?.second?.area &&
                hits.none { other -> other.first != candidate.first && candidate.first in ancestors(other.first) }
        } ?: first ?: nearby.singleOrNull { it.second == nearest }
        val control = hit?.first
        val box = hit?.second
        val compact = adjust && control != null && box != null && control.isEnabled &&
            !control.isEditable && !control.isScrollable && !control.className.toString().contains("SeekBar") &&
            UiGeometry.isCompactControl(box, screen)
        val parents = if (control != null) ancestors(control) else emptySet()
        val obstacles = if (compact) controls.filter { (other, b) ->
            other != control && other !in parents && b.intersect(box) != null
        }.map { it.second } else emptyList()
        val point = if (compact) UiGeometry.tapPoint(box, screen, obstacles = obstacles) else x to y
        val digit = if (control != null && control.text.isNullOrBlank() &&
            control.contentDescription.isNullOrBlank() && control.hintText.isNullOrBlank() &&
            control.viewIdResourceName?.substringAfterLast('/')?.startsWith("digit_") == true
        ) arithmeticKeys(nodes)[control.viewIdResourceName] else null
        val labels = collectTargetLabels(if (hits.isEmpty() && control != null) control else under, control,
            keypadKey = digit != null && keypad()?.buttons?.get(digit)?.first == control?.viewIdResourceName)
        val snapped = hits.isEmpty() && control != null
        val ambiguous = point == null || (adjust && nearby.isNotEmpty() && hit == null) ||
            hits.any { it.first != control && it.first !in parents && control !in ancestors(it.first) } ||
            control?.isEnabled == false || (snapped && (labels.isEmpty() || labels.any(RiskyActions::isRisky)))
        val (tx, ty) = point ?: (x to y)
        if ((tx != x || ty != y) && rootAt(tx, ty)?.windowId != root.windowId) return null
        val node = control ?: under
        val key = listOf(pkg, root.windowId, node?.viewIdResourceName, node?.className,
            box ?: node?.let(::nodeBox), tx, ty, ambiguous, labels.joinToString("|")).joinToString("~")
        return ResolvedTarget(
            packageName = pkg, labels = labels, matchedLabel = digit ?: labels.firstOrNull().orEmpty(),
            detail = "screen position ($tx, $ty)", key = key, point = normalizedPoint(tx, ty),
            tapX = tx, tapY = ty, clickable = control, ambiguous = ambiguous,
            useClickAction = compact && control?.isClickable == true && obstacles.isEmpty(),
            windowId = root.windowId,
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
        return FieldState(node, pkg, shown, isAddressBar, isSearchField, text)
    }

    /**
     * Act on a control previously resolved and checked by the security gate, so the gate's
     * label/verdict and the tapped node are one and the same.
     */
    internal suspend fun tapResolved(target: ResolvedTarget, allowTouchFallback: Boolean = true): ActionResult {
        if (target.ambiguous) return ActionResult(false, "Multiple or overlapping targets. Inspect the visible controls.")
        if (PrivacyRules.secretInput(target.matchedLabel)) return ActionResult(false, "Protected input")
        val clickable = target.clickable
        if (target.windowId == null || rootAt(target.tapX, target.tapY)?.windowId != target.windowId)
            return ActionResult(false, "The target window changed or is covered. Read the current controls.", 0L)
        if (clickable != null && (!clickable.refresh() || !clickable.isVisibleToUser || !clickable.isEnabled ||
                clickable.privateField())) return ActionResult(false, "The control changed. Read the current controls.", 0L)
        if (clickable != null && clickable.isClickable && target.useClickAction &&
            clickable.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }) {
            fun currentIdentity() = nodeBox(clickable)?.let { bounds ->
                val words = listOfNotNull(clickable.text, clickable.contentDescription).joinToString(" ")
                identity(clickable, words, bounds)
            }
            val before = currentIdentity()
            val clicked = try {
                clickNode(clickable)
            } catch (_: Exception) {
                return ActionResult(false, "Android did not report whether the click ran. Inspect without repeating.", uncertain = true)
            }
            if (clicked) return ActionResult(
                true,
                "Android accepted the control click. Verify the result.",
                480L,
                target.point
            )
            if (!allowTouchFallback) return ActionResult(false,
                "Android declined the approved input. Inspect without repeating.", 0L, uncertain = true)
            // Android explicitly rejected ACTION_CLICK. Only the unchanged control,
            // at its previously verified hit point, is eligible for a touch fallback.
            val now = if (clickable.refresh() && clickable.isVisibleToUser && clickable.isEnabled)
                currentIdentity() else null
            val hit = resolvePointTarget(target.point.first, target.point.second, adjust = false)
            if (before == null || before != now || hit?.clickable != clickable || hit.ambiguous ||
                hit.windowId != target.windowId)
                return ActionResult(false, "The accessibility click was refused and the touch target could not be reverified.", 0L)
        }
        if (rootAt(target.tapX, target.tapY)?.windowId != target.windowId)
            return ActionResult(false, "Target covered or window changed. Inspect the screen.", 0L)
        val ok = performGesture(PointerStroke(target.tapX.toFloat(), target.tapY.toFloat()))
        return if (ok) {
            ActionResult(
                true,
                "Touch dispatched to the checked target. Verify the result.",
                480L,
                target.point
            )
        } else {
            ActionResult(false, "Android did not complete the tap. Inspect without repeating.", 150L, uncertain = true)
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

    private fun arithmeticKeys(nodes: List<AccessibilityNodeInfo>): Map<String, String> {
        if (nodes.any { it.isVisibleToUser && it.isPassword }) return emptyMap()
        return ArithmeticKeys.detect(nodes.mapNotNull {
            if (it.isVisibleToUser && it.isClickable && it.isEnabled && !it.isEditable)
                it.viewIdResourceName else null
        })
    }

    internal data class Keypad(val owner: String, val window: Int, val formula: String,
        val result: String, val buttons: Map<String, Pair<String, String>>)

    internal fun keypad(): Keypad? = readKeypad()?.first

    private fun readKeypad(): Pair<Keypad, AccessibilityNodeInfo>? {
        // Window ordering can put a status bar above the active application.
        val root = rootInActiveWindow ?: return null
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        if (truncated[0]) return null
        val keys = arithmeticKeys(nodes)
        if (keys.isEmpty()) return null
        val safety = privacy()
        if (safety.blocked) return null
        val visible = nodes.filter { it.isVisibleToUser && !it.isPassword && !nodeMasked(it, safety.masks) }
        fun field(id: String) = visible.singleOrNull { it.viewIdResourceName?.substringAfterLast('/') == id }
            ?.let { it.text?.toString().orEmpty().filterNot(Char::isWhitespace).replace('−', '-') }
        val buttons = mutableMapOf<String, Pair<String, String>>()
        for (node in visible) {
            if (!node.isClickable || !node.isEnabled || node.isEditable) continue
            val id = node.viewIdResourceName ?: continue
            val symbol = keys[id] ?: when (id.substringAfterLast('/')) {
                "op_sub" -> "-"
                "op_mul" -> "×"
                "clr" -> "clear"
                else -> continue
            }
            val label = node.text?.toString()?.trim().orEmpty()
                .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }.ifEmpty { symbol }
            if (symbol == "clear" && label.lowercase() !in setOf("clear", "ac", "all clear")) continue
            if (buttons.put(symbol, id to label) != null) return null
        }
        val formula = visible.singleOrNull { it.viewIdResourceName?.endsWith("/formula") == true } ?: return null
        return Keypad(root.packageName?.toString() ?: return null, root.windowId,
            field("formula") ?: return null, field("result").orEmpty(), buttons) to formula
    }

    internal fun enterOperand(expected: Keypad, digits: String): ActionResult {
        val denied = ActionResult(false, "Calculator input unavailable or changed.", 0L)
        if (!digits.matches(Regex("[0-9]{1,9}"))) return denied
        val (pad, field) = readKeypad() ?: return denied
        if (pad != expected || field.packageName != pad.owner || field.windowId != pad.window ||
            !field.isEnabled || field.privateField()) return denied
        val unsupported = denied.copy(keypadFallback = true)
        if (!isEditableNode(field)) return unsupported
        val raw = field.text?.toString().orEmpty()
        // SET_TEXT can change the display while leaving the calculator's expression empty.
        // Use the editor's paste handler at the end of the existing expression instead.
        val start = if (raw.trim() == "0") 0 else raw.length
        if (!field.isFocused) field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (!field.refresh() || field.privateField() || keypad() != expected) return denied
        if (!field.isFocused) return unsupported
        if (field.textSelectionStart != start || field.textSelectionEnd != raw.length) {
            val selection = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, raw.length)
            }
            field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selection)
        }
        if (!field.refresh() || field.privateField() || keypad() != expected ||
            field.text?.toString().orEmpty() != raw) return denied
        if (!field.isFocused || field.textSelectionStart != start || field.textSelectionEnd != raw.length)
            return unsupported
        return pasteText(field, digits, calculator = true)
    }

    private fun isWhatsApp(root: AccessibilityNodeInfo) =
        root.packageName?.toString() in setOf("com.whatsapp", "com.whatsapp.w4b")

    private fun findTextTargetInRoot(root: AccessibilityNodeInfo, wanted: String): TextTarget? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val truncated = BooleanArray(1)
        collectNodes(root, nodes, 0, truncated)
        // Never resolve/tap from an incomplete tree.
        if (truncated[0]) return null
        val screen = realSize().let { Box(0, 0, it.x, it.y) }
        val screenArea = screen.area.coerceAtLeast(1L)
        val safety = privacy()
        if (safety.blocked) return null

        var best: AccessibilityNodeInfo? = null
        var bestScore = 0
        var bestLabel = ""
        var bestConfidence = 0
        var tied = false
        var bestControl: AccessibilityNodeInfo? = null
        var bestQuality = 0
        val chatAction = isWhatsApp(root) && ChatChecks.actionName(wanted) in setOf("send", "delete")
        val keys = if (wanted.length == 1 && wanted[0] in "0123456789+=") arithmeticKeys(nodes) else emptyMap()
        for (node in nodes) {
            if (!node.isVisibleToUser || !node.isEnabled || node.isPassword) continue
            if (nodeMasked(node, safety.masks)) continue
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (!bounds.intersects(0, 0, screen.right, screen.bottom)) continue
            val key = keys[node.viewIdResourceName]
            if (keys.isNotEmpty() && key != wanted) continue
            val labels = listOfNotNull(
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() },
                node.hintText?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            ).distinct().ifEmpty { listOfNotNull(key) }
            // Prefer the nearest clickable node/item, and judge its size instead of the
            // label's size so adjacent compact controls (bottom nav icons, toolbars) win.
            val clickableNode = if (node.isClickable) node else clickableAncestor(node)
            if (clickableNode?.isEnabled == false) continue
            val actionBounds = Rect()
            if (clickableNode != null) {
                clickableNode.getBoundsInScreen(actionBounds)
            }
            if (clickableNode != null && safety.intersects(actionBounds)) continue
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
                val base = if (chatAction) {
                    if (!ChatChecks.sameButton(wanted, label) || node.isEditable) continue
                    1000
                } else LabelMatch.score(label, wanted)
                if (base <= 0) continue
                val lowerLabel = label.lowercase(Locale.ROOT)
                val lowerQuery = wanted.lowercase(Locale.ROOT)
                val helper = (lowerLabel.contains("expand") || lowerLabel.contains("settings list") ||
                    lowerLabel.contains("details pop")) &&
                    !lowerQuery.contains("expand") && !lowerQuery.contains("details")
                val score = LabelMatch.adjustScore(
                    base,
                    clickable = clickableNode != null,
                    selfClickable = node.isClickable,
                    toggleLike = toggleLike,
                    helper = helper,
                    areaFraction = areaFraction,
                )
                val control = clickableNode ?: node
                val quality = LabelMatch.quality(base, clickableNode != null)
                if (quality > bestQuality || (quality == bestQuality && score > bestScore)) {
                    // A strictly better candidate clears any tie from lower-scored ones.
                    tied = false
                    bestQuality = quality
                    bestControl = control
                    bestScore = score
                    best = node
                    bestLabel = label
                    bestConfidence = LabelMatch.confidence(base)
                } else if (quality == bestQuality && bestControl != control && score == bestScore) {
                    tied = true
                }
            }
        }
        val target = best ?: return null

        val clickable = if (target.isClickable) target else clickableAncestor(target)
        val action = clickable?.let(::nodeBox)?.intersect(screen)
        val labelBox = nodeBox(target)?.intersect(screen) ?: return null
        val compact = action != null && UiGeometry.isCompactControl(action, screen) &&
            !clickable.isEditable && !clickable.isScrollable
        val intended = if (compact) action else labelBox
        val parents = ancestors(clickable ?: target)
        val others = nodes.filter { it.isVisibleToUser && it.isClickable && it != clickable && it !in parents }
            .mapNotNull { nodeBox(it)?.intersect(screen) }
            .filter { it.intersect(intended) != null }
        val safe = UiGeometry.tapPoint(intended, screen, obstacles = others)
        val (tapX, tapY) = safe ?: (labelBox.centerX to labelBox.centerY)
        val point = normalizedPoint(tapX, tapY)
        val windowId = try {
            root.windowId
        } catch (_: Exception) {
            0
        }
        return TextTarget(
            bestLabel, clickable, tapX, tapY, point,
            node = target,
            rootPackage = root.packageName?.toString().orEmpty(),
            rootWindowId = windowId,
            ambiguous = tied || safe == null || safety.blocks(tapX.toFloat(), tapY.toFloat()),
            useClick = compact && others.isEmpty(),
            confidence = bestConfidence,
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
    suspend fun setToggle(name: String, desiredOn: Boolean, expectedKey: String): ActionResult {
        val query = name.trim().trimEnd('.')
        if (query.isEmpty()) return ActionResult(false, "No toggle name provided", 200L)
        val aliases = toggleQueryAliases(query)
        val candidate = findToggleCandidate(aliases)
        if (candidate == null || expectedKey.isEmpty() || inspectToggle(query)?.key != expectedKey || isSensitiveScreen()) {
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
            return ActionResult(false, "Toggle input could not be verified. Inspect without repeating.", uncertain = true)
        }
        val tapped = clicked || performGesture(
            PointerStroke(bounds.exactCenterX(), bounds.exactCenterY())
        )
        if (!tapped) {
            return ActionResult(false, "Could not tap the '$query' toggle", 150L)
        }
        val point = normalizedPoint(bounds.centerX(), bounds.centerY())
        delay(160L)
        val verified = OutcomeChecks.stable(desiredOn, attempts = 7, pause = { delay(70L) }) {
            if (isSensitiveScreen()) null else findToggleCandidate(aliases)?.isOn
        }
        return if (verified) ActionResult(true, "Verified requested toggle state.", 100L, point, verified = true)
        else ActionResult(false, "Toggle state unconfirmed. Do not tap again.", 0L, point, uncertain = true)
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
                    return FocusedField(focus, pkg)
                }
                if (focus.isFocused && firstFocused == null) firstFocused = focus
            }
            val focusedEditable = all.firstOrNull { it.isFocused && isEditableNode(it) }
            if (focusedEditable != null) {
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

    /** Check the same input node and window on every read, even after approval or a redraw. */
    private fun editorValue(field: FieldState): String? {
        val node = field.node
        val root = rootInActiveWindow ?: return null
        if (root.windowId != node.windowId || root.packageName?.toString() != field.packageName ||
            !node.refresh() || !node.isVisibleToUser || !node.isEnabled || !isEditableNode(node) ||
            node.privateField() || isSensitiveScreen()) return null
        if (!node.isFocused && focusedField()?.node != node) return null
        return if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
    }

    internal fun searchEditorText(owner: String, field: FieldState?): String? = try {
        field?.takeIf {
            it.packageName == owner && it.isSearchField && !it.isAddressBar && it.node.isFocused
        }?.let(::editorValue)
    } catch (_: IllegalStateException) {
        null
    }

    internal suspend fun replaceText(field: FieldState?, text: String, clear: Boolean): ActionResult {
        if (!clear && (text.isEmpty() || PrivacyRules.secretInput(text)))
            return ActionResult(false, "Missing or protected input.", 0L)
        val unavailable = ActionResult(false, "Editor missing, protected or changed. Inspect the field again.", 0L)
        if (field == null) return unavailable
        val previous = if (field.node.isShowingHintText) "" else field.fieldText
        val before = editorValue(field) ?: return unavailable
        if (before != previous) return unavailable
        val success = ActionResult(true, if (clear) "Verified empty field." else "Verified text in the same field.",
            100L, verified = true)
        if (before == text) return success.copy(expectScreenChange = false)
        val uncertain = ActionResult(false, "Editor content unconfirmed. Stop before submitting or repeating input.",
            0L, uncertain = true)
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val accepted = try {
            field.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        } catch (_: Exception) {
            return uncertain
        }
        if (!accepted && !clear) {
            delay(200)
            val after = editorValue(field)
            if (OutcomeChecks.canPaste(before, after, field.node.isFocused)) {
                pasteText(field.node, text)
            }
        }
        return if (OutcomeChecks.stable(text, attempts = 6, pause = { delay(70L) }) { editorValue(field) }) success else uncertain
    }

    private fun pasteText(focused: AccessibilityNodeInfo, text: String, calculator: Boolean = false): ActionResult {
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
            var rejected = false
            val pasted = try {
                !isSensitiveScreen() && !focused.privateField() &&
                    focused.performAction(AccessibilityNodeInfo.ACTION_PASTE).also { rejected = !it }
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
            if (pasted) return ActionResult(true, "Pasted text into the focused field", 400L)
            if (calculator && rejected) return ActionResult(false, "Paste rejected", keypadFallback = true)
        }
        return ActionResult(
            false,
            "Could not type into this field. The editor refused accessibility text input; try tapping the field again or use the on-screen keyboard.",
            150L
        )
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
        val root = rootInActiveWindow ?: topAppRoot() ?: return null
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

    private data class LaunchCandidate(val label: String, val packageName: String, val activityName: String)

    private fun launcherApps(): List<LaunchCandidate> {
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
        val seen = mutableSetOf<String>()
        return activities.mapNotNull { resolve ->
            val packageName = resolve.activityInfo?.packageName ?: return@mapNotNull null
            val activityName = resolve.activityInfo?.name ?: return@mapNotNull null
            val key = "$packageName/$activityName"
            if (!seen.add(key)) return@mapNotNull null
            val label = try {
                resolve.loadLabel(pm)?.toString() ?: packageName
            } catch (_: Exception) {
                packageName
            }
            LaunchCandidate(label, packageName, activityName)
        }
    }

    internal fun earlyLaunchApps(): List<com.glidewish.app.agent.EarlyLaunch.App> =
        launcherApps().map {
            com.glidewish.app.agent.EarlyLaunch.App(it.label, it.packageName, PrivacyRules.browserApp(it.packageName))
        }.distinctBy { it.packageName to it.label }

    internal suspend fun openPlayStoreSearch(query: String): ActionResult? {
        val store = PlayStoreSearch.PACKAGE
        val blocked = AppSettings.blockedApps(this)
        if (PrivacyRules.protectedApp(store, blocked) || PrivacyRules.protectedApp(appLabel(store), blocked)) return null
        val uri = Uri.Builder().scheme("https").authority("play.google.com")
            .appendPath("store").appendPath("search")
            .appendQueryParameter("q", query).appendQueryParameter("c", "apps").build()
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage(store).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        val verified = OutcomeChecks.stable(true) {
            val root = rootInActiveWindow?.takeIf { it.packageName?.toString() == store }
                ?: return@stable false
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            collectNodes(root, nodes, 0)
            nodes.any { it.isVisibleToUser && !it.isEditable && !it.isPassword &&
                it.text?.toString()?.trim().equals(query, ignoreCase = true) }
        }
        val message = if (verified) "Play Store search for \"$query\" is visible."
            else "Play Store search for \"$query\" was requested. Wait for the results to load."
        return ActionResult(true, "$message Inspect the results and verify the app before tapping Install.",
            180L, verified = verified)
    }

    suspend fun openApp(app: String): ActionResult {
        val query = app.trim().trimEnd('.')
        if (query.isEmpty()) return ActionResult(false, "No app name provided", 200L)
        val candidates = launcherApps()
        val normalizedQuery = normalize(query)
        val exactMatches = candidates.filter {
            normalize(it.label) == normalizedQuery ||
                (PrivacyRules.browserApp(it.packageName) && normalize(it.label + " browser") == normalizedQuery) ||
                normalize(it.packageName) == normalizedQuery ||
                normalize(it.packageName.substringAfterLast('.')) == normalizedQuery
        }.distinctBy { it.packageName }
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
            if (rootInActiveWindow?.packageName?.toString() == match.packageName) {
                return ActionResult(true, "${match.label} is already in front. Kept current screen. Continue only unfinished steps.",
                    0L, expectScreenChange = false, verified = true)
            }
            val launch = packageManager.getLaunchIntentForPackage(match.packageName)
                ?: Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setClassName(match.packageName, match.activityName)
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            startActivity(launch)
            val verified = OutcomeChecks.stable(match.packageName, attempts = 14, pause = { delay(70L) }) {
                rootInActiveWindow?.packageName?.toString()
            }
            if (verified) ActionResult(true, "Verified ${match.label} in front.", 180L, verified = true)
            else ActionResult(false, "Launch requested but foreground app unconfirmed. Stop before acting.", 0L, uncertain = true)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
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
        val root = rootAt(x, y) ?: return null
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
        fun hidden(reason: PrivacyBlockReason) = ScreenPrivacy(blocked = true, blockReason = reason)
        return try {
            val masks = mutableListOf<Rect>()
            val owners = mutableListOf<Pair<Int, String>>()
            var outsideText = false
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
                    if (active && !windowBounds.isEmpty) return hidden(PrivacyBlockReason.UNREADABLE_WINDOW)
                    continue
                }
                val pkg = try {
                    root.packageName?.toString()
                } catch (_: Exception) {
                    null
                }
                if (pkg.isNullOrEmpty()) {
                    if (active && !windowBounds.isEmpty) return hidden(PrivacyBlockReason.UNREADABLE_WINDOW)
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
                if (pkg != packageName && !inspectRoot(root, browsing, masks, blockedApps) { outsideText = true })
                    return hidden(PrivacyBlockReason.SENSITIVE_CONTENT)
            }
            if (owners.isEmpty() && !sawOwn) hidden(PrivacyBlockReason.NO_VISIBLE_OWNER)
            else ScreenPrivacy(false, masks, owners, outsideText = outsideText)
        } catch (_: Exception) {
            hidden(PrivacyBlockReason.INSPECTION_ERROR)
        }
    }

    fun isSensitiveScreen() = privacy().blocked

    fun foregroundSummary(): String {
        val root = rootInActiveWindow ?: topAppRoot() ?: return ""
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
            val keys = arithmeticKeys(nodes)
            if (keys.isNotEmpty()) builder.append("Arithmetic keypad. Use type_text once for the first whole number. The phone enters the operands and taps the operator and equals. Verify the result without repeating inputs.\n")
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
                    else -> keys[node.viewIdResourceName].orEmpty()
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
        val root = rootInActiveWindow ?: topAppRoot() ?: return ""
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
        val keys = arithmeticKeys(nodes)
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
                if (pieces.isEmpty()) keys[node.viewIdResourceName]?.let { pieces.add(it) }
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
        val root = rootInActiveWindow ?: topAppRoot() ?: return "no-root"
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
                    // Ignore Glidewish's own overlays and transient shell overlay windows that
                    // expose no package; hiding the HUD can briefly create one.
                    if (pkg.isEmpty() || pkg == packageName) null else "${window.type}:$pkg"
                }
                .sorted()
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

    private fun normalize(value: String) = LabelMatch.normalize(value)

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
