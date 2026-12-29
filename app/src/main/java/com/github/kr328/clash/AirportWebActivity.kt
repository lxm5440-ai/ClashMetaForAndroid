package com.github.kr328.clash

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.http.SslError
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/**
 * Built-in airport website page, login remembered per Clash profile.
 * Blank fixes v2.11.59: profile attached before settings/navigation,
 * full SPA settings, system default UA (Cloudflare check), progress + error/retry UI,
 * delayed blank check (SPA renders after load), one auto retry,
 * script/SSL/render errors shown. Without WebView multi-profile the
 * global login is wiped whenever another Clash profile opens it.
 */
class AirportWebActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var status: TextView
    private var webProfile: Profile? = null
    private var profileKey: String = "default"
    private var targetUrl: String = ""
    private var retriedBlank = false
    private var lastScriptError = ""
    private var loadFailed = false
    private var popup: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val cookieManager: CookieManager
        get() = webProfile?.cookieManager ?: CookieManager.getInstance()
    private val webStorage: WebStorage
        get() = webProfile?.webStorage ?: WebStorage.getInstance()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        targetUrl = normalize(intent.getStringExtra(EXTRA_URL).orEmpty())
        if (targetUrl.isEmpty()) { finish(); return }
        profileKey = intent.getStringExtra(EXTRA_PROFILE_KEY).orEmpty().ifEmpty { "default" }
        val profileName = intent.getStringExtra(EXTRA_PROFILE_NAME).orEmpty()
        val dark = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val barBg = if (dark) Color.parseColor("#211C33") else Color.parseColor("#EDE7FF")
        val titleColor = if (dark) Color.WHITE else Color.parseColor("#2A1F6B")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(barBg)
            val pad = (12 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        bar.addView(TextView(this).apply {
            text = if (profileName.isEmpty()) "机场官网" else "$profileName · 官网"
            textSize = 16f; maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(titleColor)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        actions.addView(Button(this).apply {
            text = "刷新"
            setOnClickListener { retriedBlank = false; showStatus("正在打开官网…"); webView.loadUrl(webView.url ?: targetUrl) }
        }, weighted())
        actions.addView(Button(this).apply {
            text = "更新订阅"
            setOnClickListener {
                setResult(RESULT_OK, Intent()
                    .putExtra(EXTRA_UPDATE_SUBSCRIPTION, true)
                    .putExtra(EXTRA_PROFILE_KEY, profileKey))
                finish()
            }
        }, weighted())
        actions.addView(Button(this).apply {
            text = "清除登录"
            setOnClickListener { confirmClearLogin() }
        }, weighted())
        actions.addView(Button(this).apply {
            text = "浏览器打开"
            setOnClickListener {
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                } catch (e: Exception) {
                    Toast.makeText(this@AirportWebActivity, "没有可用的浏览器", Toast.LENGTH_SHORT).show()
                }
            }
        }, weighted())
        bar.addView(actions)
        root.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = 0
        }
        root.addView(progressBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        status = TextView(this).apply {
            text = "正在打开官网…"; textSize = 14f
            setTextColor(Color.DKGRAY); gravity = Gravity.CENTER
            val pad = (10 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        root.addView(status, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        webView = WebView(this)
        webProfile = attachProfile(webView, profileKey)
        webView.apply {
            setBackgroundColor(Color.WHITE)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                allowContentAccess = true
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                }
                override fun onConsoleMessage(message: ConsoleMessage?): Boolean {
                    if (message?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                        lastScriptError = message.message().take(120)
                    }
                    return false
                }
                override fun onCreateWindow(view: WebView?, isDialog: Boolean,
                    isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    popup?.destroy()
                    val child = WebView(this@AirportWebActivity)
                    attachProfile(child, profileKey)
                    child.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView?,
                            request: WebResourceRequest?): Boolean {
                            val uri = request?.url ?: return true
                            if (handleImport(uri)) return true
                            val scheme = uri.scheme?.lowercase()
                            if (scheme == "http" || scheme == "https") {
                                webView.loadUrl(uri.toString())
                            } else {
                                openExternal(uri)
                            }
                            return true
                        }
                    }
                    popup = child
                    transport.webView = child
                    resultMsg.sendToTarget()
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?,
                    request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    if (handleImport(uri)) return true
                    val u = uri.toString()
                    if (listOf("http:", "https:", "about:", "data:", "blob:", "javascript:")
                            .any { u.startsWith(it) }) return false
                    if (request?.isForMainFrame != true) return false
                    openExternal(uri)
                    return true
                }
                override fun onPageStarted(view: WebView?, url: String?,
                    favicon: android.graphics.Bitmap?) {
                    handler.removeCallbacksAndMessages(null)
                    lastScriptError = ""
                    loadFailed = false
                    progressBar.visibility = View.VISIBLE
                    showStatus("正在打开官网…")
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    progressBar.visibility = View.GONE
                    cookieManager.flush()
                    if (loadFailed) return
                    showStatus("页面内容加载中…")
                    handler.removeCallbacksAndMessages(null)
                    handler.postDelayed({ checkBlank(false) }, 2500)
                }
                override fun onReceivedError(view: WebView?,
                    request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        loadFailed = true
                        progressBar.visibility = View.GONE
                        showStatus("打开失败（${error?.description ?: "网络错误"}）：点「刷新」重试，代理开着时先确认节点能用。")
                    }
                }
                override fun onReceivedSslError(view: WebView?,
                    handler: SslErrorHandler?, error: SslError?) {
                    handler?.cancel()
                    loadFailed = true
                    progressBar.visibility = View.GONE
                    showStatus("证书错误，已停止加载：请检查网址和手机时间，再点「刷新」。")
                }
                override fun onRenderProcessGone(view: WebView?,
                    detail: RenderProcessGoneDetail?): Boolean {
                    Toast.makeText(this@AirportWebActivity,
                        "网页内核异常退出，请重新打开官网", Toast.LENGTH_LONG).show()
                    finish()
                    return true
                }
                override fun onReceivedHttpError(view: WebView?,
                    request: WebResourceRequest?, response: WebResourceResponse?) {
                    val challenge = response?.responseHeaders?.entries?.any {
                        it.key.equals("cf-mitigated", true) && it.value == "challenge"
                    } == true
                    if (request?.isForMainFrame == true && challenge) {
                        showStatus("网站在做安全验证：稍等；过不去就换个节点刷新，或点「浏览器打开」。")
                        loadFailed = true
                    } else if (request?.isForMainFrame == true && (response?.statusCode ?: 0) >= 400) {
                        loadFailed = true
                        showStatus("官网返回 ${response?.statusCode}：点「刷新」重试。")
                    }
                }
            }
        }
        val frame = FrameLayout(this)
        frame.addView(webView, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(frame, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)
        openIsolated()
    }

    /** 首次打开提示登录；不支持隔离时，换配置先清掉上一个配置的登录。 */
    private fun openIsolated() {
        val prefs = getSharedPreferences("airport_web", MODE_PRIVATE)
        if (!prefs.getBoolean("seen_$profileKey", false)) {
            prefs.edit().putBoolean("seen_$profileKey", true).apply()
            Toast.makeText(this, "这个配置首次打开需要登录一次，之后单独记住", Toast.LENGTH_LONG).show()
        }
        if (webProfile != null) {
            webView.loadUrl(targetUrl)
            return
        }
        val owner = prefs.getString("shared_owner", null)
        prefs.edit().putString("shared_owner", profileKey).apply()
        if (owner == profileKey) {
            webView.loadUrl(targetUrl)
            return
        }
        Toast.makeText(this, "系统 WebView 不支持分配置保存登录：切换配置后需重新登录", Toast.LENGTH_LONG).show()
        webStorage.deleteAllData()
        cookieManager.removeAllCookies {
            if (!isDestroyed) webView.loadUrl(targetUrl)
        }
    }

    private fun checkBlank(last: Boolean) {
        if (isDestroyed || loadFailed) return
        webView.evaluateJavascript(
            "(function(){var b=document.body;if(!b)return 0;" +
                "return b.innerText.trim().length+document.querySelectorAll('input,button,img').length})()"
        ) { len ->
            val n = len?.trim('"')?.toIntOrNull() ?: 0
            when {
                isDestroyed -> Unit
                n > 0 -> status.visibility = View.GONE
                !last -> handler.postDelayed({ checkBlank(true) }, 5000)
                !retriedBlank -> {
                    retriedBlank = true
                    showStatus("页面是空白的，正在重试…")
                    webView.reload()
                }
                else -> showStatus(
                    "官网页面是空白的：点「刷新」重试，或换个节点。" +
                        if (lastScriptError.isEmpty()) "" else "\n网页报错：$lastScriptError"
                )
            }
            Unit
        }
    }

    /** 网页里的一键导入链接：不跳出 App，交给首页处理当前配置。 */
    private fun handleImport(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase()
        if (scheme != "clash" && scheme != "clashmeta") return false
        if (uri.host != "install-config") return false
        val link = uri.getQueryParameter("url")?.trim().orEmpty()
        if (!link.startsWith("http://") && !link.startsWith("https://")) {
            Toast.makeText(this, "这个导入链接里没有订阅地址", Toast.LENGTH_LONG).show()
            return true
        }
        if (isFinishing) return true
        setResult(RESULT_OK, Intent()
            .putExtra(EXTRA_IMPORT_URL, link)
            .putExtra(EXTRA_PROFILE_KEY, profileKey))
        finish()
        return true
    }

    private fun openExternal(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: Exception) {
            Toast.makeText(this, "没有能打开这个链接的应用", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showStatus(msg: String) { status.text = msg; status.visibility = View.VISIBLE }
    private fun normalize(url: String): String {
        val u = url.trim()
        if (u.isEmpty()) return ""
        return if (u.startsWith("http://") || u.startsWith("https://")) u else "https://$u"
    }
    private fun attachProfile(view: WebView, key: String): Profile? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return null
        return try {
            val safe = key.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val profile = ProfileStore.getInstance().getOrCreateProfile("clash-profile-$safe")
            WebViewCompat.setProfile(view, profile.name)
            profile
        } catch (e: Exception) { null }
    }
    override fun onPause() { cookieManager.flush(); super.onPause() }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        cookieManager.flush()
        popup?.destroy()
        if (::webView.isInitialized) {
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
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
                retriedBlank = false
                webView.loadUrl(targetUrl)
            }
            .setNegativeButton("取消", null)
            .show()
    }
    companion object {
        const val EXTRA_URL = "airport_url"
        const val EXTRA_PROFILE_KEY = "airport_profile_key"
        const val EXTRA_PROFILE_NAME = "airport_profile_name"
        const val EXTRA_IMPORT_URL = "airport_import_url"
        const val EXTRA_UPDATE_SUBSCRIPTION = "airport_update_subscription"
    }
}
