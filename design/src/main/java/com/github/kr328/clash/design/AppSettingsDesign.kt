package com.github.kr328.clash.design

import android.content.Context
import android.view.View
import com.github.kr328.clash.core.model.ConfigurationOverride
import com.github.kr328.clash.design.databinding.DesignSettingsCommonBinding
import com.github.kr328.clash.design.model.Behavior
import com.github.kr328.clash.design.model.DarkMode
import com.github.kr328.clash.design.preference.*
import com.github.kr328.clash.design.store.UiStore
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.design.util.applyFrom
import com.github.kr328.clash.design.util.bindAppBarElevation
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.root
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.store.ServiceStore
import kotlinx.coroutines.launch

// 常用设置: 5 items only (v2.11.50). Others removed from here,
// defaults unchanged; IPv6 lives in 排查 (AdvancedActivity).
class AppSettingsDesign(
    context: Context,
    uiStore: UiStore,
    srvStore: ServiceStore,
    behavior: Behavior,
    running: Boolean,
    configuration: ConfigurationOverride,
) : Design<AppSettingsDesign.Request>(context) {
    enum class Request {
        ReCreateAllActivities, StartAccessControlList
    }

    private val binding = DesignSettingsCommonBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    init {
        binding.surface = surface

        binding.activityBarLayout.applyFrom(context)

        binding.scrollRoot.bindAppBarElevation(binding.activityBarLayout)

        // 允许局域网连接: null = 未设置 = 关; 开关真接核心 allow-lan
        val lan = object {
            var enabled: Boolean
                get() = configuration.allowLan == true
                set(value) { configuration.allowLan = value }
        }
        // 只显示 WiFi 网卡的局域网地址: 移动数据/TUN 的 10.x 地址
        // 电脑填了连不上, 不能拿来当共享地址 (v2.11.51)
        val lanIp = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && it.name.startsWith("wlan") }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<java.net.Inet4Address>()
                .firstOrNull { addr ->
                    val b = addr.address
                    val o1 = b[0].toInt() and 0xFF
                    val o2 = b[1].toInt() and 0xFF
                    (o1 == 192 && o2 == 168) || (o1 == 172 && o2 in 16..31)
                }
                ?.hostAddress
        }.getOrNull()
        val lanPort = configuration.mixedPort ?: 7890

        val screen = preferenceScreen(context) {
            category(R.string.app)

            switch(
                value = behavior::autoRestart,
                icon = R.drawable.ic_baseline_restore,
                title = R.string.auto_restart,
                summary = R.string.allow_clash_auto_restart,
            )

            selectableList(
                value = uiStore::darkMode,
                values = DarkMode.values(),
                valuesText = arrayOf(
                    R.string.follow_system_android_10,
                    R.string.always_light,
                    R.string.always_dark
                ),
                icon = R.drawable.ic_baseline_brightness_4,
                title = R.string.dark_mode
            ) {
                listener = OnChangedListener {
                    requests.trySend(Request.ReCreateAllActivities)
                }
            }

            switch(
                value = srvStore::dynamicNotification,
                icon = R.drawable.ic_baseline_domain,
                title = R.string.show_traffic,
                summary = R.string.show_traffic_summary
            ) {
                // 运行中锁定是故意的: 通知栏流量开关要重启服务才生效
                enabled = !running
                if (running) summary = "运行中不能改，停了 Clash 再改"
            }

            category(R.string.network)

            switch(
                value = uiStore::enableVpn,
                icon = R.drawable.ic_baseline_vpn_lock,
                title = R.string.route_system_traffic,
                summary = R.string.routing_via_vpn_service
            ) {
                enabled = !running
                if (running) summary = "运行中不能改，停了 Clash 再改"
            }

            switch(
                value = lan::enabled,
                title = R.string.allow_lan,
            ) {
                summary = if (lanIp != null) {
                    "电脑/平板填代理 $lanIp:$lanPort 就能共享上网；不用时关着"
                } else {
                    "连上 WiFi 后显示共享地址；不用时关着"
                }
            }

            // 应用单独直连 (v2.11.64): 原在排查页最底部叫访问控制, 埋太深找不到,
            // 提到常用设置. 模式+选应用一起, 运行中锁定明说, 改完重启生效.
            category(R.string.per_app_direct)

            selectableList(
                value = srvStore::accessControlMode,
                values = AccessControlMode.values(),
                valuesText = arrayOf(
                    R.string.allow_all_apps,
                    R.string.allow_selected_apps,
                    R.string.deny_selected_apps
                ),
                icon = R.drawable.ic_baseline_vpn_lock,
                title = R.string.access_control_mode
            ) {
                enabled = !running
                if (running) summary = "运行中不能改，停了 Clash 再改，改完重启生效"
            }

            clickable(
                title = R.string.access_control_packages,
                summary = R.string.access_control_packages_summary,
            ) {
                enabled = !running
                if (running) summary = "运行中不能改，停了 Clash 再选应用"
                clicked {
                    requests.trySend(Request.StartAccessControlList)
                }
            }
        }

        binding.content.addView(screen.root)

        if (running) {
            launch {
                showToast(R.string.options_unavailable, ToastDuration.Indefinite)
            }
        }
    }
}
