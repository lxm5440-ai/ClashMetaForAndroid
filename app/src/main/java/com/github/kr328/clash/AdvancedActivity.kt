package com.github.kr328.clash

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.LogMessage
import com.github.kr328.clash.service.NodeRegionChecker
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.io.File

/**
 * 精简高级页（学 FlClash 深层功能，只留一个入口）：
 * 1. 自定义规则：独立文件，订阅更新不丢；目标只许直连/拒绝/节点选择组。
 * 2. 实时连接：目标、进程、上下行、命中规则、链路；可断开全部连接。
 * 3. 自动化接口：AP/Tasker 用 action 启停（已有接口，这里明示不藏）。
 */
class AdvancedActivity : Activity(), CoroutineScope by MainScope() {
    private lateinit var rulesEdit: EditText
    private lateinit var connText: TextView

    private fun rulesFile() = File(filesDir, "clash/custom_rules.txt")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        // Follow the home-page skin instead of a hard-coded dark page:
        // light purple in day mode, deep purple at night.
        val dark = (resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val pageBg = if (dark) Color.parseColor("#15121F") else Color.parseColor("#F1EBFF")
        val titleColor = if (dark) Color.WHITE else Color.parseColor("#2A1F6B")
        val subColor = if (dark) Color.rgb(170, 170, 190) else Color.parseColor("#6E6596")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(pageBg)
        }
        fun title(t: String) = TextView(this).apply {
            text = t; textSize = 18f; setTextColor(titleColor)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, pad, 0, pad / 2)
        }
        fun hint(t: String) = TextView(this).apply {
            text = t; textSize = 13f; setTextColor(subColor)
        }
        fun button(t: String, fn: () -> Unit) = Button(this).apply {
            text = t; setOnClickListener { fn() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        root.addView(title("自定义规则（订阅更新不丢）"))
        root.addView(hint(
            "一行一条，格式：类型,内容,目标。目标只填 DIRECT（直连）、" +
                "REJECT（拒绝）或 PROXY（走节点选择组，自动/手动都行）。\n" +
                "例：DOMAIN-SUFFIX,example.com,DIRECT\n" +
                "例：DOMAIN-KEYWORD,ads,REJECT\n" +
                "例：GEOSITE,cn,DIRECT\n" +
                "最多200条；探活域名和指向其他地区节点的规则会被自动丢弃，防绕假节点防护。"
        ))
        rulesEdit = EditText(this).apply {
            setText(runCatching { rulesFile().readText() }.getOrDefault(""))
            hint = "DOMAIN-SUFFIX,example.com,DIRECT"
            setTextColor(titleColor); setHintTextColor(subColor)
            minLines = 6; gravity = android.view.Gravity.TOP
        }
        root.addView(rulesEdit)
        root.addView(button("保存并立即生效") { saveRules() })

        root.addView(title("实时连接排查"))
        root.addView(hint("看哪个应用/域名在走哪条链路、命中什么规则。Clash 没运行时为空。"))
        connText = TextView(this).apply {
            text = "点下面刷新"; textSize = 13f; setTextColor(titleColor)
        }
        root.addView(button("刷新连接") { refreshConnections() })
        root.addView(button("断开全部连接") {
            launch {
                runCatching { withClash { closeAllConnections() } }
                Toast.makeText(this@AdvancedActivity, "已断开全部连接", Toast.LENGTH_SHORT).show()
                refreshConnections()
            }
        })
        root.addView(connText)

        root.addView(title("IPv6（新版网络地址）"))
        root.addView(hint("关着更稳，开了可能漏真实地址/变慢。默认关，一般不用开。"))
        val ipv6Btn = button("IPv6：读取中…") { }
        root.addView(ipv6Btn)
        fun refreshIpv6() {
            launch {
                val on = runCatching {
                    withClash { queryOverride(Clash.OverrideSlot.Persist) }.ipv6 == true
                }.getOrDefault(false)
                ipv6Btn.text = if (on) "IPv6：开（点按关掉）" else "IPv6：关（点按打开）"
                ipv6Btn.setOnClickListener {
                    launch {
                        runCatching {
                            withClash {
                                val cfg = queryOverride(Clash.OverrideSlot.Persist)
                                cfg.ipv6 = !on
                                patchOverride(Clash.OverrideSlot.Persist, cfg)
                            }
                        }.onSuccess {
                            Toast.makeText(this@AdvancedActivity,
                                "IPv6 已${if (!on) "开" else "关"}，重启 Clash 生效",
                                Toast.LENGTH_SHORT).show()
                            refreshIpv6()
                        }.onFailure {
                            Toast.makeText(this@AdvancedActivity,
                                "改失败：${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
        refreshIpv6()

        root.addView(title("出口位置 / IP 分析"))
        root.addView(hint(
            "验证全后台经代理查浏览器谷歌显示的位置（和浏览器里看到的一样）+ Gemini 能不能用，" +
                "不打开浏览器。验证通过的优先按延迟选，不通过只降优先级，全不通过仍保底上网，不拉黑。" +
                "节点列表会显示「谷歌显示:新加坡·Gemini可达」和测的时间，测不到会明说。"
        ))
        val diagText = TextView(this).apply {
            text = "最近验证诊断：\n" + NodeRegionChecker.latestDiag(this@AdvancedActivity)
            textSize = 13f; setTextColor(subColor)
        }
        root.addView(diagText)
        root.addView(button("刷新验证诊断") {
            diagText.text = "最近验证诊断：\n" + NodeRegionChecker.latestDiag(this@AdvancedActivity)
        })
        root.addView(button("打开浏览器核对谷歌位置") {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com/")))
            }.onFailure {
                Toast.makeText(this, "打不开浏览器：${it.message}", Toast.LENGTH_LONG).show()
            }
        })

        root.addView(title("其他术语（一般不用改）"))
        root.addView(hint(
            "域名解析服务器（Name Server）：把网址翻成地址的服务器，用默认就行。\n" +
                "假IP过滤（FakeIP）：让应用先拿到假地址、真解析走节点，防泄露，用默认。\n" +
                "测速统一口径（统一延迟）：测速时统一算法，数字更可比，用默认。\n" +
                "同时连多个节点（TCP并发）：连接时多路齐发、谁快用谁，用默认。\n" +
                "日志级别：排查问题时才调详细，平时不用动。"
        ))

        root.addView(title("特定需要才改（排查）"))
        root.addView(hint("平时不用动。某个应用不想走代理、日志看不清、DNS 被污染时才改这里。"))
        val store = ServiceStore(this)
        val acBtn = button("") { }
        fun refreshAc() {
            acBtn.text = "访问控制模式：" + when (store.accessControlMode) {
                AccessControlMode.AcceptAll -> "全部应用走代理（点按切换）"
                AccessControlMode.AcceptSelected -> "只有选中的应用走代理（点按切换）"
                AccessControlMode.DenySelected -> "选中的应用不走代理（点按切换）"
            }
        }
        acBtn.setOnClickListener {
            val modes = AccessControlMode.values()
            store.accessControlMode = modes[(modes.indexOf(store.accessControlMode) + 1) % modes.size]
            refreshAc()
            Toast.makeText(this, "重启 Clash 生效", Toast.LENGTH_SHORT).show()
        }
        refreshAc(); root.addView(acBtn)
        root.addView(button("访问控制应用包列表（选哪些应用）") {
            startActivity(AccessControlActivity::class.intent)
        })
        val logBtn = button("") { }
        fun refreshLog() {
            launch {
                val lv = runCatching {
                    withClash { queryOverride(Clash.OverrideSlot.Persist) }.logLevel
                }.getOrNull()
                logBtn.text = "日志级别：${lv ?: "默认"}（点按切换，排查才调详细）"
                logBtn.setOnClickListener {
                    launch {
                        runCatching {
                            withClash {
                                val cfg = queryOverride(Clash.OverrideSlot.Persist)
                                cfg.logLevel = when (cfg.logLevel) {
                                    null -> LogMessage.Level.Debug
                                    LogMessage.Level.Debug -> LogMessage.Level.Info
                                    LogMessage.Level.Info -> LogMessage.Level.Warning
                                    else -> null
                                }
                                patchOverride(Clash.OverrideSlot.Persist, cfg)
                            }
                        }
                        refreshLog()
                    }
                }
            }
        }
        refreshLog(); root.addView(logBtn)
        root.addView(hint("域名解析服务器（Name Server）：一行一个，空着用订阅默认。假IP过滤：一行一个域名，这些域名不走假IP。改完点保存，重启 Clash 生效。"))
        val dnsEdit = EditText(this).apply {
            hint = "域名解析服务器，一行一个（空=默认）"; minLines = 2
            setTextColor(titleColor); setHintTextColor(subColor)
        }
        val fakeEdit = EditText(this).apply {
            hint = "假IP过滤域名，一行一个（空=默认）"; minLines = 2
            setTextColor(titleColor); setHintTextColor(subColor)
        }
        root.addView(dnsEdit); root.addView(fakeEdit)
        launch {
            runCatching {
                val cfg = withClash { queryOverride(Clash.OverrideSlot.Persist) }
                dnsEdit.setText(cfg.dns.nameServer?.joinToString("\n") ?: "")
                fakeEdit.setText(cfg.dns.fakeIpFilter?.joinToString("\n") ?: "")
            }
        }
        root.addView(button("保存 DNS 设置") {
            launch {
                runCatching {
                    withClash {
                        val cfg = queryOverride(Clash.OverrideSlot.Persist)
                        cfg.dns.nameServer = dnsEdit.text.toString().lines()
                            .map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { null }
                        cfg.dns.fakeIpFilter = fakeEdit.text.toString().lines()
                            .map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { null }
                        patchOverride(Clash.OverrideSlot.Persist, cfg)
                    }
                }.onSuccess {
                    Toast.makeText(this@AdvancedActivity, "已保存，重启 Clash 生效", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(this@AdvancedActivity, "保存失败：${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        })

        root.addView(title("自动化接口（给 AP / Tasker）"))
        root.addView(hint(
            "启动：com.github.metacubex.clash.meta.action.START_CLASH\n" +
                "停止：com.github.metacubex.clash.meta.action.STOP_CLASH\n" +
                "切换：com.github.metacubex.clash.meta.action.TOGGLE_CLASH\n" +
                "短别名同样可用：...action.START / STOP / TOGGLE"
        ))
        setContentView(ScrollView(this).apply { addView(root) })
        refreshConnections()
    }

    private fun saveRules() {
        val lines = rulesEdit.text.toString().lines()
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        // 与内核校验同口径：类型/目标不对当场指出，不保存假成功（内核会静默丢弃）
        val types = setOf("DOMAIN","DOMAIN-SUFFIX","DOMAIN-KEYWORD","DOMAIN-REGEX","IP-CIDR",
            "IP-CIDR6","GEOIP","GEOSITE","PROCESS-NAME","PROCESS-PATH","DST-PORT","SRC-PORT",
            "NETWORK","SRC-IP-CIDR")
        val targets = setOf("DIRECT","REJECT","REJECT-DROP","PROXY","GLOBAL","自动","自动优选","节点选择")
        val bad = lines.filter { line ->
            val parts = line.split(",").map { it.trim() }
            val shapeOk = parts.size == 3 ||
                (parts.size == 4 && parts[3].equals("no-resolve", true))
            !shapeOk || parts[0].uppercase() !in types ||
                parts[1].isEmpty() || parts[2].uppercase() !in targets && parts[2] !in targets
        }
        if (bad.isNotEmpty()) {
            Toast.makeText(this, "有 ${bad.size} 行不对，未保存：${bad.first()}", Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            rulesFile().parentFile?.mkdirs()
            rulesFile().writeText(lines.take(200).joinToString("\n") + "\n")
            // 触发配置重载，自定义规则立即注入
            sendBroadcast(Intent(Intents.ACTION_OVERRIDE_CHANGED).setPackage(packageName))
        }.onSuccess {
            Toast.makeText(this, "已保存 ${minOf(lines.size, 200)} 条，正在重载生效", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(this, "保存失败：${it.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshConnections() {
        launch {
            val json = runCatching { withClash { queryConnections() } }.getOrDefault("[]")
            connText.text = runCatching {
                val arr = JSONArray(json)
                if (arr.length() == 0) "暂无连接（Clash 未运行或刚启动）"
                else buildString {
                    append("共 ${arr.length()} 条（按流量排序）\n")
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        append("\n${o.optString("target")}  ${o.optString("network")}")
                        val proc = o.optString("process")
                        if (proc.isNotBlank()) append("\n  应用：$proc")
                        append("\n  ↑${fmt(o.optLong("upload"))} ↓${fmt(o.optLong("download"))}")
                        val rule = o.optString("rule").trim()
                        if (rule.isNotBlank()) append("\n  规则：$rule")
                        val chains = o.optJSONArray("chains")
                        if (chains != null && chains.length() > 0) {
                            append("\n  链路：")
                            append((0 until chains.length()).joinToString(" → ") { chains.optString(it) })
                        }
                    }
                }
            }.getOrDefault("连接读取失败，Clash 可能未运行")
        }
    }

    private fun fmt(b: Long): String = when {
        b >= 1_000_000 -> "%.1fMB".format(b / 1_000_000.0)
        b >= 1_000 -> "%.1fKB".format(b / 1_000.0)
        else -> "${b}B"
    }

    override fun onDestroy() {
        cancel()
        super.onDestroy()
    }
}
