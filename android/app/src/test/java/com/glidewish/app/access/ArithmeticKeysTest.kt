package com.glidewish.app.access

import org.junit.Assert.*
import org.junit.Test

class ArithmeticKeysTest {
    private val digits = (0..9).map { "demo:id/digit_$it" }
    private val operators = listOf("demo:id/op_add", "demo:id/eq")

    @Test fun completeKeypadMakesUnnamedDigitsAddressable() {
        val keys = ArithmeticKeys.detect(digits + operators)
        assertEquals("3", keys["demo:id/digit_3"])
        assertEquals("=", keys["demo:id/eq"])
        assertEquals("+", keys["demo:id/op_add"])
        assertNull(keys["demo:id/clear"])
    }

    @Test fun otherKeypadsAndPartialLayoutsAreIgnored() {
        assertTrue(ArithmeticKeys.detect(digits).isEmpty())
        assertTrue(ArithmeticKeys.detect(digits.drop(1) + operators).isEmpty())
        assertTrue(ArithmeticKeys.detect(digits + operators + digits.first()).isEmpty())
        assertTrue(ArithmeticKeys.detect(digits + listOf("other:id/op_add", "other:id/eq")).isEmpty())
    }
}
