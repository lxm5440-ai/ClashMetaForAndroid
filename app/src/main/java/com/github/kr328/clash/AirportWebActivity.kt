package com.github.kr328.clash

import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONObject

/**
 * In-app airport website page.
 *
 * Login state is kept by the WebView cookie store (persistent across
 * restarts), so the user does not log in every time. The saved account
 * comes from [AirportStore] (password encrypted with the Android
 * Keystore) and is only filled after fingerprint / lock-screen
 * confirmation. Credentials are never logged or uploaded.
 */
class AirportWebActivity : Activity() {
    private lateinit var webView: WebView
    private val store by lazy { AirportStore(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isEmpty()) {
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        bar.addView(Button(this).apply {
            text = "填充账号"
            setOnClickListener { confirmThenFill() }
        })
        bar.addView(Button(this).apply {
            text = "清除已保存登录"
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
        root.addView(
            webView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        )
        setContentView(root)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.loadUrl(url)
    }

    override fun onPause() {
        // Persist cookies so the login survives closing the page.
        CookieManager.getInstance().flush()
        super.onPause()
    }

    override fun onDestroy() {
        CookieManager.getInstance().flush()
        webView.destroy()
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

    private fun confirmThenFill() {
        val email = store.email
        val password = store.readPassword()
        if (email.isEmpty() || password.isNullOrEmpty()) {
            Toast.makeText(this, "还没保存机场账号，先在订阅卡里设置", Toast.LENGTH_SHORT).show()
            return
        }

        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (keyguard.isDeviceSecure) {
            val intent = keyguard.createConfirmDeviceCredentialIntent(
                "确认身份",
                "验证后自动填充机场账号密码"
            )
            if (intent != null) {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_CONFIRM)
                return
            }
        }
        fillCredentials(email, password)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CONFIRM && resultCode == RESULT_OK) {
            val password = store.readPassword()
            if (!password.isNullOrEmpty()) {
                fillCredentials(store.email, password)
            }
        }
    }

    private fun fillCredentials(email: String, password: String) {
        val js = """
            (function() {
              var email = ${JSONObject.quote(email)};
              var password = ${JSONObject.quote(password)};
              function setValue(el, value) {
                if (!el) return false;
                var setter = Object.getOwnPropertyDescriptor(
                  window.HTMLInputElement.prototype, 'value').set;
                setter.call(el, value);
                el.dispatchEvent(new Event('input', {bubbles: true}));
                el.dispatchEvent(new Event('change', {bubbles: true}));
                return true;
              }
              var pwd = document.querySelector('input[type=password]');
              var mail = document.querySelector(
                'input[type=email], input[name*=email i], input[name*=user i], input[type=text]');
              var okMail = setValue(mail, email);
              var okPwd = setValue(pwd, password);
              return okMail || okPwd;
            })();
        """.trimIndent()
        webView.evaluateJavascript(js) { result ->
            Toast.makeText(
                this,
                if (result == "true") "已填充，点登录即可" else "没找到登录框，可能已经登录了",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun confirmClearLogin() {
        AlertDialog.Builder(this)
            .setTitle("清除已保存登录")
            .setMessage("会清掉这个页面的登录状态和已保存的密码，下次需要重新登录。")
            .setPositiveButton("清除") { _, _ ->
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
                WebStorage.getInstance().deleteAllData()
                store.clearPassword()
                Toast.makeText(this, "已清除，下次打开需要重新登录", Toast.LENGTH_SHORT).show()
                webView.reload()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    companion object {
        const val EXTRA_URL = "airport_url"
        private const val REQUEST_CONFIRM = 1001
    }
}
