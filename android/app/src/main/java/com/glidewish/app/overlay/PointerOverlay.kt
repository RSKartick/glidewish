package com.glidewish.app.overlay

import androidx.core.graphics.withTranslation
import android.graphics.Path
import android.graphics.Color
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
        // Local origin is the actual tap point. The rounded tail extends down and right.
        private val arrow = Path().apply {
            moveTo(0f, 1.6f)
            quadTo(-0.15f, -0.8f, 1.9f, 0.4f)
            lineTo(19.9f, 13.4f)
            quadTo(22.1f, 15.1f, 19.3f, 15.7f)
            lineTo(12.9f, 16.8f)
            lineTo(17.5f, 26.3f)
            quadTo(18.1f, 27.6f, 16.8f, 28.2f)
            lineTo(13.6f, 29.7f)
            quadTo(12.3f, 30.3f, 11.7f, 29f)
            lineTo(7.1f, 19.5f)
            lineTo(2.6f, 24.1f)
            quadTo(0.7f, 26f, 0.6f, 23.3f)
            close()
        }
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
                val elapsed = (t - s.start).coerceAtLeast(0L)
                val press = if (s.moving) 0f else (1f - kotlin.math.abs(elapsed - 90f) / 90f).coerceAtLeast(0f)
                val scale = dp * (1f - 0.13f * press)
                canvas.withTranslation(x, y) {
                    // Keep the entire cursor visible close to the right and bottom edges.
                    val flipX = maxOf(s.fromX, s.toX) > width - 24 * dp
                    val flipY = maxOf(s.fromY, s.toY) > height - 33 * dp
                    canvas.scale(if (flipX) -scale else scale, if (flipY) -scale else scale)
                    paint.strokeJoin = Paint.Join.ROUND
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 3.2f
                    paint.color = 0xff111827.toInt()
                    paint.alpha = (255 * alpha).toInt()
                    canvas.drawPath(arrow, paint)
                    paint.style = Paint.Style.FILL
                    paint.color = Color.WHITE
                    paint.alpha = (255 * alpha).toInt()
                    canvas.drawPath(arrow, paint)
                }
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
