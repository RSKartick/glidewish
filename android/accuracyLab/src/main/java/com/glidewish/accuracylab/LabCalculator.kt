package com.glidewish.accuracylab

import java.math.BigDecimal
import java.math.MathContext

internal class LabCalculator {
    var formula = ""
        private set
    var result: String? = null
        private set

    fun press(key: String) {
        when (key) {
            "AC" -> { formula = ""; result = null }
            "⌫" -> { formula = formula.dropLast(1); result = null }
            "=" -> if (formula.isNotEmpty()) result = evaluate(formula) ?: "Error"
            in keys -> {
                val previous = result
                val input = if (previous == null) formula
                    else if (previous != "Error" && key in operators) previous else ""
                if (input.length < 100) {
                    formula = input + key
                    result = null
                }
            }
        }
    }

    companion object {
        private val operators = setOf("+", "−", "×", "÷", "%")
        private val keys = operators + ('0'..'9').map(Char::toString) + setOf(".", "(", ")")
        private val precision = MathContext.DECIMAL64

        fun evaluate(input: String): String? {
            if (input.isEmpty() || input.length > 100) return null
            return try {
                Parser(input.replace('−', '-')).parse().stripTrailingZeros().toPlainString()
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: ArithmeticException) {
                null
            }
        }
    }

    private class Parser(private val input: String) {
        private var position = 0

        fun parse(): BigDecimal {
            val value = sum()
            require(position == input.length)
            return value
        }

        private fun sum(): BigDecimal {
            var value = product()
            while (true) {
                value = when {
                    at('+') -> { position++; value.add(product(), precision) }
                    at('-') -> { position++; value.subtract(product(), precision) }
                    else -> return value
                }
            }
        }

        private fun product(): BigDecimal {
            var value = operand()
            while (true) {
                value = when {
                    at('×') -> { position++; value.multiply(operand(), precision) }
                    at('÷') -> { position++; value.divide(operand(), precision) }
                    else -> return value
                }
            }
        }

        private fun operand(): BigDecimal {
            if (at('-')) {
                position++
                return operand().negate(precision)
            }
            val value = if (at('(')) {
                position++
                val inner = sum()
                require(at(')'))
                position++
                inner
            } else {
                val start = position
                while (input.getOrNull(position)?.let { it in '0'..'9' || it == '.' } == true) position++
                require(start < position)
                BigDecimal(input.substring(start, position), precision)
            }
            if (!at('%')) return value
            position++
            return value.movePointLeft(2)
        }

        private fun at(char: Char) = input.getOrNull(position) == char
    }
}
