package com.glidewish.app.util

object Coordinates {
    fun clampNormalized(value: Float): Float = value.coerceIn(0f, 1000f)

    fun toPx(normalized: Float, sizePx: Int): Int {
        if (sizePx <= 0) return 0
        val fraction = clampNormalized(normalized) / 1000f
        return (fraction * sizePx).toInt().coerceIn(0, sizePx - 1)
    }
}
