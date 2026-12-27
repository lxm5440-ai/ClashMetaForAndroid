package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import org.json.JSONObject
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.service.NodeRegionChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 自动巡检（全后台）：只测当前自动选中的那一个节点，经本地混合代理
 * 查浏览器谷歌显示位置 + Gemini 可达，不打开浏览器、不弹界面、不抢前台。
 * 验证通过优先、不通过只降优先级 30 分钟、全不通过保底按延迟，
 * 绝不拉黑排除。手动锁定不碰，息屏不测，同一节点 30 分钟才复测，
 * 候选逐个轮到才测，不并发轰炸，省电省流量。
 */
class RegionWatchModule(service: Service) : Module<Unit>(service) {
    private companion object {
        const val SELECTOR_GROUP = "节点选择·新日美台（自动/手动）"
        const val AUTO_NODE = "自动优选·新日美台（点此恢复自动）"
        // 网速优先：巡检降频。查状态 60 秒一次，同节点 2 小时才复测，
        // 任意两次真验证至少隔 10 分钟，防节点抖动时连环验证+重载断连。
        const val CHECK_INTERVAL_MS = 60_000L
        const val RECHECK_SAME_MS = 2 * 3600_000L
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

    /** 配置重载可能影响现有连接；有活动连接时先挂起，空闲后再应用新分层。 */
    private fun hasActiveConnections(): Boolean = runCatching {
        val connections = JSONObject(Clash.queryConnections()).optJSONArray("connections")
        (connections?.length() ?: 0) > 0
    }.getOrDefault(true)

    private fun applyPendingReload() {
        if (!pendingReload || hasActiveConnections()) return
        val now = System.currentTimeMillis()
        if (now - lastReloadAt < MIN_RELOAD_GAP_MS) return
        lastReloadAt = now
        pendingReload = false
        service.sendBroadcast(
            Intent(Intents.ACTION_OVERRIDE_CHANGED).setPackage(service.packageName))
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
        // 有活动连接时不触发配置重载；先等空闲，避免测速结果更新打断正在使用的网络。
        applyPendingReload()
        val (leaf, delayMs) = currentAutoLeaf() ?: return CHECK_INTERVAL_MS
        if (NodeRegionChecker.claimed(leaf) !in NodeRegionChecker.scope(service)) {
            return CHECK_INTERVAL_MS
        }
        if (leaf == verifiedNode && System.currentTimeMillis() < verifiedUntil) {
            return CHECK_INTERVAL_MS
        }
        // 已有 2 小时内判定就不重复验证；新节点也等全局间隔，避免抖动连环测
        if (NodeRegionChecker.cached(service, leaf) != null) {
            verifiedNode = leaf
            verifiedUntil = System.currentTimeMillis() + RECHECK_SAME_MS
            return CHECK_INTERVAL_MS
        }
        if (System.currentTimeMillis() - lastProbeAt < MIN_PROBE_GAP_MS) {
            return CHECK_INTERVAL_MS
        }
        lastProbeAt = System.currentTimeMillis()
        // 即使缓存已过期，也保留上次分层用于比较；结果没变化就不重载，避免打断现有连接。
        val beforeTier = NodeRegionChecker.storedTier(service, leaf)
        val result = withContext(Dispatchers.IO) { NodeRegionChecker.probe(leaf, delayMs, service) }
        if (currentAutoLeaf()?.first != leaf) return CHECK_INTERVAL_MS
        NodeRegionChecker.store(service, leaf, result)
        verifiedNode = leaf
        verifiedUntil = System.currentTimeMillis() + RECHECK_SAME_MS
        Log.i("RegionWatch: $leaf google=${result.google} gemini=${result.gemini} tier=${result.tier()}")
        // 仅分层变化才需要更新自动组；先挂起，等没有活动连接时再重载。
        if (beforeTier != result.tier()) pendingReload = true
        applyPendingReload()
        return CHECK_INTERVAL_MS
    }
}
