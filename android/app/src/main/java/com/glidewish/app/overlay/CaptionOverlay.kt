package com.glidewish.app.overlay

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.glidewish.app.access.GlidewishAccessibilityService
import kotlinx.coroutines.*
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/** Touch-through captions. Geometry is sampled only while a reply is visible. */
internal class CaptionOverlay(private val context: Context, private val preview: Boolean = false, private val stopBounds: () -> Area?) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tracking: Job? = null
    private var motion: ValueAnimator? = null
    private var view: TextView? = null
    private var last: Area? = null
    private var text = ""
    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    fun show(reply: String) {
        scope.launch {
            val cleaned = reply.replace(Regex("\\s+"), " ").trim()
            if (cleaned.isEmpty() || !Settings.canDrawOverlays(context)) {
                dismiss()
                return@launch
            }
            text = if (cleaned.length > 160) "…" + cleaned.takeLast(159) else cleaned
            if (tracking?.isActive == true) return@launch
            tracking = scope.launch {
                while (isActive) {
                    val scene = withContext(Dispatchers.Default) {
                        runCatching { GlidewishAccessibilityService.instance?.captionScene() }.getOrNull()
                    }
                    if (scene != null) render(scene) else if (preview) render(CaptionScene()) else detach()
                    delay(360)
                }
            }
        }
    }

    private fun chip() = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = GradientDrawable().apply {
            cornerRadius = dp(17).toFloat()
            setColor(0xea101b2c.toInt())
            setStroke(dp(1).coerceAtLeast(1), 0x6074f5d2)
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun render(scene: CaptionScene) {
        val metrics = context.resources.displayMetrics
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val safe = Area(dp(12), dp(44), w - dp(12),
            h - if (scene.keyboard > 0) scene.keyboard + dp(48) else dp(72))
        val label = view ?: chip()
        label.maxWidth = minOf(w - dp(24), dp(320)).coerceAtLeast(1)
        if (label.text.toString() != text) label.text = text
        label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val dest = CaptionPlacement.choose(safe, label.measuredWidth, label.measuredHeight,
            scene, stopBounds(), last) ?: return detach()
        if (dest == last) return
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val x = if (rtl) w - dest.right else dest.left
        val y = dest.top
        val lp = label.layoutParams as? WindowManager.LayoutParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        motion?.cancel()
        if (view == null) {
            lp.x = x
            lp.y = y
            label.alpha = 0f
            if (runCatching { wm.addView(label, lp) }.isFailure) return
            view = label
            label.animate().alpha(1f).setDuration(130).start()
        } else {
            val fromX = lp.x
            val fromY = lp.y
            motion = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 190
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedFraction
                    lp.x = fromX + ((x - fromX) * t).toInt()
                    lp.y = fromY + ((y - fromY) * t).toInt()
                    runCatching { wm.updateViewLayout(label, lp) }
                }
                start()
            }
        }
        last = dest
    }

    private fun detach() {
        motion?.cancel()
        motion = null
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
        last = null
    }

    private fun dismiss() {
        tracking?.cancel()
        tracking = null
        text = ""
        detach()
    }

    fun hide() { scope.launch { dismiss() } }

    fun release() {
        dismiss()
        scope.cancel()
    }
}
