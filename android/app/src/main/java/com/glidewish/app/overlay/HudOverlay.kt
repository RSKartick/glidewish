package com.glidewish.app.overlay

import android.view.ViewConfiguration
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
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
    private val onPause: ((Boolean) -> Unit)? = null,
) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val ime = context.getSystemService(InputMethodManager::class.java)
    private var view: LinearLayout? = null
    private var field: EditText? = null
    private var statusView: TextView? = null
    private var glyph: View? = null
    private var status = "Connecting…"
    private var muted = false
    private var paused = false
    private fun dp(n: Int) = (context.resources.displayMetrics.density * n).toInt()
    private var right = dp(6)
    private var top = dp(36)
    private val mint = 0xff74f5d2.toInt()
    private val coral = 0xffff8e88.toInt()
    private fun controlWidth() = minOf(dp(174), context.resources.displayMetrics.widthPixels)

    fun setStatus(message: String) {
        val model = when {
            message.startsWith("Private screen") -> "Private screen"
            message.startsWith("Checking privacy") -> "Checking privacy"
            message.contains("confirm", true) || message.startsWith("Review") || message.startsWith("Listening for") -> "Awaiting reply"
            message.startsWith("Mic muted") -> "Mic muted"
            message.startsWith("Paused") -> "Paused"
            message.startsWith("Interrupted") -> "Listening"
            else -> message.removeSuffix("…")
        }
        if (status == model) return
        status = model
        statusView?.text = status
        glyph?.background?.setTint(statusColor())
    }

    private fun statusColor() = when (status) {
        "Private screen", "Paused", "Mic muted", "Awaiting reply" -> coral
        "Listening" -> mint
        else -> 0xffa4beff.toInt()
    }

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

    internal fun bounds(): Area? {
        val v = view ?: return null
        val xy = IntArray(2)
        v.getLocationOnScreen(xy)
        return Area(xy[0] - dp(6), xy[1] - dp(6), xy[0] + v.width + dp(6), xy[1] + v.height + dp(6))
    }

    private fun floatingParams(width: Int, height: Int) = LayoutParams(width, height,
        LayoutParams.TYPE_APPLICATION_OVERLAY, LayoutParams.FLAG_NOT_FOCUSABLE or
            LayoutParams.FLAG_NOT_TOUCH_MODAL or LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT).apply {
        gravity = Gravity.TOP or Gravity.END
        x = right
        y = top
        title = "Glidewish controls"
    }

    internal fun avoid(target: Area?) {
        if (target == null) return
        val display = context.resources.displayMetrics
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val width = controlWidth()
        val x = if (rtl) right else display.widthPixels - width - right
        if (Area(x, top, x + width, top + dp(44)).overlap(target) > 0) {
            right = if (right < (display.widthPixels - width) / 2)
                (display.widthPixels - width - dp(6)).coerceAtLeast(0) else dp(6)
        }
    }

    fun show(): Boolean {
        if (!Settings.canDrawOverlays(context)) return false
        if (view != null) return true
        val width = controlWidth()
        val height = dp(44)
        val lp = floatingParams(width, height)
        val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val stop = object : LinearLayout(context) {
            private val slop = ViewConfiguration.get(context).scaledTouchSlop
            private var downX = 0f
            private var downY = 0f
            private var initialX = 0
            private var initialY = 0
            private var dragging = false
            private var held = false
            private val hold = Runnable {
                if (isAttachedToWindow && !dragging) {
                    held = true
                    performLongClick()
                }
            }

            override fun onDetachedFromWindow() {
                removeCallbacks(hold)
                super.onDetachedFromWindow()
            }

            fun position(x: Int, y: Int) {
                val display = resources.displayMetrics
                right = x.coerceIn(0, (display.widthPixels - width).coerceAtLeast(0))
                top = y.coerceIn(dp(26), (display.heightPixels - height - dp(28)).coerceAtLeast(dp(26)))
                lp.x = right
                lp.y = top
                if (isAttachedToWindow) runCatching { wm.updateViewLayout(this, lp) }
            }

            override fun performClick(): Boolean = super.performClick()

            override fun onTouchEvent(event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX
                        downY = event.rawY
                        initialX = right
                        initialY = top
                        dragging = false
                        held = false
                        postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downX
                        val dy = event.rawY - downY
                        if (!dragging && dx * dx + dy * dy > slop * slop) {
                            dragging = true
                            removeCallbacks(hold)
                        }
                        if (dragging && !held) position(initialX + (if (rtl) dx else -dx).toInt(), initialY + dy.toInt())
                    }
                    MotionEvent.ACTION_UP -> {
                        removeCallbacks(hold)
                        val stopSide = if (rtl) event.x < dp(44) else event.x >= width - dp(44)
                        if (!dragging && !held && isAttachedToWindow && stopSide) performClick()
                    }
                    MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
                }
                return true
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(10), 0, 0, 0)
            contentDescription = if (paused) "Stop paused session. Hold to resume or type."
                else "Stop session. Hold for pause, microphone and typing controls."
            background = GradientDrawable().apply {
                cornerRadius = dp(22).toFloat()
                setColor(0xc4121c2b.toInt())
                setStroke(dp(1).coerceAtLeast(1), 0x557e95ba)
            }
            glyph = View(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(statusColor())
                }
                rotation = 45f
            }.also { addView(it, LinearLayout.LayoutParams(dp(9), dp(9))) }
            statusView = TextView(context).apply {
                text = status
                textSize = 12f
                setTextColor(Color.WHITE)
                setPaddingRelative(dp(8), 0, 0, 0)
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
            }.also { addView(it, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)) }
            addView(TextView(context).apply {
                text = "■"
                gravity = Gravity.CENTER
                textSize = 13f
                setTextColor(Color.WHITE)
            }, LinearLayout.LayoutParams(dp(44), height))
            setOnClickListener { onStop() }
            setOnLongClickListener { showTools(); true }
            position(right, top)
        }
        return attach(stop, lp)
    }

    private fun showTools() {
        hide()
        val bar = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(0xf0101722.toInt())
                setStroke(dp(1), 0x6674f5d2)
            }
        }
        fun collapse() { hide(); show() }
        bar.addView(button("×", "Collapse controls", Color.WHITE, ::collapse))
        onPause?.let { pause ->
            bar.addView(button(if (paused) "▶" else "Ⅱ", if (paused) "Resume session" else "Pause session", mint) {
                pause(!paused)
                collapse()
            })
        }
        bar.addView(button(if (muted) "Muted" else "Mic", if (muted) "Unmute" else "Mute",
            if (muted) coral else mint) {
            muted = !muted
            onMute(muted)
            collapse()
        })
        bar.addView(button("Aa", "Type a command", Color.WHITE) {
            if (canEdit()) edit() else Toast.makeText(context, "Wait for this step to finish", Toast.LENGTH_SHORT).show()
        })
        bar.addView(button("■", "Stop session", coral, onStop))
        val lp = floatingParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        lp.x = minOf(right, (context.resources.displayMetrics.widthPixels - dp(270)).coerceAtLeast(0))
        if (attach(bar, lp)) {
            bar.postDelayed({ if (view === bar) collapse() }, 5000L)
        } else show()
    }

    fun setPaused(value: Boolean) {
        if (paused == value) return
        paused = value
        if (view != null && field == null) {
            hide()
            show()
        }
    }

    private fun attach(bar: LinearLayout, params: LayoutParams): Boolean = try {
        wm.addView(bar, params)
        view = bar
        true
    } catch (_: Exception) { false }

    internal fun showApproval(detail: String, answer: (Boolean) -> Unit): Boolean {
        hide()
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xff101722.toInt())
                setStroke(dp(1), 0x6674f5d2)
            }
        }
        card.addView(TextView(context).apply {
            text = detail
            textSize = 14f
            setTextColor(Color.WHITE)
        })
        card.addView(LinearLayout(context).apply {
            addView(button("Deny", "Deny this action", coral) { answer(false) }.apply { filterTouchesWhenObscured = true })
            addView(button("Approve", "Approve this action", mint) { answer(true) }.apply { filterTouchesWhenObscured = true })
            addView(button("Stop", "Stop session", coral, onStop))
        })
        val params = floatingParams(minOf(dp(420), context.resources.displayMetrics.widthPixels - dp(16)), LayoutParams.WRAP_CONTENT)
        params.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        params.x = 0
        params.y = dp(44)
        params.flags = params.flags or LayoutParams.FLAG_SECURE
        params.title = "Glidewish approval"
        return attach(card, params).also { if (!it) show() }
    }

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
        @Suppress("DEPRECATION") // Preserve implicit keyboard behavior on older Android versions.
        val flags = if (android.os.Build.VERSION.SDK_INT >= 37) 0 else InputMethodManager.SHOW_IMPLICIT
        input.postDelayed({ if (field === input) ime.showSoftInput(input, flags) }, 130)
    }

    fun hide() {
        val editing = field
        field = null
        statusView = null
        glyph = null
        if (editing != null) ime.hideSoftInputFromWindow(editing.windowToken, 0)
        view?.let { runCatching { wm.removeViewImmediate(it) } }
        view = null
        if (editing != null) onEditing(false)
    }
}
