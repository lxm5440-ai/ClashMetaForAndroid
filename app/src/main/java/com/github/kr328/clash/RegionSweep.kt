package com.github.kr328.clash

import com.github.kr328.clash.service.NodeRegionChecker

import android.content.Context
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 真实地区识别一轮（手动测速时）：逐个切到候选节点经代理查谷歌显示位置+Gemini可达。
 * 网速优先：当前节点刷新识别；其他候选最多测延迟最低 5 个，任何 2 小时内有效缓存均跳过；
 * 切换会短暂影响当前连接，所以只在用户手动测速时跑，后台巡检不切节点。
 * 探测前后都核对选择器，用户中途手动切换则停止并丢弃当前结果。
 * 结束时仅在选择器仍停留在本轮最后切换的节点时恢复原选择，避免覆盖用户手动选择。
 */
private val sweeping = java.util.concurrent.atomic.AtomicBoolean(false)

suspend fun regionSweep(context: Context, onProgress: (String) -> Unit = {}) {
    if (!sweeping.compareAndSet(false, true)) return
    try {
        regionSweepInner(context, onProgress)
    } finally {
        sweeping.set(false)
    }
}

private suspend fun regionSweepInner(context: Context, onProgress: (String) -> Unit) {
    val manualName = "节点选择·新日美台（自动/手动）"
    val group = withClash { queryProxyGroup(manualName, ProxySort.Default) }
    val original = group.now
    var lastSweepSelection: String? = null

    // 当前节点必测第一个（手动测速时刷新当前出口）；其他节点只测无有效缓存的候选，避免重复探测拖慢测速。
    val current = group.proxies.firstOrNull { !it.isGroup && it.name == original }
    val rest = group.proxies
        .filter { p ->
            !p.isGroup && p.name != original &&
                NodeRegionChecker.claimed(p.name) in setOf<String?>("SG", "JP", "US", "TW")
        }
        .filter { p -> p.delay in 1..10000 }
        .filter { p -> NodeRegionChecker.cached(context, p.name) == null }
        .sortedBy { it.delay }
        .take(5)
    val candidates = listOfNotNull(current) + rest

    try {
        for ((i, p) in candidates.withIndex()) {
            // 用户若在两轮探测之间主动换节点，立即停止，不再抢占选择器。
            val selectedBeforeSwitch = withClash {
                queryProxyGroup(manualName, ProxySort.Default)
            }.now
            val expectedSelection = lastSweepSelection ?: original
            if (selectedBeforeSwitch != expectedSelection) {
                onProgress("检测到手动切换，已停止地区识别")
                break
            }

            onProgress("识别${i + 1}/${candidates.size}")
            NodeRegionChecker.markTesting(p.name)
            try {
                withClash { patchSelector(manualName, p.name) }
                lastSweepSelection = p.name

                // 确认真正切换成功；使用 break，避免已成功后仍继续等待。
                var switched = false
                for (attempt in 0 until 5) {
                    delay(400)
                    val now = runCatching {
                        withClash { queryProxyGroup(manualName, ProxySort.Default) }.now
                    }.getOrNull()
                    if (now == p.name) {
                        switched = true
                        break
                    }
                }

                if (!switched) {
                    NodeRegionChecker.clearTesting(p.name)
                    break
                }

                // 在发起网络探测前再次确认，避免切换过程中用户手动选了其他节点。
                val stillSelected = runCatching {
                    withClash { queryProxyGroup(manualName, ProxySort.Default) }.now == p.name
                }.getOrDefault(false)
                if (!stillSelected) {
                    NodeRegionChecker.clearTesting(p.name)
                    onProgress("检测到手动切换，已停止地区识别")
                    break
                }

                delay(500)
                val result = withContext(Dispatchers.IO) {
                    NodeRegionChecker.probe(p.name, p.delay, context)
                }

                // 探测期间用户可能手动切换节点；请求实际出口已不再能归属到候选节点，
                // 必须丢弃本次结果，且不能恢复选择器覆盖用户刚做出的选择。
                val selectedAfterProbe = runCatching {
                    withClash { queryProxyGroup(manualName, ProxySort.Default) }.now
                }.getOrNull()
                if (selectedAfterProbe != p.name) {
                    NodeRegionChecker.clearTesting(p.name)
                    onProgress("检测到手动切换，已丢弃本次结果并停止地区识别")
                    break
                }

                NodeRegionChecker.store(context, p.name, result)
            } catch (e: Exception) {
                NodeRegionChecker.clearTesting(p.name)
                throw e
            }
        }

        if (candidates.isNotEmpty()) {
            NodeRegionChecker.exportVerdicts(context)
            withProfile { queryActive()?.let { active -> setActive(active) } }
        }
    } finally {
        // 即使调用方取消协程也尽力收尾；但绝不覆盖用户在测速期间的新选择。
        withContext(NonCancellable) {
            val sweepSelection = lastSweepSelection
            if (original.isNotBlank() && sweepSelection != null) {
                val currentSelection = runCatching {
                    withClash { queryProxyGroup(manualName, ProxySort.Default) }.now
                }.getOrNull()
                if (currentSelection == sweepSelection) {
                    runCatching {
                        withClash { patchSelector(manualName, original) }
                    }
                }
            }
        }
    }
}
