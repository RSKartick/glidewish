package com.glidewish.app.settings

import androidx.core.content.edit
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SecureStore {
    private const val PREFS = "glidewish_secure"
    private const val KEY_ALIAS = "glidewish_api_key"
    private const val VALUE_NAME = "gemini_api_key"
    private const val IV_NAME = "gemini_api_key_iv"

    private fun getOrCreateKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    fun normalizeApiKey(raw: String): String =
        raw.trim().trim('"', '\'', '`')
            .filterNot { it.isWhitespace() || it == '\u200B' || it == '\uFEFF' }

    fun saveApiKey(context: Context, value: String) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val trimmed = normalizeApiKey(value)
        if (trimmed.isEmpty()) {
            prefs.edit { remove(VALUE_NAME).remove(IV_NAME) }
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val ciphertext = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
        prefs.edit {
            putString(VALUE_NAME, Base64.encodeToString(ciphertext, Base64.NO_WRAP))
            putString(IV_NAME, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
        }
    }

    fun loadApiKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val ciphertext = prefs.getString(VALUE_NAME, null) ?: return ""
        val iv = prefs.getString(IV_NAME, null) ?: return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val spec = GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), spec)
            val plain = cipher.doFinal(Base64.decode(ciphertext, Base64.NO_WRAP))
            normalizeApiKey(String(plain, Charsets.UTF_8))
        } catch (_: Exception) {
            ""
        }
    }
}
