package com.github.kr328.clash.service

import android.content.Context
import org.json.JSONObject
import java.io.File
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
                      val google: String? = null, val gemini: Boolean? = null) {
        fun badge(): String {
            val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
            val where = google?.let { countryName(it) } ?: "测不到"
            val gem = when (gemini) { true -> "Gemini可达"; false -> "Gemini不可达"; null -> "Gemini未测到" }
            return "谷歌显示:$where·$gem $time"
        }
        /** 分层：2=验证通过优先，1=未测/测不到，0=验证不通过降优先级 */
        fun tier(): Int = when {
            verdict == Verdict.REAL && gemini == true -> 2
            verdict == Verdict.FAKE || gemini == false -> 0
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
    fun judge(claim: String?, googleCountry: String?, geminiOk: Boolean?): Result {
        // 以浏览器谷歌显示位置为准：谷歌显示与宣称一致且 Gemini 可达才算通过；
        // 谷歌显示别的地区、或 Gemini 明确地区不支持 = 不通过（只降优先级）；
        // 谷歌测不到 = UNKNOWN 明说测不到，不拿第三方 IP 库假报真。
        val v = when {
            claim == null -> Verdict.UNKNOWN
            geminiOk == false -> Verdict.FAKE
            googleCountry == null -> Verdict.UNKNOWN
            googleCountry != claim -> Verdict.FAKE
            geminiOk == null -> Verdict.SUSPECT
            else -> Verdict.REAL
        }
        return Result(v, googleCountry ?: "?", System.currentTimeMillis(), googleCountry, geminiOk)
    }
    private fun proxyPort(): Int = runCatching {
        com.github.kr328.clash.core.Clash.queryOverride(
            com.github.kr328.clash.core.Clash.OverrideSlot.Persist).mixedPort ?: 7890
    }.getOrDefault(7890)

    /** 经本地混合代理发请求，确保走当前选中节点出口（应用自身流量会绕过 VPN，
     *  直连测到的是本机真实出口，这正是以前测不准的根因之一）。 */
    private fun getViaProxy(url: String, follow: Boolean = false, scanGoogle: Boolean = false): Pair<Int, String?>? = runCatching {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxyPort()))
        var current = url
        repeat(4) {
            val c = URL(current).openConnection(proxy) as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 5000; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            c.setRequestProperty("Cookie", "CONSENT=YES+cb.20240101-00-p0.en+FX+000; SOCS=CAI")
            val code = c.responseCode
            val loc = c.getHeaderField("Location")
            if (follow && code in 300..399 && !loc.isNullOrBlank()) {
                current = URL(URL(current), loc).toString(); c.disconnect()
            } else {
                // v2.11.55：谷歌位置在搜索页页脚（页面尾部），只读前128KB必然截掉页脚测不到。
                // 改流式扫描：边读边找页脚位置标记，找到立刻停；滚动窗口只留尾部96KB不存整页，
                // 总量上限3MB。Gemini 页仍只读前128KB省带宽。
                val body = runCatching {
                    (if (code in 200..399) c.inputStream else c.errorStream)
                        ?.use { input ->
                            if (!scanGoogle) {
                                val buf = ByteArray(128 * 1024)
                                var n = 0
                                while (n < buf.size) {
                                    val r = input.read(buf, n, buf.size - n)
                                    if (r < 0) break
                                    n += r
                                }
                                String(buf, 0, n, Charsets.UTF_8)
                            } else {
                                val chunk = ByteArray(16 * 1024)
                                var window = ""
                                var total = 0
                                var found: String? = null
                                while (total < 3 * 1024 * 1024) {
                                    val r = input.read(chunk)
                                    if (r < 0) break
                                    total += r
                                    window += String(chunk, 0, r, Charsets.UTF_8)
                                    if (window.length > 96 * 1024) window = window.takeLast(96 * 1024)
                                    if (parseGoogleFooter(window) != null) { found = window; break }
                                }
                                found ?: window
                            }
                        }
                }.getOrNull()
                val finalUrl = c.url.toString(); c.disconnect()
                return@runCatching code to ((finalUrl + "\n") + (body ?: ""))
            }
        }
        null
    }.getOrNull()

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
        "CN" to listOf("广州", "廣州", "深圳", "上海", "北京", "成都", "杭州", "东莞", "東莞", "佛山",
            "南京", "武汉", "武漢", "西安", "重庆", "重慶", "天津", "苏州", "蘇州", "厦门", "廈門",
            "青岛", "青島", "长沙", "長沙", "郑州", "鄭州", "沈阳", "瀋陽", "大连", "大連", "哈尔滨",
            "哈爾濱", "昆明", "福州", "济南", "濟南", "合肥", "石家庄", "石家莊", "太原", "南昌",
            "长春", "長春", "南宁", "南寧", "贵阳", "貴陽", "兰州", "蘭州", "海口", "乌鲁木齐",
            "烏魯木齊", "呼和浩特", "银川", "銀川", "西宁", "西寧", "拉萨", "拉薩",
            "中国", "中國", "China", "Guangzhou", "Shenzhen", "Shanghai", "Beijing"),
        "HK" to listOf("香港", "Hong Kong"),
        "KR" to listOf("首尔", "首爾", "仁川", "釜山", "韩国", "韓國", "South Korea", "Seoul"))
    private val footerMarkers = listOf(
        "是根据您的 IP", "根据您的 IP", "根據您的 IP", "根据你的 IP", "Based on your IP",
        "based on your IP", "IP アドレスに基づ", "IPアドレスに基づ", "おおよその現在地",
        "更新位置信息", "Update location")
    private fun unescapeUnicode(t: String): String =
        Regex("\\\\u([0-9a-fA-F]{4})").replace(t) { it.groupValues[1].toInt(16).toChar().toString() }
    /** 只认页脚：找 IP 推断标记，在它前面4000字里找离标记最近的国家/城市名。 */
    fun parseGoogleFooter(body: String): String? {
        val text = unescapeUnicode(body)
        val markerAt = footerMarkers.map { text.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: return null
        val window = text.substring(maxOf(0, markerAt - 4000), markerAt)
        var best: Pair<Int, String>? = null
        for ((code, names) in footerNames) for (n in names) {
            val at = window.lastIndexOf(n)
            if (at >= 0 && (best == null || at > best.first)) best = at to code
        }
        return best?.second
    }

    /** 解析浏览器谷歌显示的国家：页脚优先，再看重定向地区域名，最后完整词兜底。 */
    fun parseGoogleCountry(finalUrl: String, body: String): String? {
        parseGoogleFooter(body)?.let { return it }
        val host = runCatching { URL(finalUrl).host.lowercase() }.getOrDefault("")
        val byHost = when {
            host.endsWith("google.com.hk") -> "CN"
            host.endsWith("google.co.jp") -> "JP"
            host.endsWith("google.com.sg") -> "SG"
            host.endsWith("google.com.tw") -> "TW"
            host.endsWith("google.co.kr") -> "KR"
            host.endsWith("google.com.au") -> "AU"
            host.endsWith("google.co.uk") -> "GB"
            host.endsWith("google.de") -> "DE"
            host.endsWith("google.fr") -> "FR"
            host.endsWith("google.ca") -> "CA"
            host.endsWith("google.com.br") -> "BR"
            host.endsWith("google.co.in") -> "IN"
            else -> null
        }
        if (byHost != null) return byHost
        val text = unescapeUnicode(body)
        return footerNames.firstOrNull { (_, ks) ->
            ks.any { k -> text.contains(">$k<") || text.contains("\"$k\"") }
        }?.first
    }

    private fun googleExitCountry(): String? {
        val (_, payload) = getViaProxy("https://www.google.com/search?q=a&hl=zh-CN", follow = true, scanGoogle = true) ?: return null
        val finalUrl = payload?.substringBefore("\n") ?: return null
        val body = payload.substringAfter("\n", "")
        return parseGoogleCountry(finalUrl, body)
    }

    /** 当前出口真验证（调用前已切到目标节点）：谷歌显示位置 + Gemini 可达性。 */
    fun probe(name: String, delayMs: Int): Result {
        val google = googleExitCountry()
        val gemini = getViaProxy("https://gemini.google.com/", follow = true)?.let { (code, payload) ->
            val body = payload ?: ""
            when {
                body.contains("not available", true) ||
                    body.contains("not supported in your country", true) ||
                    body.contains("isn't currently supported", true) ||
                    body.contains("不支持此国家") || body.contains("地区不支持") -> false
                code in 200..399 -> true
                else -> null
            }
        }
        return judge(claimed(name), google, gemini)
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
    fun cached(c: Context, name: String): Result? {
        val s = prefs(c).getString(name, null) ?: return null
        val p = s.split("|"); if (p.size != 3 && p.size != 5 && p.size != 6) return null
        // v2.11.55：旧版测不到是解析 bug 的假判定，升级后失效重测不留旧角标
        if (p.size < 6 && (p.size == 3 || p[3].isBlank() || p[3] == "-")) return null
        val at = p[2].toLongOrNull() ?: return null
        val verdict = runCatching { Verdict.valueOf(p[0]) }.getOrDefault(Verdict.UNKNOWN)
        // 缓存只留 2 小时：节点换出口/订阅更新后旧判定尽快失效重测，不假报真
        if (System.currentTimeMillis() - at > 2 * 3600_000L) return null
        val google = if (p.size >= 5) p[3].takeIf { it.isNotBlank() && it != "-" } else null
        val gemini = if (p.size >= 5) when (p[4]) { "1" -> true; "0" -> false; else -> null } else null
        return Result(verdict, p[1], at, google, gemini)
    }
    fun store(c: Context, name: String, r: Result) {
        val gem = when (r.gemini) { true -> "1"; false -> "0"; null -> "-" }
        clearTesting(name)
        prefs(c).edit().putString(name,
            "${r.verdict}|${r.actual}|${r.at}|${r.google ?: "-"}|$gem|v55").commit()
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
            if (name != "region_scope" && name != "region_scope_v2") e.remove(name)
        }
        e.commit(); exportVerdicts(c)
    }
    /** 列表角标：测中优先，其次真判定提示。 */
    fun badgeFor(c: Context, name: String): String =
        if (name in testing) "谷歌显示:测中…" else cached(c, name)?.badge().orEmpty()
    /** 把识别结果写到内核 home（filesDir/clash）只作提示存档；
     *  内核按判定分层：验证通过优先、未测其次、不通过降优先级，全不通过保底。旧拉黑名单迁移清空。 */
    fun exportVerdicts(c: Context) {
        runCatching {
            val out = JSONObject()
            for ((name, v) in prefs(c).all) {
                if (name == "region_scope" || name == "region_scope_v2") continue
                val parts = (v as? String)?.split("|") ?: continue
                if (parts.size != 3 && parts.size != 5 && parts.size != 6) continue
                if (parts.size < 6 && (parts.size == 3 || parts[3].isBlank() || parts[3] == "-")) continue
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
