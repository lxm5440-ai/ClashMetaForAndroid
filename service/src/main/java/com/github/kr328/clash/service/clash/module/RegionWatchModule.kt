package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Context
import android.content.Intent
import org.json.JSONArray
import android.os.PowerManager
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.service.NodeRegionChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 自动巡检（全后台）：只测当前自动选中的那一个节点，经本地混合代理
 * 只查 Google 搜索页脚的 IP 推断地区，不打开浏览器、不弹界面。
 * 手动锁定不碰，息屏不测，同一节点定期复测，
 * 只跟随自动组当前选中节点检测，不主动轮询切换候选，省电省流量。
 */
class RegionWatchModule(service: Service) : Module<Unit>(service) {
    private companion object {
        const val SELECTOR_GROUP = "节点选择·新日美台（自动/手动）"
        const val AUTO_NODE = "自动优选·新日美台（点此恢复自动）"
        // 轻量巡检：查状态 60 秒一次，同节点 30 分钟复测；两次请求至少间隔 10 分钟。
        const val CHECK_INTERVAL_MS = 60_000L
        const val RECHECK_SAME_MS = 30 * 60_000L
        const val MIN_PROBE_GAP_MS = 10 * 60_000L
        const val MIN_RELOAD_GAP_MS = 5 * 60_000L
    }

    private var verifiedNode: String? = null
    private var verifiedUntil = 0L
    private var lastProbeAt = 0L
    private var lastReloadAt = 0L
    private var pendingReload = false

    private fun currentAutoLeaf(): Pair<String, Int>? {
        val selector = Clash.queryGroup(SELECTOR_GROUP, ProxySort.Default)
        if (selector.now != AUTO_NODE) return null
        val auto = Clash.queryGroup(AUTO_NODE, ProxySort.Default)
        val leaf = auto.now
        if (leaf.isBlank() || leaf == AUTO_NODE || leaf == SELECTOR_GROUP) return null
        val delayMs = auto.proxies.firstOrNull { it.name == leaf }?.delay ?: 0
        return leaf to delayMs
    }

    /** 地区层级变化后只在连接空闲时重载，让内核重新生成自动组成员。 */
    private fun hasActiveConnections(): Boolean = runCatching {
        JSONArray(Clash.queryConnections()).length() > 0
    }.getOrDefault(true)

    private fun applyPendingReload() {
        if (!pendingReload) return
        // 用户切到手动后绝不重载，避免 StoreSelected=false 把手动选择抢回自动。
        if (currentAutoLeaf() == null) {
            pendingReload = false
            return
        }
        if (hasActiveConnections()) return
        val now = System.currentTimeMillis()
        if (now - lastReloadAt < MIN_RELOAD_GAP_MS) return
        lastReloadAt = now
        pendingReload = false
        service.sendBroadcast(
            Intent(Intents.ACTION_OVERRIDE_CHANGED).setPackage(service.packageName))
    }

    override suspend fun run() {
        delay(15_000)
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
        applyPendingReload()
        val (leaf, delayMs) = currentAutoLeaf() ?: return CHECK_INTERVAL_MS
        if (leaf == verifiedNode && System.currentTimeMillis() < verifiedUntil) {
            return CHECK_INTERVAL_MS
        }
        // 缓存有效期内不重复验证；新节点也受全局间隔限制，避免连续请求
        val cached = NodeRegionChecker.cached(service, leaf)
        if (cached != null && System.currentTimeMillis() - cached.at < RECHECK_SAME_MS) {
            verifiedNode = leaf
            verifiedUntil = cached.at + RECHECK_SAME_MS
            return CHECK_INTERVAL_MS
        }
        if (System.currentTimeMillis() - lastProbeAt < MIN_PROBE_GAP_MS) {
            return CHECK_INTERVAL_MS
        }
        lastProbeAt = System.currentTimeMillis()
        // 记录旧分层；只有地区判定变化才需要让内核重建自动节点池。
        val beforeTier = NodeRegionChecker.storedTier(service, leaf)
        val result = withContext(Dispatchers.IO) { NodeRegionChecker.probe(leaf, delayMs, service) }
        if (currentAutoLeaf()?.first != leaf) return CHECK_INTERVAL_MS
        NodeRegionChecker.store(service, leaf, result)
        verifiedNode = leaf
        verifiedUntil = System.currentTimeMillis() + RECHECK_SAME_MS
        Log.i("RegionWatch: $leaf google=${result.google} tier=${result.tier()}")
        if (beforeTier != result.tier()) pendingReload = true
        applyPendingReload()
        return CHECK_INTERVAL_MS
    }
}
