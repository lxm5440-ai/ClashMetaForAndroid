package com.github.kr328.clash

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores the airport panel address and login. The password is encrypted with an
 * AES key that lives in the Android Keystore, so it never sits on disk in plain text.
 */
class AirportStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("airport_account", Context.MODE_PRIVATE)

    var panelUrl: String
        get() = prefs.getString("url", "") ?: ""
        set(value) {
            prefs.edit().putString("url", value).apply()
        }

    /** Airport website shortcut, filled by the user, stored only on this phone. */
    var siteUrl: String
        get() = prefs.getString("site_url", "") ?: ""
        set(value) {
            prefs.edit().putString("site_url", value).apply()
        }

    /** Each profile (config) binds its own airport website + display name. */
    fun siteFor(profileKey: String): String {
        val own = prefs.getString("site_" + profileKey, null)
        if (own != null) return own

        // One-time migration: the old single site belongs to the first profile seen.
        val legacy = siteUrl
        if (legacy.isNotEmpty()) {
            prefs.edit().putString("site_" + profileKey, legacy).remove("site_url").apply()
            return legacy
        }
        return ""
    }

    fun setSiteFor(profileKey: String, url: String) {
        prefs.edit().putString("site_" + profileKey, url).apply()
    }

    fun siteNameFor(profileKey: String): String =
        prefs.getString("site_name_" + profileKey, "") ?: ""

    fun setSiteNameFor(profileKey: String, name: String) {
        prefs.edit().putString("site_name_" + profileKey, name).apply()
    }

    var email: String
        get() = prefs.getString("email", "") ?: ""
        set(value) {
            prefs.edit().putString("email", value).apply()
        }

    var lastAuto: Long
        get() = prefs.getLong("last_auto", 0L)
        set(value) {
            prefs.edit().putLong("last_auto", value).apply()
        }

    var autoDaily: Boolean
        get() = prefs.getBoolean("auto_daily", true)
        set(value) {
            prefs.edit().putBoolean("auto_daily", value).apply()
        }

    fun appendUpdateLog(message: String) {
        val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        val old = prefs.getString("update_log", "") ?: ""
        val lines = (listOf("[$time] $message") + old.lines().filter { it.isNotBlank() }).take(30)
        prefs.edit().putString("update_log", lines.joinToString("\n")).apply()
    }

    fun readUpdateLog(): String = prefs.getString("update_log", "") ?: ""

    fun hasPassword(): Boolean = readPassword() != null

    fun savePassword(plain: String) {
        prefs.edit().putString("pwd", encrypt(plain)).apply()
    }

    fun clearPassword() {
        prefs.edit().remove("pwd").apply()
    }

    fun readPassword(): String? {
        val saved = prefs.getString("pwd", null) ?: return null

        return try {
            decrypt(saved)
        } catch (e: Exception) {
            null
        }
    }

    private fun key(): SecretKey {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            throw UnsupportedOperationException("Android 6.0 or later is required")
        }

        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(ALIAS, null) as? SecretKey

        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")

        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )

        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")

        cipher.init(Cipher.ENCRYPT_MODE, key())

        val iv = cipher.iv
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))

        return Base64.encodeToString(iv + data, Base64.NO_WRAP)
    }

    private fun decrypt(saved: String): String {
        val all = Base64.decode(saved, Base64.NO_WRAP)
        val iv = all.copyOfRange(0, 12)
        val data = all.copyOfRange(12, all.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")

        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))

        return String(cipher.doFinal(data), Charsets.UTF_8)
    }

    companion object {
        private const val ALIAS = "clash_airport_account"
    }
}
