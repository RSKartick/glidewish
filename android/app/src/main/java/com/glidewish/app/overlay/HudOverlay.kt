package com.glidewish.app.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** A movable control strip. Only the explicit text editor takes keyboard focus. */
class HudOverlay(
    private val context: Context,
    private val onStop: () -> Unit,
    private val onMute: (Boolean) -> Unit,
    private val onEditing: (Boolean) -> Unit,
    private val canEdit: () -> Boolean,
    private val submit: (String) -> Boolean,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val ime = context.getSystemService(InputMethodManager::class.java)
    private var view: LinearLayout? = null
    private var field: EditText? = null
    private var muted = false
    private fun dp(n: Int) = (context.resources.displayMetrics.density * n).toInt()
    private var right = dp(12)
    private var top = dp(48)
    private val mint = 0xff74f5d2.toInt()
    private val coral = 0xffff8e88.toInt()

    private fun button(label: String, description: String, tint: Int, action: () -> Unit) =
        TextView(context).apply {
            text = label
            textSize = 14f
            contentDescription = description
            setTextColor(tint)
            gravity = Gravity.CENTER
            minWidth = dp(46)
            minHeight = dp(44)
            setPadding(dp(6), 0, dp(6), 0)
            setOnClickListener { action() }
        }

    fun show(): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (view != null) return true
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(2), dp(5), dp(2))
            background = GradientDrawable().apply {
                cornerRadius = dp(26).toFloat()
                setColor(0xff101722.toInt())
                setStroke(dp(1), 0xff37505b.toInt())
            }
            elevation = dp(6).toFloat()
        }
        val params = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE or
                LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            x = right
            y = top
            title = "Glidewish controls"
        }
        val grip = button("⠿", "Move controls", 0xffa0afc2.toInt()) {}
        var dx = 0f
        var dy = 0f
        grip.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = right + e.rawX; dy = top - e.rawY }
                MotionEvent.ACTION_MOVE -> {
                    val metrics = context.resources.displayMetrics
                    right = (dx - e.rawX).toInt().coerceIn(0, (metrics.widthPixels - bar.width).coerceAtLeast(0))
                    top = (dy + e.rawY).toInt().coerceIn(dp(28), (metrics.heightPixels - bar.height - dp(32)).coerceAtLeast(dp(28)))
                    params.x = right
                    params.y = top
                    runCatching { wm.updateViewLayout(bar, params) }
                }
            }
            true
        }
        bar.addView(grip)
        bar.addView(button(if (muted) "Muted" else "● Mic", if (muted) "Unmute" else "Mute",
            if (muted) coral else mint) {
            muted = !muted
            onMute(muted)
            hide()
            show()
        })
        bar.addView(button("Aa", "Type a command", Color.WHITE) {
            if (canEdit()) edit() else Toast.makeText(context, "Wait for Glidewish to finish this step", Toast.LENGTH_SHORT).show()
        })
        bar.addView(button("■ Stop", "Stop session", coral, onStop))
        return attach(bar, params)
    }

    private fun attach(bar: LinearLayout, params: LayoutParams): Boolean = try {
        wm.addView(bar, params)
        view = bar
        true
    } catch (_: Exception) { false }

    private fun edit() {
        hide()
        onEditing(true)
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(0xff101722.toInt())
                setStroke(dp(1), mint)
            }
        }
        val input = EditText(context).apply {
            hint = "Ask Glidewish"
            setTextColor(Color.WHITE)
            setHintTextColor(0xffadbed0.toInt())
            textSize = 16f
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            filters = arrayOf(InputFilter.LengthFilter(400))
        }
        fun finish() {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return
            if (!submit(text)) {
                Toast.makeText(context, "Command not sent. Check your connection.", Toast.LENGTH_SHORT).show()
                return
            }
            hide()
            show()
        }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEND) { finish(); true } else false
        }
        bar.addView(button("×", "Cancel typing", Color.WHITE) { hide(); show() })
        bar.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f))
        bar.addView(button("↑", "Send command to Glidewish", mint) { finish() })
        bar.addView(button("■", "Stop session", coral, onStop))
        val params = LayoutParams(context.resources.displayMetrics.widthPixels - dp(24), LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_APPLICATION_OVERLAY, LayoutParams.FLAG_SECURE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(44)
            title = "Glidewish command"
        }
        if (!attach(bar, params)) {
            onEditing(false)
            show()
            return
        }
        field = input
        input.requestFocus()
        input.postDelayed({ if (field === input) ime.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }, 130)
    }

    fun hide() {
        val editing = field
        field = null
        if (editing != null) ime.hideSoftInputFromWindow(editing.windowToken, 0)
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
        if (editing != null) onEditing(false)
    }
}
