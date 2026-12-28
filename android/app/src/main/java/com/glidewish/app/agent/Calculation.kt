package com.glidewish.app.agent

/** Only short, unambiguous arithmetic requests. Never take operands from model tool arguments. */
internal data class Calculation(val expression: String, val answer: String) {
    /** Enter the remaining digits of one operand together. Operators stay separate taps. */
    fun nextInput(formula: String, first: Boolean, clearRequested: Boolean): String? {
        val display = normalizeDisplay(formula)
        val key = nextKey(display, first, clearRequested) ?: return null
        if (!key.first().isDigit()) return key
        val offset = if (display == "0") 0 else display.length
        return expression.drop(offset).takeWhile { it.isDigit() }
    }

    fun nextKey(formula: String, first: Boolean, clearRequested: Boolean): String? {
        val current = formula.trim()
        if (current.isEmpty()) return if (first) next("") else null
        if (current == "0" && first) return next("")
        return next(current) ?: "clear".takeIf { first && clearRequested }
    }

    fun next(formula: String): String? {
        val prefix = normalizeDisplay(formula)
        if (!expression.startsWith(prefix)) return null
        return expression.getOrNull(prefix.length)?.toString() ?: "="
    }

    fun acceptsProposal(text: String, next: String): Boolean =
        (next.all(Char::isDigit) && text == next) || normalizeDisplay(text).removeSuffix("=") == expression

    companion object {
        fun normalizeDisplay(value: String) = value.filterNot { it.isWhitespace() || it == ',' }
            .replace('−', '-').replace('*', '×').replace('x', '×', ignoreCase = true)

        private val small = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ")
        private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(" ")
        private fun number(s: String): Long? {
            if (s.matches(Regex("[0-9]{1,9}"))) return s.toLongOrNull()
            val words = s.split(" ")
            if (words.size == 1 && s in small) return small.indexOf(s).toLong()
            val decade = tens.indexOf(words.first())
            if (decade < 0 || words.size > 2) return null
            val units = if (words.size == 1) 0 else small.indexOf(words.last()).takeIf { it in 1..9 } ?: return null
            return ((decade + 2) * 10 + units).toLong()
        }

        private val lead = Regex("""^(?:(?:please|open|the|calculator|app|and|then|use|its|buttons|to|calculate|add|what|is|clear|current|test|entry|on|in|do|can|you|give|me|result|of)\s+)*""")
        private val calculatorSuffix = Regex("""(?:\s+(?:in|on) (?:this|the) calculator(?: app)?)?(?:\s+(?:and|then) (?:press|tap) (?:the )?equals(?: button)?)$|\s+(?:in|on) (?:this|the) calculator(?: app)?$""")
        private val operation = Regex("""\s*(\+|-|−|×|\*|(?<![a-z])x(?![a-z])|\b(?:plus|minus|times|into|multiplied by|multiply by)\b)\s*""")
        fun isArithmetic(request: String): Boolean = parse(request) != null ||
            Regex("""(?i)\b(calculate|calculator|addition|subtract|multiply|multiplied)\b""").containsMatchIn(request) &&
            Regex("""(?i)\d|[+×=]|\b(plus|minus|times|add|multiply|multiplied|subtract)\b""").containsMatchIn(request)

        fun parse(request: String): Calculation? {
            val cleaned = request.lowercase().trim().trimEnd('.', '?', '!')
                .replace(Regex("""(?<=\d),(?=\d{3}(?:\D|$))"""), "")
                .replace(Regex("""(?<=[a-z])[.?!]"""), " ").replace(Regex("""[,\s]+"""), " ")
                .replace(Regex("(?<=[a-z])-(?=[a-z])"), " ").removeSuffix(" please")
            var text = cleaned.replaceFirst(lead, "").replace(calculatorSuffix, "")
            if (text.startsWith("multiply ")) {
                val parts = text.removePrefix("multiply ").split(Regex(""" (?:by|and) """))
                if (parts.size != 2) return null
                text = parts.joinToString(" × ")
            }
            if ("add " in cleaned && " and " in text) text = text.replace(" and ", "+")
            val op = operation.findAll(text).singleOrNull() ?: return null
            val a = number(text.take(op.range.first)) ?: return null
            val b = number(text.drop(op.range.last + 1)) ?: return null
            return when (op.groupValues[1]) {
                "+", "plus" -> Calculation("$a+$b", (a + b).toString())
                "-", "−", "minus" -> Calculation("$a-$b", (a - b).toString())
                else -> Calculation("$a×$b", (a * b).toString())
            }
        }
    }
}
