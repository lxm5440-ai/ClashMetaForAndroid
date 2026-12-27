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
 * 真实地区识别一轮：逐个切到候选节点经代理查谷歌显示位置+Gemini可达，写判定，导出给内核，
 * 重载配置让判定只作角标提示，自动组只按延迟在所选地区范围内选。
 * 手动锁定只标记，测完恢复；原来自动的测完仍自动。
 */
suspend fun regionSweep(context: Context, onProgress: (String) -> Unit = {}) {
    val manualName = "节点选择·新日美台（自动/手动）"
    val group = withClash { queryProxyGroup(manualName, ProxySort.Default) }
    val original = group.now
    val candidates = group.proxies
        .filter { p -> !p.isGroup && NodeRegionChecker.claimed(p.name) in setOf<String?>("SG", "JP", "US", "TW") }
        .filter { p -> p.delay in 1..10000 }.sortedBy { it.delay }.take(8) // 限量测延迟最低8个，省流量不拖慢
    candidates.forEachIndexed { i, p ->
        onProgress("识别${i + 1}/${candidates.size}")
        withClash { patchSelector(manualName, p.name) }
        delay(600)
        val r = withContext(Dispatchers.IO) { NodeRegionChecker.probe(p.name, p.delay) }
        NodeRegionChecker.store(context, p.name, r)
    }
    NodeRegionChecker.exportVerdicts(context)
    withProfile { queryActive()?.let { a -> setActive(a) } }
    if (original.isNotBlank() && !original.startsWith("自动优选")) {
        runCatching { withClash { patchSelector(manualName, original) } }
    }
}
