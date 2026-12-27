package com.glidewish.app.access

/** Conservative fallback for unlabeled image buttons on a complete arithmetic keypad. */
internal object ArithmeticKeys {
    private val symbols = buildMap {
        for (n in 0..9) put("digit_$n", n.toString())
        put("op_add", "+")
        put("eq", "=")
    }

    fun detect(ids: List<String>): Map<String, String> {
        val keys = ids.filter { it.substringAfterLast('/') in symbols }
        if (keys.size != symbols.size || keys.distinct().size != keys.size) return emptyMap()
        if (keys.map { it.substringBeforeLast('/', "") }.distinct().size != 1) return emptyMap()
        return keys.associateWith { symbols.getValue(it.substringAfterLast('/')) }
    }
}
