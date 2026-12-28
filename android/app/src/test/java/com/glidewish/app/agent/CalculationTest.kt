package com.glidewish.app.agent

import org.junit.Assert.*
import org.junit.Test

class CalculationTest {
    @Test fun entersWholeOperandsWithoutReplacingTheOperator() {
        val task = requireNotNull(Calculation.parse("ten multiplied by ten"))
        assertEquals("10", task.nextInput("0", true, false))
        assertEquals("×", task.nextInput("10", false, false))
        assertEquals("10", task.nextInput("10 ×", false, false))
        assertEquals("=", task.nextInput("10x10", false, false))
        assertNull(task.nextInput("100", false, false))
        assertNull(task.nextInput("0", false, false))
        val sum = requireNotNull(Calculation.parse("120 + 305"))
        assertEquals("120", sum.nextInput("", true, false))
        assertEquals("+", sum.nextInput("120", false, false))
        assertEquals("305", sum.nextInput("120+", false, false))
        assertEquals("05", sum.nextInput("120+3", true, false))
        assertNull(sum.nextInput("120+4", false, true))
    }
    @Test fun multiplyTenPreservesBothZerosAcrossTranscriptionFormats() {
        val task = Calculation("10×10", "100")
        for (request in listOf("ten multiplied by ten", "10x10", "10 X 10", "10 × 10",
            "multiply ten by ten", "do ten multiply by ten", "multiply 10 and 10",
            "open calculator and multiply 10 by 10", "10 into 10", "10*10")) {
            assertEquals(request, task, Calculation.parse(request))
        }
        val steps = mapOf("" to "1", "0" to "1", "1" to "0", "10" to "×",
            "10×" to "1", "10 x 1" to "0", "10*10" to "=")
        for ((display, key) in steps) {
            assertEquals(key, task.nextKey(display, true, false))
        }
        assertNull(task.nextKey("0", false, true))
        assertNull(task.nextKey("", false, false))
        assertNull(Calculation.parse("text 10x10 to Alex"))
        assertNull(Calculation.parse("multiply 10 by 10 by 2"))
    }
    @Test fun entersFourDigitOperandAndChecksResult() {
        for (request in listOf("1250 x 4", "calculate 1,250 × 4", "calculate 1250 x 4 in this calculator and press equals")) {
            val task = requireNotNull(Calculation.parse(request))
            assertEquals("1250", task.nextInput("0", true, false))
            assertEquals("×", task.nextInput("1,250", false, false))
            assertEquals("4", task.nextInput("1250×", false, false))
            assertEquals("=", task.nextInput("1,250 × 4", false, false))
            assertEquals("5000", task.answer)
        }
    }

    @Test fun aProposedExpressionRunsOnlyTheCalculationParsedFromTheUserRequest() {
        val task = requireNotNull(Calculation.parse("calculate 1000 x 4"))
        assertTrue(task.acceptsProposal("1000*4", "1000"))
        assertTrue(task.acceptsProposal("1,000 × 4=", "clear"))
        assertTrue(task.acceptsProposal("1000", "1000"))
        assertFalse(task.acceptsProposal("1000*44", "1000"))
        assertFalse(task.acceptsProposal("1000", "clear"))
    }

    @Test fun multiplicationTakesTwoWholeNumbersAndTwoButtons() {
        for (a in 1..99) for (b in 1..99) {
            val task = requireNotNull(Calculation.parse("${a}x$b"))
            val input = "$a×$b"
            assertEquals((a * b).toString(), task.answer)
            assertEquals(a.toString(), task.nextInput("", true, false))
            assertEquals("×", task.nextInput(a.toString(), false, false))
            assertEquals(b.toString(), task.nextInput("$a×", false, false))
            assertEquals("=", task.nextInput(input, false, false))
        }
    }
    @Test fun neverClearBlankOrRestartAfterProgress() {
        val calculation = requireNotNull(Calculation.parse("Open calculator, clear the current entry, and calculate 37 plus 25."))
        assertEquals("3", calculation.nextKey("0", true, true))
        assertEquals("3", calculation.nextKey("", true, true))
        assertEquals("+", calculation.nextKey("37", true, true))
        assertEquals("2", calculation.nextKey("37+", false, true))
        assertEquals("5", calculation.nextKey("37+2", false, true))
        assertNull(calculation.nextKey("37+22", false, true))
        assertNull(calculation.nextKey("377", false, true))
        assertNull(calculation.nextKey("377", true, false))
        assertEquals("clear", calculation.nextKey("377", true, true))
    }

    @Test fun progressComesFromVisibleFormula() {
        val task = requireNotNull(Calculation.parse("Open Calculator and add thirty seven plus twenty five."))
        assertEquals("37+25", task.expression)
        assertEquals("62", task.answer)
        assertEquals("+", task.next("37"))
        assertEquals("2", task.next("37 +"))
        assertEquals("=", task.next("37+25"))
        assertNull(task.next("377"))
        assertEquals(task, Calculation.parse("calculate 37 + 25"))
        assertEquals(task, Calculation.parse("Open Calculator. Clear the current entry and calculate 37 plus 25."))
        assertEquals(task, Calculation.parse("Open the calculator app, and add 37 and 25 please."))
        assertTrue(Calculation.isArithmetic("Please calculate thirty seven plus twenty five"))
        assertTrue(Calculation.isArithmetic("37+25"))
        assertFalse(Calculation.isArithmetic("open calculator history"))
        assertFalse(Calculation.isArithmetic("open notes and type 37+25"))
    }

    @Test fun rejectsAmbiguousOrUnrelatedInput() {
        for (s in listOf("37", "1234567890+25", "do not calculate 37 plus 25", "text 37+25 to Sam",
            "37+25+12", "37.5+25", "37 plus 25 then call", "clear", "1-2+3")) assertNull(s, Calculation.parse(s))
        assertEquals("108", Calculation.parse("calculate 12 times 9")?.answer)
        assertEquals("8", Calculation.parse("calculate 19 minus 11")?.answer)
    }
}
