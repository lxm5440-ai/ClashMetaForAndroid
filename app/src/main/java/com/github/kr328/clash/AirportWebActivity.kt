package com.github.kr328.clash

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Built-in airport website page.
 *
 * Login is remembered per profile: each Clash profile gets its own
 * WebView profile (separate cookies + DOM storage), so two profiles
 * never share one login and clearing login only clears this profile.
 * No account or password is stored or filled by the app; the user logs
 * in on the page itself (captcha included).
 */
class AirportWebActivity : Activity() {
    private lateinit var webView: WebView
    private var webProfile: Profile? = null
    private var profileKey: String = "default"

    private val cookieManager: CookieManager
        get() = webProfile?.cookieManager ?: CookieManager.getInstance()

    private val webStorage: WebStorage
        get() = webProfile?.webStorage ?: WebStorage.getInstance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isEmpty()) {
            finish()
            return
        }
        profileKey = intent.getStringExtra(EXTRA_PROFILE_KEY).orEmpty()
            .ifEmpty { "default" }
        val profileName = intent.getStringExtra(EXTRA_PROFILE_NAME).orEmpty()

        val dark = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val barBg = if (dark) Color.parseColor("#211C33") else Color.parseColor("#EDE7FF")
        val titleColor = if (dark) Color.WHITE else Color.parseColor("#2A1F6B")

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(barBg)
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(barBg)
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        bar.addView(TextView(this).apply {
            text = if (profileName.isEmpty()) "机场官网"
            else "$profileName · 官网"
            textSize = 16f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(titleColor)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply {
            text = "更新订阅"
            setOnClickListener {
                // One tap back home and refresh this profile's own link.
                setResult(
                    RESULT_OK,
                    Intent()
                        .putExtra(EXTRA_UPDATE_SUBSCRIPTION, true)
                        .putExtra(EXTRA_PROFILE_KEY, profileKey)
                )
                finish()
            }
        })
        bar.addView(Button(this).apply {
            text = "清除登录"
            setOnClickListener { confirmClearLogin() }
        })
        bar.addView(Button(this).apply {
            text = "关闭"
            setOnClickListener { finish() }
        })
        root.addView(
            bar,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
        }
        // Isolate login per profile before loading anything.
        webProfile = attachProfile(webView, profileKey)
        root.addView(
            webView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        setContentView(root)

        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)
        webView.loadUrl(url)
    }

    private fun attachProfile(view: WebView, key: String): Profile? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            return null
        }
        return try {
            val safe = key.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val profile = ProfileStore.getInstance()
                .getOrCreateProfile("clash-profile-$safe")
            WebViewCompat.setProfile(view, profile.name)
            profile
        } catch (e: Exception) {
            null
        }
    }

    override fun onPause() {
        cookieManager.flush()
        super.onPause()
    }

    override fun onDestroy() {
        cookieManager.flush()
        if (::webView.isInitialized) webView.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    private fun confirmClearLogin() {
        AlertDialog.Builder(this)
            .setTitle("清除这个配置的登录")
            .setMessage("只清当前配置的官网登录，其他配置不受影响。下次打开这个配置需要重新登录。")
            .setPositiveButton("清除") { _, _ ->
                cookieManager.removeAllCookies(null)
                cookieManager.flush()
                webStorage.deleteAllData()
                Toast.makeText(this, "已清除，下次打开需要重新登录", Toast.LENGTH_SHORT).show()
                webView.reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    companion object {
        const val EXTRA_URL = "airport_url"
        const val EXTRA_PROFILE_KEY = "airport_profile_key"
        const val EXTRA_PROFILE_NAME = "airport_profile_name"
        const val EXTRA_UPDATE_SUBSCRIPTION = "airport_update_subscription"
    }
}
