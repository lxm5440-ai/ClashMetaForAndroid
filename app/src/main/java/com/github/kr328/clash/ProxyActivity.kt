package com.github.kr328.clash

import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy as NetProxy
import java.net.URL
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class ProxyActivity : BaseActivity<ProxyDesign>() {
    override suspend fun main() {
        val mode = withClash { queryOverride(Clash.OverrideSlot.Session).mode }
        val names = withClash { queryProxyGroupNames(uiStore.proxyExcludeNotSelectable) }
        val states = List(names.size) { ProxyState("?") }
        val unorderedStates = names.indices.map { names[it] to states[it] }.toMap()
        val reloadLock = Semaphore(10)

        val design = ProxyDesign(
            this,
            mode,
            names,
            uiStore
        )

        setContentDesign(design)

        design.requests.send(ProxyDesign.Request.ReloadAll)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ProfileLoaded -> {
                            val newNames = withClash {
                                queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                            }

                            if (newNames != names) {
                                startActivity(ProxyActivity::class.intent)

                                finish()
                            }
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        ProxyDesign.Request.ReLaunch -> {
                            startActivity(ProxyActivity::class.intent)

                            finish()
                        }
                        ProxyDesign.Request.ReloadAll -> {
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.Reload -> {
                            launch {
                                val group = reloadLock.withPermit {
                                    withClash {
                                        queryProxyGroup(names[it.index], uiStore.proxySort)
                                    }
                                }
                                val state = states[it.index]

                                state.now = group.now

                                design.updateGroup(
                                    it.index,
                                    group.proxies,
                                    group.type == "Selector",
                                    state,
                                    unorderedStates
                                )
                            }
                        }
                        is ProxyDesign.Request.Select -> {
                            withClash {
                                patchSelector(names[it.index], it.name)

                                states[it.index].now = it.name
                            }

                            design.requestRedrawVisible()
                        }
                        is ProxyDesign.Request.UrlTest -> {
                            launch {
                                withClash { healthCheck(names[it.index]) }
                                design.requests.send(ProxyDesign.Request.ReloadAll)
                            }
                        }
                        is ProxyDesign.Request.SpeedTest -> {
                            launch {
                                runCatching { speedTestAll(it.index, names, states, unorderedStates, design) }
                                    .onFailure { e -> design.showToast("测网速失败: ${e.message}") }
                                design.setSpeedButton("测网速")
                            }
                        }
                        is ProxyDesign.Request.PatchMode -> {
                            design.showModeSwitchTips()

                            withClash {
                                val o = queryOverride(Clash.OverrideSlot.Session)

                                o.mode = it.mode

                                patchOverride(Clash.OverrideSlot.Session, o)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun speedTestAll(
        index: Int,
        names: List<String>,
        states: List<ProxyState>,
        unorderedStates: Map<String, ProxyState>,
        design: ProxyDesign
    ) {
        val groupName = names[index]
        val group = withClash { queryProxyGroup(groupName, uiStore.proxySort) }
        val nodes = group.proxies.filter { !it.isGroup }
        if (nodes.isEmpty()) {
            design.showToast("这个组没有可测节点")
            return
        }
        val original = group.now
        val results = mutableListOf<Pair<Proxy, Double>>()
        design.showToast("开始测 ${nodes.size} 个节点，每节点下256KB，测完恢复原节点")
        try {
            nodes.forEachIndexed { i, node ->
                design.setSpeedButton("测速 ${i + 1}/${nodes.size}")
                withClash { patchSelector(groupName, node.name) }
                delay(400)
                val speed = withContext(Dispatchers.IO) { measureDownloadSpeed() }
                results += node to speed
            }
        } finally {
            if (original.isNotEmpty()) {
                withClash { patchSelector(groupName, original) }
                states[index].now = original
            }
        }
        val sorted = results.sortedByDescending { it.second }
        val fastest = sorted.firstOrNull()?.takeIf { it.second > 0 }?.first?.name
        val display = sorted.map { (node, speed) ->
            val label = when {
                speed <= 0 -> "测速失败"
                speed >= 1024 * 1024 -> String.format("%.2f MB/s", speed / 1024 / 1024)
                else -> String.format("%.0f KB/s", speed / 1024)
            }
            node.copy(subtitle = if (node.name == fastest) "最快 · $label" else label)
        }
        design.updateGroup(index, display, group.type == "Selector", states[index], unorderedStates)
        design.showToast(
            if (fastest != null) "测完，最快: $fastest，已恢复原节点，点节点可切换"
            else "测完，全部失败，检查 Clash 是否已启动"
        )
    }

    private fun measureDownloadSpeed(): Double {
        // Prefer local mixed port so traffic surely goes through selected node;
        // fall back to TUN routing when mixed port is not listening.
        val viaProxy = runCatching {
            downloadOnce(NetProxy(NetProxy.Type.HTTP, InetSocketAddress("127.0.0.1", 7890)))
        }.getOrDefault(0.0)
        if (viaProxy > 0) return viaProxy
        return runCatching { downloadOnce(null) }.getOrDefault(0.0)
    }

    private fun downloadOnce(proxy: NetProxy?): Double {
        val url = URL("https://speed.cloudflare.com/__down?bytes=262144&r=" + System.nanoTime())
        val conn = (if (proxy != null) url.openConnection(proxy) else url.openConnection())
            as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 8000
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", "ClashSpeedTest")
        val start = System.nanoTime()
        var total = 0L
        try {
            conn.inputStream.use { input ->
                val buf = ByteArray(16384)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total >= 262144) break
                }
            }
        } finally {
            conn.disconnect()
        }
        val seconds = (System.nanoTime() - start) / 1e9
        if (total < 32768 || seconds <= 0) return 0.0
        return total / seconds
    }
}
