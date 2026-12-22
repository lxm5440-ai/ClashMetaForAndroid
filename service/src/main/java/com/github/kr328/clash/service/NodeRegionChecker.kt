package com.github.kr328.clash.service

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 节点真实地区识别：宣称地区 vs 出口IP双源 + Gemini探活。手动锁定只标记不切换禁用。
 * 放在 service 模块：自动巡检（RegionWatchModule）在 :background 服务进程里跑，
 * 界面关掉也照常只测当前在用的低延迟节点，发现不对就拉黑切走、不再切回。
 * 拉黑（banned）不过期，内核自动组永远排除；唯一解黑途径是手动测速识别
 * 一轮里该节点测出 REAL（store 自动解黑），防误判把好节点永久埋掉。
 */
object NodeRegionChecker {
    enum class Verdict { REAL, FAKE, SUSPECT, UNKNOWN }
    data class Result(val verdict: Verdict, val actual: String, val at: Long) {
        fun badge() = when (verdict) {
            Verdict.REAL -> "真·$actual"; Verdict.FAKE -> "假·实$actual"
            Verdict.SUSPECT -> "可疑·$actual"; Verdict.UNKNOWN -> ""
        }
    }
    private val claims = listOf(
        "SG" to listOf("新加坡", "singapore", "sg", "🇸🇬"), "JP" to listOf("日本", "japan", "jp", "东京", "🇯🇵"),
        "US" to listOf("美国", "usa", "us", "洛杉矶", "🇺🇸"), "HK" to listOf("香港", "hongkong", "hk", "🇭🇰"),
        "TW" to listOf("台湾", "taiwan", "tw", "🇹🇼"), "KR" to listOf("韩国", "korea", "kr", "🇰🇷"),
        "CN" to listOf("中国", "china", "cn", "广东", "广州", "🇨🇳"))
    fun claimed(name: String): String? {
        val n = name.lowercase()
        // 两字母代码按词界匹配，避免 "plus" 含 us 之类误判；中文/国旗/全称直接包含
        return claims.firstOrNull { (_, ks) ->
            ks.any { k -> if (k.length == 2 && k.all { it.isLetter() }) Regex("(^|[^a-z])" + k + "([^a-z]|$)").containsMatchIn(n) else n.contains(k) }
        }?.first
    }
    fun judge(claim: String?, ipCountries: List<String>, geminiOk: Boolean?, delayMs: Int,
              googleCountry: String? = null): Result {
        // 最终以谷歌位置为准（用户定）：谷歌有明确出口地区时它裁决，
        // 其它 IP 源只作参考——谷歌说宣称地区=真（哪怕 IP 源报 CN），
        // 谷歌说别的地区=假（哪怕 IP 源全报宣称地区）。
        // 谷歌无跳转（多为美国出口不跳地区域名）时才用多源兜底：
        // 任一源报 CN 且宣称非 CN 判假，判真须至少 2 源一致。
        if (claim != null && googleCountry != null) {
            val v = when {
                googleCountry != claim -> Verdict.FAKE
                geminiOk == false -> Verdict.SUSPECT // 谷歌位置对但 Gemini 不支持，矛盾先可疑
                else -> Verdict.REAL
            }
            return Result(v, googleCountry, System.currentTimeMillis())
        }
        val actual = when {
            "CN" in ipCountries -> "CN"
            else -> ipCountries.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: "?"
        }
        val agree = ipCountries.count { it == claim }
        val v = when {
            claim == null || ipCountries.isEmpty() -> Verdict.UNKNOWN
            claim != "CN" && "CN" in ipCountries -> Verdict.FAKE
            actual != claim && agree == 0 -> Verdict.FAKE
            ipCountries.distinct().size > 1 -> Verdict.SUSPECT
            agree < 2 -> Verdict.SUSPECT
            geminiOk == false -> Verdict.SUSPECT
            claim != "CN" && delayMs in 1..29 -> Verdict.SUSPECT
            else -> Verdict.REAL
        }
        return Result(v, actual, System.currentTimeMillis())
    }
    private fun get(url: String): String? = runCatching {
        (URL(url).openConnection() as HttpURLConnection).run {
            connectTimeout = 4000; readTimeout = 4000; instanceFollowRedirects = false
            setRequestProperty("User-Agent", "ClashMeta-RegionCheck/1.0")
            val code = responseCode
            val body = (if (code in 200..399) inputStream else errorStream)?.bufferedReader()?.readText()
            disconnect(); if (code in 200..399) body else null
        }
    }.getOrNull()
    /** 谷歌实际出口地区（最终裁决源）：google.com 跳到地区域名即谷歌认定的位置。
     *  .com.hk 按 CN 处理（Gemini 不支持港区且此前广东出口就跳 .com.hk）；
     *  无跳转返回 null（多为美国），由多源兜底，不硬猜。 */
    private fun googleExitCountry(): String? = runCatching {
        val c = URL("https://www.google.com/").openConnection() as HttpURLConnection
        c.connectTimeout = 4000; c.readTimeout = 4000; c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
        val loc = (c.getHeaderField("Location") ?: "").lowercase()
        c.disconnect()
        when {
            loc.contains("google.com.hk") -> "CN"
            loc.contains("google.co.jp") -> "JP"
            loc.contains("google.com.sg") -> "SG"
            loc.contains("google.com.tw") -> "TW"
            loc.contains("google.co.kr") -> "KR"
            loc.contains("google.com.au") -> "AU"
            loc.contains("google.co.uk") -> "GB"
            loc.contains("google.de") -> "DE"
            loc.contains("google.fr") -> "FR"
            loc.contains("google.ca") -> "CA"
            loc.contains("google.com.br") -> "BR"
            loc.contains("google.co.in") -> "IN"
            else -> null
        }
    }.getOrNull()
    /** 当前出口探活（调用前已切到目标节点）。谷歌位置最终裁决，ipinfo/ip.sb/cloudflare 兜底。 */
    fun probe(name: String, delayMs: Int): Result {
        val countries = mutableListOf<String>()
        get("https://ipinfo.io/json")?.let { runCatching { JSONObject(it).optString("country") }.getOrNull()?.takeIf { s -> s.isNotBlank() }?.let(countries::add) }
        get("https://api.ip.sb/geoip")?.let { runCatching { JSONObject(it).optString("country_code") }.getOrNull()?.takeIf { s -> s.isNotBlank() }?.let(countries::add) }
        get("https://www.cloudflare.com/cdn-cgi/trace")?.let { body ->
            body.lineSequence().firstOrNull { it.startsWith("loc=") }?.substringAfter("loc=")?.trim()
                ?.takeIf { it.length == 2 }?.let(countries::add)
        }
        val google = googleExitCountry() // 谷歌单独传，最终裁决，不混进多源投票
        val gemini = get("https://gemini.google.com")?.let {
            !it.contains("not available", true) && !it.contains("not supported in your country", true) &&
                !it.contains("isn't currently supported", true) && !it.contains("不支持此国家") && !it.contains("地区不支持")
        }
        return judge(claimed(name), countries, gemini, delayMs, google)
    }
    private fun prefs(c: Context) = c.getSharedPreferences("node_region", Context.MODE_PRIVATE)
    // 地区范围：自动组只从所选地区选。SG/JP/US 任意组合，默认全选。
    fun scope(c: Context): Set<String> =
        (prefs(c).getString("region_scope", null) ?: "SG,JP,US")
            .split(",").map { it.trim() }.filter { it in setOf("SG", "JP", "US") }.toSet()
            .ifEmpty { setOf("SG", "JP", "US") }
    fun setScope(c: Context, scope: Set<String>) {
        prefs(c).edit().putString("region_scope", scope.joinToString(",")).commit()
        exportVerdicts(c)
    }
    fun cached(c: Context, name: String): Result? {
        val s = prefs(c).getString(name, null) ?: return null
        val p = s.split("|"); if (p.size != 3) return null
        val at = p[2].toLongOrNull() ?: return null
        val verdict = runCatching { Verdict.valueOf(p[0]) }.getOrDefault(Verdict.UNKNOWN)
        // 真节点资格留7天（巡检只测在用节点，没轮到的真节点别一天就掉出自动组）；
        // 假/可疑24小时后可再测。拉黑名单单独存、不过期，不受这里影响。
        val ttl = 24 * 3600_000L // 真判定也只留24h,防节点换出口后旧真标长期漏判
        if (System.currentTimeMillis() - at > ttl) return null
        return Result(verdict, p[1], at)
    }
    fun store(c: Context, name: String, r: Result) {
        prefs(c).edit().putString(name, "${r.verdict}|${r.actual}|${r.at}").commit()
        when (r.verdict) {
            Verdict.FAKE -> ban(c, name)          // 实测假：拉黑，自动组不再切回
            Verdict.REAL -> unban(c, name)        // 测出真：解黑（误判的恢复途径）
            else -> exportVerdicts(c)             // 可疑/未知不直接拉黑，巡检确认后另行 ban
        }
    }
    private fun bannedPrefs(c: Context) =
        c.getSharedPreferences("node_region_banned", Context.MODE_PRIVATE)
    fun isBanned(c: Context, name: String): Boolean = bannedPrefs(c).contains(name)
    /** 列表角标：拉黑的明确标出来（判定过期了也标，拉黑不过期）。 */
    fun badgeFor(c: Context, name: String): String {
        val badge = cached(c, name)?.badge().orEmpty()
        return if (isBanned(c, name)) if (badge.isEmpty()) "已拉黑" else "$badge·已拉黑" else badge
    }
    fun bannedNames(c: Context): Set<String> = bannedPrefs(c).all.keys
    /** 拉黑：不过期，导出给内核后自动组永远排除，直到手动测速测出 REAL 解黑。 */
    fun ban(c: Context, name: String) {
        bannedPrefs(c).edit().putLong(name, System.currentTimeMillis()).commit()
        exportVerdicts(c)
    }
    fun unban(c: Context, name: String) {
        if (isBanned(c, name)) bannedPrefs(c).edit().remove(name).commit()
        exportVerdicts(c)
    }
    /** 把全部识别结果写到内核 home（filesDir/clash），Go 配置改写时读它：
     *  自动优选组只留 REAL，FAKE/SUSPECT/未测一律排除。 */
    fun exportVerdicts(c: Context) {
        runCatching {
            val out = JSONObject()
            for ((name, v) in prefs(c).all) {
                if (name == "region_scope") continue
                val parts = (v as? String)?.split("|") ?: continue
                if (parts.size != 3) continue
                out.put(name, JSONObject().put("verdict", parts[0]).put("actual", parts[1])
                    .put("at", parts[2].toLongOrNull() ?: 0L))
            }
            val dir = File(c.filesDir, "clash").apply { mkdirs() }
            File(dir, "node_region_verdicts.json").writeText(out.toString())
            File(dir, "region_scope.txt").writeText(scope(c).joinToString(","))
            val banned = JSONObject()
            for ((name, at) in bannedPrefs(c).all) banned.put(name, (at as? Long) ?: 0L)
            File(dir, "node_region_banned.json").writeText(banned.toString())
        }
    }
}
