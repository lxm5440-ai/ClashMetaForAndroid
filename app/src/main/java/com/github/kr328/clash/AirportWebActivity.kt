package com.github.kr328.clash

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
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
 * full SPA settings, UA without "; wv", progress + error/retry UI,
 * blank-body auto-retry once. Never silent white screen.
 */
class AirportWebActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var status: TextView
    private var webProfile: Profile? = null
    private var profileKey: String = "default"
    private var targetUrl: String = ""
    private var retriedBlank = false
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
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply {
            text = "刷新"
            setOnClickListener { retriedBlank = false; showStatus("正在打开官网…"); webView.reload() }
        })
        bar.addView(Button(this).apply {
            text = "更新订阅"
            setOnClickListener {
                setResult(RESULT_OK, Intent()
                    .putExtra(EXTRA_UPDATE_SUBSCRIPTION, true)
                    .putExtra(EXTRA_PROFILE_KEY, profileKey))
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
                userAgentString = userAgentString.replace("; wv", "").replace("Version/4.0 ", "")
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
                }
                override fun onCreateWindow(view: WebView?, isDialog: Boolean,
                    isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport
                    if (transport != null && view != null) {
                        transport.webView = view
                        resultMsg.sendToTarget()
                        return true
                    }
                    return false
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?,
                    request: WebResourceRequest?): Boolean {
                    val u = request?.url?.toString().orEmpty()
                    if (u.startsWith("http://") || u.startsWith("https://")) return false
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))); true
                    } catch (e: Exception) { true }
                }
                override fun onPageStarted(view: WebView?, url: String?,
                    favicon: android.graphics.Bitmap?) {
                    progressBar.visibility = View.VISIBLE
                    showStatus("正在打开官网…")
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    progressBar.visibility = View.GONE
                    cookieManager.flush()
                    view?.evaluateJavascript(
                        "(document.body?document.body.innerText.trim().length:0)") { len ->
                        val n = len?.trim('"')?.toIntOrNull() ?: 0
                        if (n == 0 && !retriedBlank) {
                            retriedBlank = true
                            showStatus("页面没加载出来，正在重试…")
                            handler.postDelayed({ webView.reload() }, 600)
                        } else if (n == 0) {
                            showStatus("官网没加载出来：点「刷新」重试，或检查代理/网络后重开。")
                        } else {
                            status.visibility = View.GONE
                        }
                    }
                }
                override fun onReceivedError(view: WebView?,
                    request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) {
                        progressBar.visibility = View.GONE
                        showStatus("打开失败（${error?.description ?: "网络错误"}）：点「刷新」重试，代理开着时先确认节点能用。")
                    }
                }
                override fun onReceivedHttpError(view: WebView?,
                    request: WebResourceRequest?, response: WebResourceResponse?) {
                    if (request?.isForMainFrame == true && (response?.statusCode ?: 0) >= 400) {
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
        webView.loadUrl(targetUrl)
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
        const val EXTRA_UPDATE_SUBSCRIPTION = "airport_update_subscription"
    }
}
