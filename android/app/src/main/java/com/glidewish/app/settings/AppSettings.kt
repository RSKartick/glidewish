package com.glidewish.app.settings

import androidx.core.content.edit
import android.content.Context

object AppSettings {
    private const val PREFS = "glidewish_settings"
    private const val KEY_ALLOW_PRIVATE_BROWSING = "allow_private_browsing"
    private const val KEY_CONFIRM_RISKY_ACTIONS = "confirm_risky_actions"
    private const val KEY_SHOW_POINTER = "show_pointer"
    private const val KEY_SHOW_CAPTIONS = "show_captions"
    private const val KEY_SPEAK_REPLIES = "speak_replies"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun showPointer(context: Context) = prefs(context).getBoolean(KEY_SHOW_POINTER, true)

    fun setShowPointer(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY_SHOW_POINTER, value) }
    }

    /** Show small live captions of the assistant's short replies over other apps (needs overlay permission). */
    fun showCaptions(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_CAPTIONS, true)

    fun setShowCaptions(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY_SHOW_CAPTIONS, value) }
    }

    /** Speak replies out loud. When off, audio replies are discarded (silent mode). */
    fun speakReplies(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SPEAK_REPLIES, true)

    fun setSpeakReplies(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY_SPEAK_REPLIES, value) }
    }

    fun allowPrivateBrowsing(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ALLOW_PRIVATE_BROWSING, false)

    fun setAllowPrivateBrowsing(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY_ALLOW_PRIVATE_BROWSING, value) }
    }

    fun confirmRiskyActions(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CONFIRM_RISKY_ACTIONS, true)

    fun setConfirmRiskyActions(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY_CONFIRM_RISKY_ACTIONS, value) }
    }
}
