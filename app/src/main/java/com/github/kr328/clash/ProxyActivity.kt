package com.github.kr328.clash

import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.Proxy
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.isActive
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
                                    group.proxies.map { p ->
                                        val b = NodeRegionChecker.cached(this@ProxyActivity, p.name)?.badge().orEmpty()
                                        if (b.isEmpty()) p else p.copy(subtitle = listOf(p.subtitle, b).filter { s -> s.isNotBlank() }.joinToString(" · "))
                                    },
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
                                // 真实地区识别：逐个切候选节点探出口。自动组只留识别为真的，
                                // 假/可疑/未测排除（内核读 node_region_verdicts.json 改写配置）；
                                // 手动锁定节点只标记，测完恢复，不抢手动选择。
                                runCatching {
                                    val manualName = "节点选择·新日美（自动/手动）"
                                    val group = withClash { queryProxyGroup(manualName, uiStore.proxySort) }
                                    val original = group.now
                                    group.proxies.filter { p -> !p.isGroup && NodeRegionChecker.claimed(p.name) != null }
                                        .take(30).forEach { p ->
                                            withClash { patchSelector(manualName, p.name) }
                                            kotlinx.coroutines.delay(600)
                                            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                NodeRegionChecker.probe(p.name, p.delay)
                                            }
                                            NodeRegionChecker.store(this@ProxyActivity, p.name, r)
                                        }
                                    // 重载配置让自动组按新识别结果过滤（只留真节点）
                                    NodeRegionChecker.exportVerdicts(this@ProxyActivity)
                                    withProfile { queryActive()?.let { a -> setActive(a) } }
                                    // 原来手动锁定的，恢复手动；原来自动的，重载后即自动
                                    if (original.isNotBlank() && !original.startsWith("自动优选")) {
                                        runCatching { withClash { patchSelector(manualName, original) } }
                                    }
                                }
                                design.requests.send(ProxyDesign.Request.ReloadAll)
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
}