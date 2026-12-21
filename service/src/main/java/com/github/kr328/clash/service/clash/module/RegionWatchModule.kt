package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Context
import android.os.PowerManager
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.service.NodeRegionChecker
import com.github.kr328.clash.service.util.sendOverrideChanged
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 自动巡检：不扫全部节点，只测当前在用的那一个（自动优选 url-test 选出的
 * 低延迟节点）。发现地区不对（假/可疑且复测确认）就拉黑并重载配置，
 * 自动组排除它、切到下一个低延迟节点；拉黑不过期，不会再切回。
 * 手动锁定（选择组没选自动优选）时完全不碰；息屏核心挂起时不测。
 * 解黑途径：手动点测速识别一轮，该节点测出真自动解黑。
 */
class RegionWatchModule(service: Service) : Module<Unit>(service) {
    private companion object {
        const val SELECTOR_GROUP = "节点选择·新日美（自动/手动）"
        const val AUTO_NODE = "自动优选·新日美（点此恢复自动）"
        const val CHECK_INTERVAL_MS = 15_000L      // 多久看一眼当前节点变没变
        const val RECHECK_SAME_MS = 30 * 60_000L   // 同一节点测出真后，30分钟内不重测
        const val AFTER_BAN_WAIT_MS = 20_000L      // 拉黑重载后等自动组切稳再测新节点
        const val CONFIRM_DELAY_MS = 3_000L        // 判不对先隔3秒复测，确认了才拉黑
        const val MAX_CONSECUTIVE_BANS = 5         // 连拉黑5个没测出真：疑似探活链路坏，暂停
        const val PAUSE_AFTER_BANS_MS = 30 * 60_000L
    }

    private var verifiedNode: String? = null
    private var verifiedUntil = 0L
    private var consecutiveBans = 0

    /** 当前自动在用节点名；手动锁定/没在自动/查不到返回 null。 */
    private fun currentAutoLeaf(): Pair<String, Int>? {
        val selector = Clash.queryGroup(SELECTOR_GROUP, ProxySort.Default)
        if (selector.now != AUTO_NODE) return null // 手动锁定，不碰
        val auto = Clash.queryGroup(AUTO_NODE, ProxySort.Default)
        val leaf = auto.now
        if (leaf.isBlank() || leaf == AUTO_NODE || leaf == SELECTOR_GROUP) return null
        val delayMs = auto.proxies.firstOrNull { it.name == leaf }?.delay ?: 0
        return leaf to delayMs
    }

    override suspend fun run() {
        delay(15_000) // 等配置先加载完
        while (true) {
            val waitMs = runCatching { checkOnce() }
                .onFailure { Log.w("RegionWatch: ${it.message}") }
                .getOrDefault(CHECK_INTERVAL_MS)
            delay(waitMs)
        }
    }

    /** 返回下次检查前等多久。 */
    private suspend fun checkOnce(): Long {
        val power = service.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power?.isInteractive == false) return CHECK_INTERVAL_MS // 息屏核心挂起，不测

        val (leaf, delayMs) = currentAutoLeaf() ?: return CHECK_INTERVAL_MS
        if (NodeRegionChecker.claimed(leaf) !in NodeRegionChecker.scope(service)) {
            return CHECK_INTERVAL_MS // 不在所选地区范围（理论上进不了自动组），不测
        }
        if (leaf == verifiedNode && System.currentTimeMillis() < verifiedUntil) {
            return CHECK_INTERVAL_MS // 刚测出真，30分钟内不重测同一节点
        }
        if (NodeRegionChecker.isBanned(service, leaf)) {
            // 已拉黑却还在用（刚拉黑还没重载完/旧配置）：重载让自动组切走
            Log.w("RegionWatch: banned node still in use, reload: $leaf")
            service.sendOverrideChanged()
            return AFTER_BAN_WAIT_MS
        }

        val first = withContext(Dispatchers.IO) { NodeRegionChecker.probe(leaf, delayMs) }
        if (currentAutoLeaf()?.first != leaf) return CHECK_INTERVAL_MS // 测时已切走，结果作废

        when (first.verdict) {
            NodeRegionChecker.Verdict.REAL -> {
                NodeRegionChecker.store(service, leaf, first)
                verifiedNode = leaf
                verifiedUntil = System.currentTimeMillis() + RECHECK_SAME_MS
                consecutiveBans = 0
                Log.i("RegionWatch: in-use node real: $leaf (${first.actual})")
                return CHECK_INTERVAL_MS
            }
            NodeRegionChecker.Verdict.UNKNOWN -> {
                // 探活没数据（断网/超时）：不拉黑，下轮再测
                Log.w("RegionWatch: probe unknown, retry later: $leaf")
                return CHECK_INTERVAL_MS
            }
            else -> Unit // FAKE / SUSPECT：复测确认再拉黑，防一次探活抽风误杀
        }

        delay(CONFIRM_DELAY_MS)
        if (currentAutoLeaf()?.first != leaf) return CHECK_INTERVAL_MS
        val second = withContext(Dispatchers.IO) { NodeRegionChecker.probe(leaf, delayMs) }
        if (currentAutoLeaf()?.first != leaf) return CHECK_INTERVAL_MS
        if (second.verdict == NodeRegionChecker.Verdict.REAL ||
            second.verdict == NodeRegionChecker.Verdict.UNKNOWN
        ) {
            // 复测翻案/没数据：不拉黑，按复测结果记，短间隔后再看
            if (second.verdict == NodeRegionChecker.Verdict.REAL) {
                NodeRegionChecker.store(service, leaf, second)
                verifiedNode = leaf
                verifiedUntil = System.currentTimeMillis() + RECHECK_SAME_MS
                consecutiveBans = 0
            }
            Log.w("RegionWatch: confirm probe overturned ban: $leaf -> ${second.verdict}")
            return CHECK_INTERVAL_MS
        }

        // 两次都不对：拉黑（不过期）+ 重载，自动组切到下一个低延迟节点，不再切回
        NodeRegionChecker.store(service, leaf, second)
        NodeRegionChecker.ban(service, leaf)
        verifiedNode = null
        consecutiveBans++
        Log.w(
            "RegionWatch: ban in-use node $leaf claimed=${NodeRegionChecker.claimed(leaf)} " +
                "actual=${second.actual} verdict=${second.verdict}, reload to switch away " +
                "(consecutive bans=$consecutiveBans)"
        )
        service.sendOverrideChanged()
        if (consecutiveBans >= MAX_CONSECUTIVE_BANS) {
            // 连着拉黑5个都没测出真：要么全假，要么探活链路坏了。
            // 暂停巡检防把节点全埋了；已拉黑的靠手动测速测出真解黑。
            consecutiveBans = 0
            Log.w("RegionWatch: too many consecutive bans, pause 30min")
            return PAUSE_AFTER_BANS_MS
        }
        return AFTER_BAN_WAIT_MS
    }
}
