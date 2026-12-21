package com.github.kr328.clash

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** 节点真实地区识别：宣称地区 vs 出口IP双源 + Gemini探活。手动锁定只标记不切换禁用。 */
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
    fun judge(claim: String?, ipCountries: List<String>, geminiOk: Boolean?, delayMs: Int): Result {
        val actual = ipCountries.firstOrNull() ?: "?"
        val v = when {
            claim == null || ipCountries.isEmpty() -> Verdict.UNKNOWN
            ipCountries.distinct().size > 1 -> Verdict.SUSPECT
            actual != claim -> Verdict.FAKE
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
    /** 当前出口探活（调用前已切到目标节点）。 */
    fun probe(name: String, delayMs: Int): Result {
        val countries = mutableListOf<String>()
        get("https://ipinfo.io/json")?.let { runCatching { JSONObject(it).optString("country") }.getOrNull()?.takeIf { s -> s.isNotBlank() }?.let(countries::add) }
        get("https://api.ip.sb/geoip")?.let { runCatching { JSONObject(it).optString("country_code") }.getOrNull()?.takeIf { s -> s.isNotBlank() }?.let(countries::add) }
        val gemini = get("https://gemini.google.com")?.let { !it.contains("not available", true) && !it.contains("地区不支持") }
        return judge(claimed(name), countries, gemini, delayMs)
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
        if (System.currentTimeMillis() - at > 24 * 3600_000L) return null
        return Result(runCatching { Verdict.valueOf(p[0]) }.getOrDefault(Verdict.UNKNOWN), p[1], at)
    }
    fun store(c: Context, name: String, r: Result) {
        prefs(c).edit().putString(name, "${r.verdict}|${r.actual}|${r.at}").commit()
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
        }
    }
}
