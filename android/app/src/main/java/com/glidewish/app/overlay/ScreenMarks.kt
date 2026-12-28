package com.glidewish.app.overlay

import android.accessibilityservice.AccessibilityService
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import com.glidewish.app.access.ScreenPoint
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

internal enum class MarkKind { CIRCLE, ARROW, UNDERLINE, NOTE }

internal data class ScreenMark(val kind: MarkKind, val from: ScreenPoint, val to: ScreenPoint, val note: String) {
    fun noteAnchor(gap: Int) = when (kind) {
        MarkKind.NOTE -> from
        MarkKind.ARROW -> ScreenPoint(to.x + gap, to.y + gap)
        MarkKind.CIRCLE -> ScreenPoint(minOf(from.x, to.x), minOf(from.y, to.y) - 3 * gap)
        MarkKind.UNDERLINE -> ScreenPoint(minOf(from.x, to.x), maxOf(from.y, to.y) + gap)
    }
}

internal class ScreenMarks(service: AccessibilityService) {
    private val windows = service.getSystemService(WindowManager::class.java)
    private var marks = emptyList<ScreenMark>()
    private val expire = Runnable { clear() }
    private val ink = 0xff97f9df.toInt()
    private val outline = 0xff13262b.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val view = object : View(service) {
        private val origin = IntArray(2)
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

        override fun onDraw(canvas: Canvas) {
            val dp = resources.displayMetrics.density
            getLocationOnScreen(origin)
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            for (mark in marks) {
                val (kind, from, to, note) = mark
                val x = from.x.toFloat()
                val y = from.y.toFloat()
                val tx = to.x.toFloat()
                val ty = to.y.toFloat()
                if (kind != MarkKind.NOTE) {
                    paint.style = Paint.Style.STROKE
                    for ((color, weight) in listOf(outline to 6f, ink to 3f)) {
                        paint.color = color
                        paint.strokeWidth = weight * dp
                        if (kind == MarkKind.CIRCLE) {
                            canvas.drawOval(minOf(x, tx), minOf(y, ty), maxOf(x, tx), maxOf(y, ty), paint)
                            continue
                        }
                        canvas.drawLine(x, y, tx, ty, paint)
                        if (kind == MarkKind.ARROW) {
                            val angle = atan2(ty - y, tx - x)
                            for (bend in listOf(-0.55f, 0.55f)) {
                                canvas.drawLine(tx, ty, tx - 14 * dp * cos(angle + bend),
                                    ty - 14 * dp * sin(angle + bend), paint)
                            }
                        }
                    }
                }
                if (note.isNotBlank()) drawNote(canvas, note, mark.noteAnchor((12 * dp).toInt()), dp)
            }
        }

        private fun drawNote(canvas: Canvas, note: String, anchor: ScreenPoint, dp: Float) {
            paint.style = Paint.Style.FILL
            paint.textSize = 14 * dp
            val maxWidth = (width - 24 * dp).coerceAtLeast(1f)
            val count = paint.breakText(note, true, maxWidth, null)
            val label = note.take(count)
            val w = paint.measureText(label) + 18 * dp
            val h = 36 * dp
            val l = anchor.x.toFloat().coerceIn(origin[0].toFloat(), (origin[0] + width - w).coerceAtLeast(origin[0].toFloat()))
            val t = anchor.y.toFloat().coerceIn(origin[1].toFloat(), (origin[1] + height - h).coerceAtLeast(origin[1].toFloat()))
            paint.color = outline
            canvas.drawRoundRect(l, t, l + w, t + h, 9 * dp, 9 * dp, paint)
            paint.color = ink
            canvas.drawText(label, l + 9 * dp, t + 24 * dp, paint)
        }
    }

    @Volatile var showing = false
        private set

    fun show(mark: ScreenMark): Boolean {
        if (view.parent == null) {
            val params = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, LayoutParams.FLAG_NOT_TOUCHABLE or
                    LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START
                title = "Glidewish annotations"
                if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
            }
            if (runCatching { windows.addView(view, params) }.isFailure) return false
        }
        marks = (marks + mark).takeLast(6)
        showing = true
        view.invalidate()
        view.removeCallbacks(expire)
        view.postDelayed(expire, 10_000L)
        return true
    }

    fun clear() {
        marks = emptyList()
        showing = false
        view.removeCallbacks(expire)
        if (view.parent != null) runCatching { windows.removeViewImmediate(view) }
    }
}
