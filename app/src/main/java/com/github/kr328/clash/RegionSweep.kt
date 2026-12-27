package com.github.kr328.clash
import com.github.kr328.clash.service.NodeRegionChecker

import android.content.Context
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 真实地区识别一轮（手动测速时）：逐个切到候选节点经代理查谷歌显示位置+Gemini可达。
 * 网速优先：最多测延迟最低 5 个、2 小时内已验证通过的跳过不重复测；
 * 切换会短暂影响当前连接，所以只在用户手动测速时跑，后台巡检不切节点。
 * 无论成功失败都恢复原选择，手动锁定不抢。
 */
private val sweeping = java.util.concurrent.atomic.AtomicBoolean(false)
suspend fun regionSweep(context: Context, onProgress: (String) -> Unit = {}) {
    if (!sweeping.compareAndSet(false, true)) return
    try { regionSweepInner(context, onProgress) } finally { sweeping.set(false) }
}
private suspend fun regionSweepInner(context: Context, onProgress: (String) -> Unit) {
    val manualName = "节点选择·新日美台（自动/手动）"
    val group = withClash { queryProxyGroup(manualName, ProxySort.Default) }
    val original = group.now
    // 手动测速立即真测：当前节点必测第一个（不看旧缓存），再测延迟最低候选，总数最多6个
    val current = group.proxies.firstOrNull { !it.isGroup && it.name == original }
    val rest = group.proxies
        .filter { p -> !p.isGroup && p.name != original && NodeRegionChecker.claimed(p.name) in setOf<String?>("SG", "JP", "US", "TW") }
        .filter { p -> p.delay in 1..10000 }
        .filter { p -> NodeRegionChecker.cached(context, p.name)?.tier() != 2 }
        .sortedBy { it.delay }.take(5)
    val candidates = listOfNotNull(current) + rest
    try {
        candidates.forEachIndexed { i, p ->
            onProgress("识别${i + 1}/${candidates.size}")
            NodeRegionChecker.markTesting(p.name)
            try {
                withClash { patchSelector(manualName, p.name) }
                // 确认真切到该节点再测，防没切过去测到上一个节点出口串判
                var switched = false
                repeat(5) {
                    delay(400)
                    val now = runCatching {
                        withClash { queryProxyGroup(manualName, ProxySort.Default) }.now
                    }.getOrNull()
                    if (now == p.name) { switched = true; return@repeat }
                }
                if (!switched) {
                    NodeRegionChecker.clearTesting(p.name)
                    return@forEachIndexed
                }
                delay(500)
                val r = withContext(Dispatchers.IO) {
                    NodeRegionChecker.probe(p.name, p.delay, context)
                }
                NodeRegionChecker.store(context, p.name, r)
            } catch (e: Exception) {
                NodeRegionChecker.clearTesting(p.name)
                throw e
            }
        }
        if (candidates.isNotEmpty()) {
            NodeRegionChecker.exportVerdicts(context)
            withProfile { queryActive()?.let { a -> setActive(a) } }
        }
    } finally {
        if (original.isNotBlank()) {
            runCatching { withClash { patchSelector(manualName, original) } }
        }
    }
}
