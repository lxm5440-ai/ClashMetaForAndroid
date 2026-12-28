package com.github.kr328.clash.service

import android.content.Context
import java.io.File

/**
 * 地区范围与节点名地区归类（仅按名字分新加坡/日本/美国/台湾四组）。
 * v2.11.57 起所有出口检测、验证、角标全部去掉：不发验证请求、
 * 不判真假，自动优选只按延迟选、不排除不拉黑。
 */
object NodeRegionChecker {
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
        for ((code, ks) in claims) if (ks.any { it.length > 2 && name.contains(it) && !it[0].isLetterOrDigit() }) return code
        val n = name.lowercase()
        return claims.firstOrNull { (_, ks) ->
            ks.any { k -> if (k.length == 2 && k.all { it.isLetter() }) Regex("(^|[^a-z])" + k + "([^a-z]|$)").containsMatchIn(n) else n.contains(k) }
        }?.first
    }

    private fun prefs(c: Context) = c.getSharedPreferences("node_region", Context.MODE_PRIVATE)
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
        exportScope(c)
    }

    /** 清理旧版检测缓存/判定文件，只保留地区范围，并把范围写给内核。 */
    fun cleanupLegacy(c: Context) {
        runCatching {
            val e = prefs(c).edit()
            for (name in prefs(c).all.keys) {
                if (name != "region_scope" && name != "region_scope_v2") e.remove(name)
            }
            e.commit()
            c.getSharedPreferences("node_region_banned", Context.MODE_PRIVATE)
                .edit().clear().commit()
        }
        exportScope(c)
    }

    fun exportScope(c: Context) {
        runCatching {
            val dir = File(c.filesDir, "clash").apply { mkdirs() }
            File(dir, "region_scope.txt").writeText(scope(c).joinToString(","))
            File(dir, "region_scope_v2.txt").writeText(scope(c).joinToString(","))
            File(dir, "node_region_verdicts.json").delete()
            File(dir, "node_region_banned.json").delete()
        }
    }
}
