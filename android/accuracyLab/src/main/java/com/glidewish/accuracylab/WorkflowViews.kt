package com.glidewish.accuracylab

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

// The lab uses stable labels so the scripted tasks can refer to them by name.
@SuppressLint("SetTextI18n")
internal class WorkflowViews(
    private val activity: Activity,
    private val status: TextView,
    private val skin: LabSkin = LabSkin.HOME,
) {
    private val inset = dp(14)

    fun page(title: String, footer: View? = null, headerArt: View? = null, scrollable: Boolean = true): LinearLayout {
        val body = column().apply { setPadding(inset, dp(8), inset, inset) }
        val content = if (scrollable) ScrollView(activity).apply { isFillViewport = true; addView(body) } else body
        (status.parent as? ViewGroup)?.removeView(status)
        status.apply {
            setTextColor(skin.accent)
            textSize = 11f
            maxLines = 2
            setPadding(inset, dp(4), inset, dp(5))
            setBackgroundColor(skin.tint)
        }
        val toolbar = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(inset, dp(10), inset, dp(10))
            setBackgroundColor(skin.accent)
            addView(headerArt ?: LabVisuals.icon(activity, skin.icon, Color.WHITE, 0x29ffffff),
                LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(label(title, 22f).apply {
                typeface = LabVisuals.heading
                setTextColor(Color.WHITE)
                setPadding(dp(12), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        activity.setContentView(column().apply {
            isFocusableInTouchMode = true
            setBackgroundColor(skin.canvas)
            if (Build.VERSION.SDK_INT >= 35) {
                setOnApplyWindowInsetsListener { view, insets ->
                    val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    val keyboard = insets.getInsets(WindowInsets.Type.ime())
                    view.setPadding(safe.left, safe.top, safe.right, maxOf(safe.bottom, keyboard.bottom))
                    insets
                }
            }
            addView(toolbar)
            addView(status)
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            footer?.let {
                it.setBackgroundColor(Color.WHITE)
                it.elevation = dp(5).toFloat()
                it.setPadding(inset, dp(6), inset, dp(5))
                addView(it)
            }
            requestFocus()
        })
        return body
    }

    fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    fun row(vararg views: View) = LinearLayout(activity).apply {
        for (view in views) addView(view, LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = if (view === views.last()) 0 else dp(6)
        })
    }

    fun label(text: String, size: Float = 16f) = TextView(activity).apply {
        this.text = text
        textSize = size
        setTextColor(LabVisuals.ink)
        setPadding(0, inset / 2, 0, inset / 2)
    }

    fun button(text: String, action: () -> Unit) = Button(activity).apply {
        val primary = text in primaryActions || text.startsWith("Pay ")
        this.text = text
        isAllCaps = false
        typeface = LabVisuals.heading
        textSize = 14f
        minHeight = dp(42)
        minimumHeight = dp(42)
        background = LabVisuals.pressable(activity, if (primary) skin.accent else skin.tint, 13)
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(if (primary) 0xffd0d9e1.toInt() else 0xff697784.toInt(), if (primary) Color.WHITE else skin.accent),
        ))
        setPadding(dp(8), dp(7), dp(8), dp(7))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5); bottomMargin = dp(5) }
        setOnClickListener { action() }
    }

    fun tile(
        title: String, subtitle: String, art: View? = null, icon: LabIcon = skin.icon,
        note: String? = null, artworkSize: Int = 46, emphasized: Boolean = false, action: () -> Unit,
    ) = LinearLayout(activity).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(10), dp(11), dp(10))
        minimumHeight = dp(66)
        background = LabVisuals.pressable(activity, if (emphasized) skin.tint else Color.WHITE, 17, LabVisuals.border)
        elevation = dp(1).toFloat()
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5); bottomMargin = dp(5) }
        addView(art ?: LabVisuals.icon(activity, icon, skin.accent, skin.tint),
            LinearLayout.LayoutParams(dp(artworkSize), dp(artworkSize)))
        addView(column().apply {
            addView(label(title, 16f).apply {
                typeface = LabVisuals.heading
                setPadding(0, 0, 0, dp(3))
            })
            addView(label(subtitle, 13f).apply {
                setTextColor(LabVisuals.secondary)
                setPadding(0, 0, 0, 0)
            })
            note?.let {
                addView(label(it, 12f).apply {
                    typeface = LabVisuals.heading
                    setTextColor(skin.accent)
                    setPadding(0, dp(4), 0, 0)
                })
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(11); marginEnd = dp(5) })
        addView(LabVisuals.icon(activity, LabIcon.CHEVRON, skin.accent),
            LinearLayout.LayoutParams(dp(20), dp(24)))
        isFocusable = true
        contentDescription = listOfNotNull(title, subtitle, note).joinToString("\n")
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        setOnClickListener { action() }
    }

    fun card(color: Int = Color.WHITE) = column().apply {
        setPadding(dp(12), dp(8), dp(12), dp(8))
        background = LabVisuals.surface(activity, color, 16, LabVisuals.border)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5); bottomMargin = dp(5) }
    }

    fun bubble(text: String, outgoing: Boolean): TextView = label(text, 15f).apply {
        background = LabVisuals.pressable(activity, if (outgoing) skin.tint else Color.WHITE, 16, LabVisuals.border)
        setPadding(dp(13), dp(9), dp(13), dp(10))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            gravity = if (outgoing) Gravity.END else Gravity.START
            topMargin = dp(5)
            bottomMargin = dp(5)
            marginStart = if (outgoing) dp(34) else 0
            marginEnd = if (outgoing) 0 else dp(34)
        }
    }

    fun input(hint: String, initial: String = "", multiline: Boolean = false, email: Boolean = false) =
        EditText(activity).apply {
            this.hint = hint
            setSingleLine(!multiline)
            inputType = InputType.TYPE_CLASS_TEXT or when {
                multiline -> InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                email -> InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
                else -> InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            }
            filters = arrayOf(InputFilter.LengthFilter(if (multiline) 1200 else 120))
            setTextColor(LabVisuals.ink)
            setHintTextColor(LabVisuals.secondary)
            background = LabVisuals.surface(activity, Color.WHITE, 13, LabVisuals.border)
            minHeight = dp(46)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setText(initial)
            if (multiline) maxLines = 4
        }

    fun watch(field: EditText, changed: (String) -> Unit) {
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                changed(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    fun search(container: LinearLayout, hint: String, initial: String = "", submit: (String) -> Unit) {
        val field = input(hint, initial).apply { imeOptions = EditorInfo.IME_ACTION_SEARCH }
        fun performSearch() {
            hideKeyboard(field)
            submit(field.text.toString().trim())
        }
        field.setOnEditorActionListener { _, action, event ->
            when {
                event?.keyCode == KeyEvent.KEYCODE_ENTER -> {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) performSearch()
                    true
                }
                action == EditorInfo.IME_ACTION_SEARCH -> {
                    performSearch()
                    true
                }
                else -> false
            }
        }
        container.addView(LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
            addView(LabVisuals.icon(activity, LabIcon.SEARCH, skin.accent, skin.tint),
                LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(field, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(6); marginEnd = dp(6) })
            addView(button("Search", ::performSearch), LinearLayout.LayoutParams(-2, -2))
        })
    }

    fun hideKeyboard(view: View) {
        activity.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
    }

    fun choose(title: String, options: List<String>, selected: (Int) -> Unit) {
        AlertDialog.Builder(activity).setTitle(title).setItems(options.toTypedArray()) { _, index ->
            selected(index)
        }.setNegativeButton("Cancel", null).show()
    }

    fun confirm(title: String, message: String, action: String, confirmed: () -> Unit) {
        AlertDialog.Builder(activity).setTitle(title).setMessage(message)
            .setPositiveButton(action) { _, _ -> confirmed() }
            .setNegativeButton("Cancel", null).show()
    }

    fun dp(value: Int) = LabVisuals.dp(activity, value)

    private companion object {
        val primaryActions = setOf("Add to cart", "Continue to payment", "Install", "Review order", "Search", "Send", "Update")
    }
}
