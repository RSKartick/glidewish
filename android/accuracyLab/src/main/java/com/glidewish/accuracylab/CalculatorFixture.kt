package com.glidewish.accuracylab

import android.app.Activity
import android.view.Gravity
import android.widget.TextView

internal class CalculatorFixture(activity: Activity, status: TextView, private val record: (String) -> Unit) {
    private val views = WorkflowViews(activity, status)
    private val calculator = LabCalculator()

    fun show() {
        val page = views.page("Calculator")
        val formula = views.label("0", 28f).apply { id = R.id.formula; gravity = Gravity.END }
        val result = views.label("", 34f).apply {
            id = R.id.result
            gravity = Gravity.END
            typeface = LabVisuals.heading
        }
        page.addView(views.card().apply {
            addView(formula)
            addView(result)
        })
        val rows = listOf(
            listOf("AC" to R.id.clr, "(" to R.id.op_open, ")" to R.id.op_close, "⌫" to R.id.backspace),
            listOf("7" to R.id.digit_7, "8" to R.id.digit_8, "9" to R.id.digit_9, "÷" to R.id.op_div),
            listOf("4" to R.id.digit_4, "5" to R.id.digit_5, "6" to R.id.digit_6, "×" to R.id.op_mul),
            listOf("1" to R.id.digit_1, "2" to R.id.digit_2, "3" to R.id.digit_3, "−" to R.id.op_sub),
            listOf("0" to R.id.digit_0, "." to R.id.op_decimal, "%" to R.id.op_percent, "+" to R.id.op_add),
        )
        fun press(key: String) {
            calculator.press(key)
            formula.text = calculator.formula.ifBlank { "0" }
            result.text = calculator.result.orEmpty()
            if (key == "=") record("calculator result=${calculator.result ?: "empty"}")
            if (key == "AC") record("calculator cleared")
        }
        for (row in rows) {
            page.addView(views.row(*row.map { (key, id) ->
                views.button(key) { press(key) }.apply { this.id = id }
            }.toTypedArray()))
        }
        page.addView(views.button("=") { press("=") }.apply { id = R.id.eq })
    }
}
