package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Context
import android.os.PowerManager
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.service.NodeRegionChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 自动巡检：只测当前在用的那一个节点，真假判定只记角标提示，
 * 绝不排除、切走或降权（拉黑已取消）。手动锁定不碰，息屏不测。
 */
class RegionWatchModule(service: Service) : Module<Unit>(service) {
    private companion object {
        const val SELECTOR_GROUP = "节点选择·新日美台（自动/手动）"
        const val AUTO_NODE = "自动优选·新日美台（点此恢复自动）"
        const val CHECK_INTERVAL_MS = 15_000L
        const val RECHECK_SAME_MS = 30 * 60_000L
    }

    private var verifiedNode: String? = null
    private var verifiedUntil = 0L

    private fun currentAutoLeaf(): Pair<String, Int>? {
        val selector = Clash.queryGroup(SELECTOR_GROUP, ProxySort.Default)
        if (selector.now != AUTO_NODE) return null
        val auto = Clash.queryGroup(AUTO_NODE, ProxySort.Default)
        val leaf = auto.now
        if (leaf.isBlank() || leaf == AUTO_NODE || leaf == SELECTOR_GROUP) return null
        val delayMs = auto.proxies.firstOrNull { it.name == leaf }?.delay ?: 0
        return leaf to delayMs
    }

    override suspend fun run() {
        delay(15_000)
        // 升级迁移：清空旧拉黑名单
        NodeRegionChecker.exportVerdicts(service)
        while (true) {
            val waitMs = runCatching { checkOnce() }
                .onFailure { Log.w("RegionWatch: ${it.message}") }
                .getOrDefault(CHECK_INTERVAL_MS)
            delay(waitMs)
        }
    }

    private suspend fun checkOnce(): Long {
        val power = service.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (power?.isInteractive == false) return CHECK_INTERVAL_MS
        val (leaf, delayMs) = currentAutoLeaf() ?: return CHECK_INTERVAL_MS
        if (NodeRegionChecker.claimed(leaf) !in NodeRegionChecker.scope(service)) {
            return CHECK_INTERVAL_MS
        }
        if (leaf == verifiedNode && System.currentTimeMillis() < verifiedUntil) {
            return CHECK_INTERVAL_MS
        }
        val result = withContext(Dispatchers.IO) { NodeRegionChecker.probe(leaf, delayMs) }
        if (currentAutoLeaf()?.first != leaf) return CHECK_INTERVAL_MS
        if (result.verdict != NodeRegionChecker.Verdict.UNKNOWN) {
            NodeRegionChecker.store(service, leaf, result) // 只作提示
            verifiedNode = leaf
            verifiedUntil = System.currentTimeMillis() + RECHECK_SAME_MS
            Log.i("RegionWatch: hint only $leaf -> ${result.verdict} (${result.actual})")
        }
        return CHECK_INTERVAL_MS
    }
}
