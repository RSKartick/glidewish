package com.glidewish.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

/**
 * Small, non-touchable solid-background caption chip that appears only while Glidewish
 * has a short reply. It shows at most two short lines with white text and auto-hides.
 * When the keyboard is open it sits at the top-left (below the stop pill, clear of the
 * formatting toolbar above the keyboard); otherwise it sits just above the app's bottom
 * tab/navigation area. It never intercepts taps.
 */
class CaptionOverlay(private val context: Context) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP,
        value.toFloat(),
        context.resources.displayMetrics
    ).toInt()

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    } else {
        @Suppress("DEPRECATION")
        WindowManager.LayoutParams.TYPE_PHONE
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    fun show(text: String, keyboardOpen: Boolean) {
        onMain { showInternal(text, keyboardOpen) }
    }

    private fun showInternal(text: String, keyboardOpen: Boolean) {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) {
            hideInternal()
            return
        }
        if (!Settings.canDrawOverlays(context)) return
        val shown = if (cleaned.length > 160) "…" + cleaned.takeLast(159) else cleaned
        val screenWidth = context.resources.displayMetrics.widthPixels
        val maxWidth = if (keyboardOpen) {
            // Leave room for the stop pill in the top-right corner.
            (screenWidth - dp(196)).coerceAtLeast(dp(160))
        } else {
            (screenWidth - dp(32)).coerceAtLeast(dp(160))
        }
        var caption = view
        if (caption == null) {
            caption = TextView(context).apply {
                setTextColor(Color.WHITE)
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(14), dp(8), dp(14), dp(8))
                // Solid dark pill with white text so short replies stay readable over any screen.
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.BLACK)
                }
            }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            )
            try {
                windowManager.addView(caption, lp)
                view = caption
                params = lp
            } catch (_: Exception) {
                return
            }
        }
        caption.maxWidth = maxWidth
        if (caption.text?.toString() != shown) caption.text = shown
        val lp = params
        if (lp != null) {
            val gravity = if (keyboardOpen) Gravity.TOP or Gravity.START else Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            val x = if (keyboardOpen) dp(12) else 0
            val y = if (keyboardOpen) dp(48) else dp(96)
            if (lp.gravity != gravity || lp.x != x || lp.y != y) {
                lp.gravity = gravity
                lp.x = x
                lp.y = y
                try {
                    windowManager.updateViewLayout(caption, lp)
                } catch (_: Exception) {
                }
            }
        }
    }

    fun hide() {
        onMain { hideInternal() }
    }

    private fun hideInternal() {
        view?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        view = null
        params = null
    }
}
