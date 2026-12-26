package com.glidewish.app.session

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit

internal data class SessionTime(val started: Long, val seconds: Long)

internal object SessionHistory {
    private const val LIMIT = 10
    private fun prefs(context: Context) =
        context.getSharedPreferences("session_times", Context.MODE_PRIVATE)

    fun enabled(context: Context) = prefs(context).getBoolean("enabled", false)

    fun enable(context: Context, value: Boolean) {
        prefs(context).edit {
            putBoolean("enabled", value)
            if (!value) remove("times")
        }
    }

    fun clear(context: Context) = prefs(context).edit { remove("times") }

    fun decode(data: String): List<SessionTime> = data.lineSequence().mapNotNull { line ->
        val fields = line.split(',')
        if (fields.size != 2) return@mapNotNull null
        val start = fields.first().toLongOrNull() ?: return@mapNotNull null
        val seconds = fields.last().toLongOrNull() ?: return@mapNotNull null
        if (start <= 0 || seconds < 0) null else SessionTime(start, seconds)
    }.take(LIMIT).toList()

    fun recent(context: Context) = decode(prefs(context).getString("times", null).orEmpty())

    fun encode(times: List<SessionTime>) =
        times.take(LIMIT).joinToString("\n") { "${it.started},${it.seconds}" }

    fun record(context: Context, started: Long, elapsedStart: Long) {
        if (!enabled(context)) return
        val seconds = (SystemClock.elapsedRealtime() - elapsedStart).coerceAtLeast(0) / 1000
        val updated = encode(listOf(SessionTime(started, seconds)) + recent(context))
        prefs(context).edit { putString("times", updated) }
    }
}
