package com.glidewish.app.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import com.glidewish.app.settings.AppSettings

internal class PointerOverlay(private val service: AccessibilityService) {
    @Volatile var showing = false
        private set
    private val wm = service.getSystemService(WindowManager::class.java)
    private val hide = Runnable { clear() }
    private val view = object : View(service) {
        var strokes = emptyList<PointerStroke>()
        var started = 0L
        private val dp = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
        private val origin = IntArray(2)
        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isFocusable = false
            isClickable = false
        }

        override fun onDraw(canvas: Canvas) {
            val t = SystemClock.uptimeMillis() - started
            getLocationOnScreen(origin)
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            for (s in strokes) {
                val alpha = s.opacity(t)
                if (alpha <= 0f) continue
                val x = s.x(t)
                val y = s.y(t)
                val dark = 0xff062438.toInt()
                val mint = 0xff2dd4bf.toInt()
                fun ink(color: Int, opacity: Float, width: Float = 0f) {
                    paint.color = color
                    paint.alpha = (255 * alpha * opacity).toInt()
                    paint.style = if (width > 0f) Paint.Style.STROKE else Paint.Style.FILL
                    paint.strokeWidth = width * dp
                }
                if (s.moving) {
                    val tail = minOf(t, s.start + s.duration) - 170
                    ink(dark, 0.55f, 6f)
                    canvas.drawLine(s.x(tail), s.y(tail), x, y, paint)
                    ink(mint, 0.95f, 3f)
                    canvas.drawLine(s.x(tail), s.y(tail), x, y, paint)
                }
                val pulse = ((t - s.start).toFloat() / (s.end - s.start)).coerceIn(0f, 1f)
                val radius = (if (s.moving) 13f else 10f + 19f * pulse) * dp
                ink(mint, 0.22f)
                canvas.drawCircle(x, y, radius, paint)
                ink(dark, 0.7f, 4f)
                canvas.drawCircle(x, y, radius, paint)
                ink(mint, 1f, 2f)
                canvas.drawCircle(x, y, radius, paint)
                ink(dark, 1f)
                canvas.drawCircle(x, y, 6f * dp, paint)
                ink(android.graphics.Color.WHITE, 1f)
                canvas.drawCircle(x, y, 4f * dp, paint)
            }
            if (strokes.any { t < it.end }) postInvalidateOnAnimation()
        }
    }

    fun show(strokes: List<PointerStroke>) {
        if (!AppSettings.showPointer(service) || strokes.isEmpty()) return
        view.removeCallbacks(hide)
        view.strokes = strokes
        view.started = SystemClock.uptimeMillis()
        if (view.parent == null) {
            val params = LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_NOT_FOCUSABLE or
                    LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                title = "Glidewish pointer"
                if (Build.VERSION.SDK_INT >= 30) {
                    setFitInsetsTypes(0)
                    layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
            }
            try { wm.addView(view, params) } catch (_: Exception) { return }
        }
        showing = true
        view.invalidate()
        view.postDelayed(hide, strokes.maxOf { it.end })
    }

    fun clear() {
        view.removeCallbacks(hide)
        showing = false
        view.strokes = emptyList()
        view.invalidate()
        if (view.parent != null) runCatching { wm.removeViewImmediate(view) }
    }
}
