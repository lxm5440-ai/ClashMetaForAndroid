package com.github.kr328.clash

import android.content.Context
import java.security.KeyStore

/**
 * Per-profile airport website shortcut + subscription update log.
 *
 * The old airport account login (panel + email + password, one-click
 * login-and-update) was removed: panels commonly put a captcha in front
 * of the login API, and the single global account made two profiles end
 * up sharing one subscription link. Subscription updates now always use
 * each profile's own link. Any previously saved account data and its
 * keystore key are wiped on first use after the upgrade.
 */
class AirportStore(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("airport_account", Context.MODE_PRIVATE)

    init {
        purgeLegacyAccount()
    }

    private fun purgeLegacyAccount() {
        val editor = prefs.edit()
        var dirty = false
        for (key in listOf("url", "email", "pwd")) {
            if (prefs.contains(key)) {
                editor.remove(key)
                dirty = true
            }
        }
        if (dirty) editor.apply()
        try {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (store.containsAlias(LEGACY_ALIAS)) store.deleteEntry(LEGACY_ALIAS)
        } catch (e: Exception) {
            // Best effort only; the encrypted value is already gone.
        }
    }

    /**
     * Website shortcut bound to one profile, so switching profiles on the
     * home page switches the shortcut with it instead of sharing one.
     * A legacy global shortcut is adopted by the first real profile that
     * asks for it, then cleared so it cannot leak into other profiles.
     */
    fun siteFor(profileKey: String): String {
        val own = prefs.getString("site_url_$profileKey", "") ?: ""
        if (own.isNotEmpty()) return own
        val legacy = prefs.getString("site_url", "") ?: ""
        if (legacy.isNotEmpty() && profileKey != "default") {
            prefs.edit()
                .putString("site_url_$profileKey", legacy)
                .remove("site_url")
                .apply()
            return legacy
        }
        return ""
    }

    fun setSiteFor(profileKey: String, url: String) {
        val editor = prefs.edit()
        if (url.isEmpty()) editor.remove("site_url_$profileKey")
        else editor.putString("site_url_$profileKey", url)
        editor.apply()
    }

    fun siteNameFor(profileKey: String): String =
        prefs.getString("site_name_$profileKey", "") ?: ""

    fun setSiteNameFor(profileKey: String, name: String) {
        val editor = prefs.edit()
        if (name.isEmpty()) editor.remove("site_name_$profileKey")
        else editor.putString("site_name_$profileKey", name)
        editor.apply()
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

    companion object {
        private const val LEGACY_ALIAS = "clash_airport_account"
    }
}
