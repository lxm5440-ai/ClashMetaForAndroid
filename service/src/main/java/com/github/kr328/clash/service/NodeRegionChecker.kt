package com.github.kr328.clash.service

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 节点真实地区识别（v2.11.53 真验证）：全后台经本地混合代理（127.0.0.1:7890）
 * 发浏览器同款请求到谷歌搜索页，解析谷歌重定向/页面底部显示的国家地区，
 * 那就是浏览器里看到的位置，以它为准，不用第三方 IP 库裁决；
 * 再查 Gemini 页面是否地区不支持。验证全程不打开浏览器、不弹界面。
 * 验证通过的节点在自动组里优先按延迟选；不通过只降优先级（30 分钟），
 * 全都不通过仍按延迟保底上网，绝不拉黑排除（拉黑已取消）。
 */
object NodeRegionChecker {
    enum class Verdict { REAL, FAKE, SUSPECT, UNKNOWN }
    data class Result(val verdict: Verdict, val actual: String, val at: Long,
                      val google: String? = null, val gemini: Boolean? = null,
                      val reason: String? = null) {
        fun badge(): String {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
            val where = google?.let { countryName(it) }
                ?: ("测不到" + (reason?.let { "($it)" } ?: ""))
            val gem = when (gemini) { true -> "Gemini可达"; false -> "Gemini不支持地区"; null -> "Gemini未测到" }
            return "谷歌显示:$where·$gem $time"
        }
        /** 分层只依据真实出口地区：2=标称与实际一致且属于四个目标地区，1=未知，0=错标或出口不在目标范围。
         * Gemini 可达性是独立信息，绝不参与节点地区真伪和优先级判定。 */
        fun tier(): Int = when (verdict) {
            Verdict.REAL -> 2
            Verdict.FAKE -> 0
            else -> 1
        }
    }
    fun countryName(code: String): String = when (code) {
        "SG" -> "新加坡"; "JP" -> "日本"; "US" -> "美国"; "TW" -> "台湾"
        "CN" -> "中国"; "HK" -> "香港"; "KR" -> "韩国"; "AU" -> "澳大利亚"
        "GB" -> "英国"; "DE" -> "德国"; "FR" -> "法国"; "CA" -> "加拿大"
        "BR" -> "巴西"; "IN" -> "印度"; else -> code
    }
    private val claims = listOf(
        "SG" to listOf("新加坡", "狮城", "singapore", "sg", "🇸🇬"),
        "JP" to listOf("日本", "japan", "jp", "东京", "大阪", "tokyo", "osaka", "🇯🇵"),
        "US" to listOf("美国", "united states", "america", "usa", "us", "洛杉矶", "纽约", "西雅图", "硅谷", "🇺🇸"),
        "TW" to listOf("台湾", "台灣", "台北", "臺北", "新北", "高雄", "台中", "臺中", "台南", "臺南",
            "桃园", "桃園", "新竹", "基隆", "嘉义", "嘉義", "taiwan", "taipei", "kaohsiung",
            "taichung", "tainan", "tw", "🇹🇼"),
        "HK" to listOf("香港", "hongkong", "hong kong", "hk", "🇭🇰"),
        "KR" to listOf("韩国", "韓國", "korea", "kr", "🇰🇷"),
        "CN" to listOf("中国", "中國", "china", "cn", "广东", "廣東", "广州", "廣州", "🇨🇳"))
    fun claimed(name: String): String? {
        // 国旗最可信，先按国旗判，防「🇹🇼台湾 日本中转」这类名字被后面的词抢走
        for ((code, ks) in claims) if (ks.any { it.length > 2 && name.contains(it) && !it[0].isLetterOrDigit() }) return code
        val n = name.lowercase()
        // 两字母代码按词界匹配，避免 "plus" 含 us 之类误判；中文/国旗/全称直接包含
        return claims.firstOrNull { (_, ks) ->
            ks.any { k -> if (k.length == 2 && k.all { it.isLetter() }) Regex("(^|[^a-z])" + k + "([^a-z]|$)").containsMatchIn(n) else n.contains(k) }
        }?.first
    }
    fun judge(claim: String?, googleCountry: String?, geminiOk: Boolean?, reason: String? = null): Result {
        // 目标地区只有台湾、新加坡、日本、美国。以 Google 页脚识别的实际出口为准：
        // 标称与实际一致且实际属于目标地区才是真节点；错标或出口在范围外则判假。
        // Gemini 是独立服务能力检查：账号、地区限制或无法确认都不能改变真实出口地区判定。
        // 页脚无法识别时保持 UNKNOWN，不用 Gemini 或其他线索猜国家。
        val v = when {
            claim == null || claim !in allRegions -> Verdict.UNKNOWN
            googleCountry == null -> Verdict.UNKNOWN
            googleCountry !in allRegions -> Verdict.FAKE
            googleCountry != claim -> Verdict.FAKE
            else -> Verdict.REAL
        }
        return Result(v, googleCountry ?: "?", System.currentTimeMillis(), googleCountry, geminiOk, reason)
    }
    private fun proxyPort(): Int = runCatching {
        com.github.kr328.clash.core.Clash.queryOverride(
            com.github.kr328.clash.core.Clash.OverrideSlot.Persist).mixedPort ?: 7890
    }.getOrDefault(7890)

    /** 经本地混合代理发请求，确保走当前选中节点出口（应用自身流量会绕过 VPN，
     *  直连测到的是本机真实出口，这正是以前测不准的根因之一）。 */
    data class Fetch(val code: Int, val finalUrl: String, val body: String,
                     val scannedKb: Int, val error: String? = null)
    /** 经本地混合代理发请求，确保走当前选中节点出口（应用自身流量会绕过 VPN，
     *  直连测到的是本机真实出口，这正是以前测不准的根因之一）。
     *  v2.11.56：Connection: close 禁连接池复用——复用旧隧道会串到上一个节点出口；
     *  谷歌页扫到尾部才停（早期假标记/诱饵词不再提前停），只留尾部256KB。 */
    private fun getViaProxy(url: String, follow: Boolean = false, scanGoogle: Boolean = false): Fetch? {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort()))
        var current = url
        try {
            repeat(5) {
                val c = URL(current).openConnection(proxy) as HttpURLConnection
                try {
                    c.connectTimeout = 6000
                    c.readTimeout = 8000
                    c.instanceFollowRedirects = false
                    c.useCaches = false
                    c.setRequestProperty("Connection", "close")
                    c.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; SM-G9880) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                    c.setRequestProperty("Accept", "text/html,application/xhtml+xml")
                    c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    c.setRequestProperty("Cookie", "CONSENT=YES+cb.20240101-00-p0.en+FX+000; SOCS=CAI")
                    val code = c.responseCode
                    val loc = c.getHeaderField("Location")
                    if (follow && code in 300..399 && !loc.isNullOrBlank()) {
                        current = URL(URL(current), loc).toString()
                    } else {
                        var total = 0
                        val body = (if (code in 200..399) c.inputStream else c.errorStream)
                            ?.use { input ->
                                // Reader 跨块处理 UTF-8 多字节字符，避免中文页脚刚好被块边界切断。
                                val reader = InputStreamReader(input, Charsets.UTF_8)
                                val chunk = CharArray(8 * 1024)
                                val window = StringBuilder(256 * 1024)
                                val cap = if (scanGoogle) 3 * 1024 * 1024 else 256 * 1024
                                while (total < cap) {
                                    val read = reader.read(chunk)
                                    if (read < 0) break
                                    total += read
                                    window.append(chunk, 0, read)
                                    if (window.length > 256 * 1024) {
                                        window.delete(0, window.length - 256 * 1024)
                                    }
                                }
                                window.toString()
                            } ?: ""
                        return Fetch(code, c.url.toString(), body, total / 1024)
                    }
                } finally {
                    // Always release the socket, including response/header/read failures.
                    c.disconnect()
                }
            }
            return Fetch(-1, current, "", 0, "重定向过多")
        } catch (e: Exception) {
            val why = when {
                e is java.net.SocketTimeoutException -> "超时"
                e is java.net.ConnectException -> "代理连不上"
                else -> "连不上"
            }
            return Fetch(-1, current, "", 0, why)
        }
    }

    // 页脚位置词表：国家+城市，中英日繁各写法。页脚形如「日本 / 东京都 - 是根据您的 IP 地址推断出来的」
    private val footerNames = listOf(
        "JP" to listOf("东京都", "東京都", "东京", "東京", "大阪", "名古屋", "福冈", "福岡", "横滨", "横浜",
            "京都", "神户", "神戸", "札幌", "日本", "Japan", "Tokyo", "Osaka"),
        "SG" to listOf("新加坡", "Singapore", "シンガポール"),
        "TW" to listOf("台北", "臺北", "高雄", "台中", "臺中", "桃园", "桃園", "新竹", "台南", "臺南",
            "基隆", "嘉义", "嘉義", "台湾", "台灣", "Taiwan", "Taipei"),
        "US" to listOf("洛杉矶", "洛杉磯", "纽约", "紐約", "西雅图", "西雅圖", "芝加哥", "达拉斯", "達拉斯",
            "圣何塞", "聖何塞", "硅谷", "矽谷", "华盛顿", "華盛頓", "休斯顿", "休斯頓", "迈阿密", "邁阿密",
            "丹佛", "亚特兰大", "亞特蘭大", "凤凰城", "鳳凰城", "波特兰", "波特蘭", "盐湖城", "鹽湖城",
            "美国", "美國", "United States", "Los Angeles", "New York", "Seattle", "Chicago"),
        "CN" to listOf("广州市", "廣州市", "广东省", "廣東省", "广州", "廣州", "深圳", "上海", "北京", "成都", "杭州", "东莞", "東莞", "佛山",
            "南京", "武汉", "武漢", "西安", "重庆", "重慶", "天津", "苏州", "蘇州", "厦门", "廈門",
            "青岛", "青島", "长沙", "長沙", "郑州", "鄭州", "沈阳", "瀋陽", "大连", "大連", "哈尔滨",
            "哈爾濱", "昆明", "福州", "济南", "濟南", "合肥", "石家庄", "石家莊", "太原", "南昌",
            "长春", "長春", "南宁", "南寧", "贵阳", "貴陽", "兰州", "蘭州", "海口", "乌鲁木齐",
            "烏魯木齊", "呼和浩特", "银川", "銀川", "西宁", "西寧", "拉萨", "拉薩",
            "中国", "中國", "China", "Guangzhou", "Shenzhen", "Shanghai", "Beijing"),
        "HK" to listOf("香港", "Hong Kong"),
        "KR" to listOf("首尔", "首爾", "仁川", "釜山", "韩国", "韓國", "South Korea", "Seoul"))
    private val footerMarkers = listOf(
        "是根据您的 IP 地址推断出来的", "根据您的 IP 地址推断出来的",
        "是根据您的 IP", "根据您的 IP", "根據您的 IP", "根据你的 IP",
        "Based on your IP", "IP アドレスに基づ", "IPアドレスに基づ")
    private fun unescapeUnicode(t: String): String =
        Regex("\\\\u([0-9a-fA-F]{4})").replace(t) { it.groupValues[1].toInt(16).toChar().toString() }

    /** 仅提取页面可见文本，避免脚本/样式中的国家名或功能文案污染地区判断。 */
    private fun visibleHtmlText(body: String): String {
        var text = unescapeUnicode(body)
        text = Regex("(?is)<script.*?</script>").replace(text, " ")
        text = Regex("(?is)<style.*?</style>").replace(text, " ")
        text = Regex("<[^>]+>").replace(text, " ")
        return Regex("&(#x[0-9a-fA-F]+|#\\d+|nbsp|amp|lt|gt|quot|apos);", RegexOption.IGNORE_CASE)
            .replace(text) { match ->
                val entity = match.groupValues[1]
                when {
                    entity.equals("nbsp", true) -> " "
                    entity.equals("amp", true) -> "&"
                    entity.equals("lt", true) -> "<"
                    entity.equals("gt", true) -> ">"
                    entity.equals("quot", true) -> "\""
                    entity.equals("apos", true) || entity == "#39" -> "'"
                    entity.startsWith("#x", true) ->
                        entity.substring(2).toIntOrNull(16)?.let {
                            runCatching { String(Character.toChars(it)) }.getOrNull()
                        } ?: match.value
                    entity.startsWith("#") ->
                        entity.substring(1).toIntOrNull()?.let {
                            runCatching { String(Character.toChars(it)) }.getOrNull()
                        } ?: match.value
                    else -> match.value
                }
            }
    }
    /** 只认页脚结构块：剥脚本/样式后取最后一个 IP 推断标记（页脚在尾部，
     *  早期脚本里的标记和「中国」等诱饵词不算），标记前600字内最近的国家/城市名。 */
    fun parseGoogleFooter(body: String): String? = parseGoogleFooterHit(body)?.first
    private data class FooterEvidence(val hit: Pair<String, String>?, val marker: Boolean)
    private fun parseGoogleFooterEvidence(body: String): FooterEvidence {
        val text = visibleHtmlText(body)
        var markerAt = -1
        for (m in footerMarkers) {
            var i = text.indexOf(m, ignoreCase = true)
            while (i >= 0) {
                if (i > markerAt) markerAt = i
                i = text.indexOf(m, startIndex = i + 1, ignoreCase = true)
            }
        }
        if (markerAt < 0) return FooterEvidence(null, false)
        val window = text.substring(maxOf(0, markerAt - 600), markerAt)
        var best: Triple<Int, String, String>? = null
        for ((code, names) in footerNames) for (n in names) {
            val at = window.lastIndexOf(n, ignoreCase = true)
            if (at >= 0 && (best == null || at > best.first)) best = Triple(at, code, n)
        }
        return FooterEvidence(best?.let { it.second to it.third }, true)
    }
    fun parseGoogleFooterHit(body: String): Pair<String, String>? =
        parseGoogleFooterEvidence(body).hit
    fun hasFooterMarker(body: String): Boolean =
        parseGoogleFooterEvidence(body).marker

    /** 解析浏览器谷歌显示的国家：只认明确的 IP 定位页脚，不以域名或全文国家词推断。 */
    fun parseGoogleCountry(finalUrl: String, body: String): String? {
        // Google 域名会受 hl/gl、Cookie 和重定向策略影响，不代表当前代理出口国家。
        // 只有页面明确给出“根据 IP 推断的位置”且命中地区词时才返回结果。
        return parseGoogleFooter(body)
    }

    // 最近一次验证诊断，排查页显示，方便截图定位
    @Volatile var lastDiag: String = "还没测过"
        private set
    fun latestDiag(c: Context): String =
        prefs(c).getString("diag_latest", null) ?: lastDiag
    private fun saveDiag(c: Context?, text: String) {
        lastDiag = text
        if (c != null) runCatching {
            prefs(c).edit().putString("diag_latest", text).commit()
        }
    }

    private data class GoogleProbe(val country: String?, val reason: String?,
                                   val diag: String)
    private fun googleProbe(): GoogleProbe {
        // 正常搜索页测不到（验证码/无页脚）时换基础版页面再试一次
        val urls = listOf(
            "https://www.google.com/search?q=a&hl=zh-CN",
            "https://www.google.com/search?q=a&hl=zh-CN&gbv=1")
        var last: GoogleProbe? = null
        for ((idx, url) in urls.withIndex()) {
            val f = getViaProxy(url, follow = true, scanGoogle = true)
                ?: return GoogleProbe(null, "连不上", "谷歌请求无响应")
            val host = runCatching { URL(f.finalUrl).host }.getOrDefault(f.finalUrl)
            // 单次清洗/解析页面文本，避免对同一大 HTML 重复跑多轮正则。
            val evidence = parseGoogleFooterEvidence(f.body)
            val hit = evidence.hit
            val country = hit?.first
            val marker = evidence.marker
            val reason = when {
                country != null -> null
                f.error != null -> f.error
                f.finalUrl.contains("/sorry/") || f.body.contains("unusual traffic", true) ||
                    f.body.contains("我们的系统检测到") || f.body.contains("異常なトラフィック") -> "验证码"
                host.contains("consent.") -> "同意页"
                f.code == 403 -> "HTTP403"
                f.code == 429 -> "限流"
                f.code !in 200..399 -> "HTTP${f.code}"
                !marker -> "无页脚标记"
                else -> "页脚无地区词"
            }
            val diag = "HTTP ${f.code}·域名 $host·扫了${f.scannedKb}KB·" +
                "页脚标记${if (marker) "有" else "无"}·命中${hit?.second ?: "无"}·" +
                (country?.let { "判为${countryName(it)}" } ?: "失败:$reason") +
                (if (idx > 0) "·基础版重试" else "")
            last = GoogleProbe(country, reason, diag)
            if (country != null) return last
            // 只有验证码/无标记才值得换基础版重试，连不上/超时直接报
            if (reason != "验证码" && reason != "无页脚标记" && reason != "页脚无地区词") return last
        }
        return last ?: GoogleProbe(null, "连不上", "谷歌请求无响应")
    }

    /** Gemini 是否真可用：地区不支持页也返回200，只看状态码必然全报可达（v55毛病）。
     *  先认不支持文案（中英日繁），再认真进入可用页的标记，都没有=未测到不假报。 */
    fun parseGemini(code: Int, finalUrl: String, body: String): Boolean? {
        val text = visibleHtmlText(body)
        val unsupported = listOf(
            "not available in your country", "isn't available in your country",
            "not supported in your country", "isn't supported in your country",
            "not available in your region", "unsupported country",
            "不支持此国家", "不支持您的国家", "不支持你所在的国家", "地区不支持",
            "所在国家/地区不支持", "所在国家或地区不支持", "目前不支持您所在的",
            "不支援您所在的國家", "不支援此國家", "目前不支援您所在",
            "お住まいの国では", "お住まいの地域ではご利用いただけません",
            "この国ではご利用いただけません", "対応していない国")
        if (unsupported.any { text.contains(it, true) }) return false
        if (finalUrl.contains("accounts.google.com")) return null
        if (code !in 200..399) return null
        val usable = listOf(
            "Ask Gemini", "问问 Gemini", "向 Gemini 提问", "詢問 Gemini",
            "Geminiに質問", "新的对话", "新對話", "新しいチャット", "New chat")
        // URL 到达 /app 只证明重定向成功，不证明页面可用；检查非脚本 HTML 中的真实输入组件。
        var markup = unescapeUnicode(body)
        markup = Regex("(?is)<script.*?</script>").replace(markup, " ")
        markup = Regex("(?is)<style.*?</style>").replace(markup, " ")
        val hasComposer = Regex(
            """(?is)(?:id|class)=["'][^"']*(?:prompt-textarea|chat-input|input-area|conversation-container)[^"']*["']"""
        ).containsMatchIn(markup)
        return if (usable.any { text.contains(it, true) } || hasComposer) true else null
    }

    // 全局验证锁：手动测速与后台巡检不许同时测，防切换节点串出口
    private val probeLock = Any()
    /** 当前出口真验证（调用前已切到目标节点）：谷歌显示位置 + Gemini 真可用性。 */
    fun probe(name: String, delayMs: Int, context: Context? = null): Result =
        synchronized(probeLock) {
            val g = googleProbe()
            val gemFetch = getViaProxy("https://gemini.google.com/app", follow = true)
            val gemini = gemFetch?.let { parseGemini(it.code, it.finalUrl, it.body) }
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            saveDiag(context,
                "$time 节点「$name」\n谷歌: ${g.diag}\n" +
                "Gemini: HTTP ${gemFetch?.code}·" +
                (gemFetch?.error?.let { "请求失败:$it" } ?: when (gemini) {
                    true -> "页面可用标记已确认"
                    false -> "明确地区限制"
                    null -> "未能确认（不等于不可用）"
                }))
            judge(claimed(name), g.country, gemini, g.reason)
        }
    private fun prefs(c: Context) = c.getSharedPreferences("node_region", Context.MODE_PRIVATE)
    // 地区范围：自动组只从所选地区选。SG/JP/US/TW 任意组合，默认全选。
    // v2.11.53 加台湾：旧版存的范围没有 TW，首次读时自动补上台湾并存新键，
    // 之后用户自己关掉台湾会被尊重，不会每次又被打开。
    private val allRegions = setOf("SG", "JP", "US", "TW")
    fun scope(c: Context): Set<String> {
        val saved = prefs(c).getString("region_scope_v2", null)
        if (saved != null) {
            return saved.split(",").map { it.trim() }.filter { it in allRegions }.toSet()
                .ifEmpty { allRegions }
        }
        val old = (prefs(c).getString("region_scope", null) ?: "SG,JP,US")
            .split(",").map { it.trim() }.filter { it in allRegions }.toSet()
            .ifEmpty { setOf("SG", "JP", "US") }
        val migrated = old + "TW"
        prefs(c).edit().putString("region_scope_v2", migrated.joinToString(",")).commit()
        return migrated
    }
    fun setScope(c: Context, scope: Set<String>) {
        prefs(c).edit().putString("region_scope_v2", scope.joinToString(",")).commit()
        exportVerdicts(c)
    }
    /** 读取旧记录的分层但不延长其有效期；用于判断是否真的需要重载配置。 */
    fun storedTier(c: Context, name: String): Int? {
        val s = prefs(c).getString(name, null) ?: return null
        val p = s.split("|")
        if (p.size !in 5..7) return null
        val verdict = runCatching { Verdict.valueOf(p[0]) }.getOrNull() ?: return null
        val google = p[3].takeIf { it.isNotBlank() && it != "-" }
        val gemini = when (p[4]) { "1" -> true; "0" -> false; else -> null }
        return Result(verdict, google ?: "?", p[2].toLongOrNull() ?: 0L,
            google, gemini).tier()
    }
    fun cached(c: Context, name: String): Result? {
        val s = prefs(c).getString(name, null) ?: return null
        val p = s.split("|"); if (p.size !in 3..7) return null
        // v2.11.56：旧版测不到/误报是解析 bug，升级后失效重测不留旧角标
        if (p.size < 7 && (p.size == 3 || p[3].isBlank() || p[3] == "-")) return null
        val at = p[2].toLongOrNull() ?: return null
        val verdict = runCatching { Verdict.valueOf(p[0]) }.getOrDefault(Verdict.UNKNOWN)
        // 缓存只留 2 小时：节点换出口/订阅更新后旧判定尽快失效重测，不假报真
        if (System.currentTimeMillis() - at > 2 * 3600_000L) return null
        val google = if (p.size >= 5) p[3].takeIf { it.isNotBlank() && it != "-" } else null
        val gemini = if (p.size >= 5) when (p[4]) { "1" -> true; "0" -> false; else -> null } else null
        return Result(verdict, p[1], at, google, gemini,
            if (p.size >= 7) p[6].takeIf { it.isNotBlank() && it != "-" } else null)
    }
    fun store(c: Context, name: String, r: Result) {
        val gem = when (r.gemini) { true -> "1"; false -> "0"; null -> "-" }
        clearTesting(name)
        prefs(c).edit().putString(name,
            "${r.verdict}|${r.actual}|${r.at}|${r.google ?: "-"}|$gem|v56|${r.reason ?: "-"}").commit()
        exportVerdicts(c)
    }
    // 正在真测的节点：角标显示测中，测完 store 后自动变新结果+新时间
    private val testing = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    fun markTesting(name: String) { testing.add(name) }
    fun clearTesting(name: String) { testing.remove(name) }
    /** 订阅刷新后旧判定全失效（同名节点出口可能已变），保留地区范围；随后后台重测更新角标。 */
    fun invalidateAll(c: Context) {
        val e = prefs(c).edit()
        for (name in prefs(c).all.keys) {
            if (name != "region_scope" && name != "region_scope_v2" && name != "diag_latest") e.remove(name)
        }
        e.commit(); exportVerdicts(c)
    }
    /** 列表角标：测中优先，其次真判定提示。 */
    fun badgeFor(c: Context, name: String): String {
        val claimed = claimed(name)
        if (name in testing) return "出口识别中·标称${claimed?.let { countryName(it) } ?: "未知"}"
        val actual = cached(c, name)?.google
        if (actual == null) {
            return if (claimed != null) "出口待测·标称${countryName(claimed)}" else ""
        }
        return if (claimed != null && claimed != actual) {
            "出口${countryName(actual)}≠标称${countryName(claimed)}"
        } else {
            "出口${countryName(actual)}✓"
        }
    }
    /** 把识别结果写到内核 home（filesDir/clash）只作提示存档；
     *  内核按判定分层：验证通过优先、未测其次、不通过降优先级，全不通过保底。旧拉黑名单迁移清空。 */
    fun exportVerdicts(c: Context) {
        runCatching {
            val out = JSONObject()
            for ((name, v) in prefs(c).all) {
                if (name == "region_scope" || name == "region_scope_v2" || name == "diag_latest") continue
                val parts = (v as? String)?.split("|") ?: continue
                if (parts.size !in 3..7) continue
                if (parts.size < 7 && (parts.size == 3 || parts[3].isBlank() || parts[3] == "-")) continue
                val obj = JSONObject().put("verdict", parts[0]).put("actual", parts[1])
                    .put("at", parts[2].toLongOrNull() ?: 0L)
                if (parts.size >= 5) {
                    obj.put("google", parts[3])
                    obj.put("gemini", when (parts[4]) { "1" -> true; "0" -> false; else -> JSONObject.NULL })
                }
                out.put(name, obj)
            }
            val dir = File(c.filesDir, "clash").apply { mkdirs() }
            File(dir, "node_region_verdicts.json").writeText(out.toString())
            File(dir, "region_scope.txt").writeText(scope(c).joinToString(","))
            File(dir, "region_scope_v2.txt").writeText(scope(c).joinToString(","))
            // 迁移清空旧拉黑名单：升级后自动失效，不再排除任何节点
            c.getSharedPreferences("node_region_banned", Context.MODE_PRIVATE)
                .edit().clear().commit()
            File(dir, "node_region_banned.json").delete()
        }
    }
}
