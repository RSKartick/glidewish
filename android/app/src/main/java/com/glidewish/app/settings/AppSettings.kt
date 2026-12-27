package com.glidewish.app.settings

import androidx.core.content.edit
import android.content.Context
import com.glidewish.app.agent.ChatConfirmation

object AppSettings {
    private const val PREFS = "glidewish_settings"
    private const val KEY_ALLOW_PRIVATE_BROWSING = "allow_private_browsing"
    private const val KEY_SHOW_POINTER = "show_pointer"
    private const val KEY_SHOW_CAPTIONS = "show_captions"
    private const val KEY_SPEAK_REPLIES = "speak_replies"
    private const val KEY_CONFIRM_CHAT = "confirm_chat_actions"
    private const val KEY_BLOCKED_APPS = "blocked_apps"
    private const val KEY_IDLE_TIMEOUT_MINUTES = "idle_timeout_minutes"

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

    fun confirmChat(context: Context) = prefs(context).getBoolean(KEY_CONFIRM_CHAT, ChatConfirmation.DEFAULT)

    fun setConfirmChat(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY_CONFIRM_CHAT, value) }
    }

    fun allowPrivateBrowsing(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ALLOW_PRIVATE_BROWSING, false)

    fun setAllowPrivateBrowsing(context: Context, value: Boolean) {
        prefs(context).edit { putBoolean(KEY_ALLOW_PRIVATE_BROWSING, value) }
    }

    /** Package names the user marked as private; always hidden and never opened by tools. */
    fun blockedApps(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_BLOCKED_APPS, emptySet())?.toSet().orEmpty()

    fun setBlockedApps(context: Context, packages: Set<String>) {
        prefs(context).edit { putStringSet(KEY_BLOCKED_APPS, packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()) }
    }

    /** End the session after this many minutes without user activity; 0 disables the timeout. */
    fun idleTimeoutMinutes(context: Context): Int =
        prefs(context).getInt(KEY_IDLE_TIMEOUT_MINUTES, 5).coerceIn(0, 120)

    fun setIdleTimeoutMinutes(context: Context, value: Int) {
        prefs(context).edit { putInt(KEY_IDLE_TIMEOUT_MINUTES, value.coerceIn(0, 120)) }
    }
}
