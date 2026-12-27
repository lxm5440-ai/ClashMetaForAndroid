package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.PowerManager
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
        val beforeTier = NodeRegionChecker.cached(service, leaf)?.tier()
        val result = withContext(Dispatchers.IO) { NodeRegionChecker.probe(leaf, delayMs) }
        if (currentAutoLeaf()?.first != leaf) return CHECK_INTERVAL_MS
        NodeRegionChecker.store(service, leaf, result)
        verifiedNode = leaf
        verifiedUntil = System.currentTimeMillis() + RECHECK_SAME_MS
        Log.i("RegionWatch: $leaf google=${result.google} gemini=${result.gemini} tier=${result.tier()}")
        // 分层变了才重载配置让自动组按新优先级选；没变不打断上网
        if (beforeTier != result.tier()) {
            service.sendBroadcast(
                Intent(Intents.ACTION_OVERRIDE_CHANGED).setPackage(service.packageName))
        }
        return CHECK_INTERVAL_MS
    }
}
