package com.glidewish.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

class ConfirmOverlay(private val context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics
    ).toInt()

    suspend fun confirm(title: String, detail: String): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        return suspendCancellableCoroutine { continuation ->
            val resolved = AtomicBoolean(false)
            var root: View? = null
            var timeout: Runnable? = null

            fun finish(allowed: Boolean) {
                if (!resolved.compareAndSet(false, true)) return
                timeout?.let { mainHandler.removeCallbacks(it) }
                root?.let {
                    try {
                        windowManager.removeViewImmediate(it)
                    } catch (_: Exception) {
                    }
                }
                if (continuation.isActive) continuation.resume(allowed)
            }

            val frame = FrameLayout(context).apply {
                setBackgroundColor(0xB3050A12.toInt())
                isClickable = true
                isFocusable = true
                filterTouchesWhenObscured = true
                setOnClickListener { }
            }

            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                filterTouchesWhenObscured = true
                setPadding(dp(22), dp(20), dp(22), dp(16))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(20).toFloat()
                    setColor(0xFF0F172A.toInt())
                    setStroke(dp(1), 0xFF2DD4BF.toInt())
                }
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            }

            val titleView = TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 19f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val detailView = TextView(context).apply {
                text = detail
                setTextColor(0xFFCBD5E1.toInt())
                textSize = 14f
                setPadding(0, dp(10), 0, dp(18))
            }
            val buttonRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
            }
            val cancelButton = Button(context).apply {
                setText(android.R.string.cancel)
                filterTouchesWhenObscured = true
                setOnClickListener { finish(false) }
            }
            val allowButton = Button(context).apply {
                setText(com.glidewish.app.R.string.allow_once)
                filterTouchesWhenObscured = true
                setOnClickListener { finish(true) }
            }
            buttonRow.addView(cancelButton)
            buttonRow.addView(allowButton)
            card.addView(titleView)
            card.addView(detailView)
            card.addView(buttonRow)
            frame.addView(card)

            val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_SECURE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }

            try {
                windowManager.addView(frame, params)
                root = frame
            } catch (_: Exception) {
                finish(false)
                return@suspendCancellableCoroutine
            }

            timeout = Runnable { finish(false) }
            mainHandler.postDelayed(timeout, 30_000L)

            continuation.invokeOnCancellation {
                mainHandler.post { finish(false) }
            }
        }
    }
}
