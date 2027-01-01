package com.github.kr328.clash
import com.github.kr328.clash.service.LegacyCleanup

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.common.util.ticker
import com.github.kr328.clash.design.MainDesign
import com.github.kr328.clash.design.NodeSheet
import com.github.kr328.clash.design.dialog.requestModelTextInput
import com.github.kr328.clash.design.util.showExceptionToast
import com.github.kr328.clash.design.util.localizeError
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.util.withClash
import com.github.kr328.clash.util.withProfile
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.bridge.*
import com.github.kr328.clash.core.model.ProxySort
import com.github.kr328.clash.core.util.trafficTotalBytes
import com.github.kr328.clash.service.model.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import com.github.kr328.clash.design.R as DesignR

class MainActivity : BaseActivity<MainDesign>() {
    private var refreshing = false
    private var healthChecked = false
    private var tick = 0
    private var lastTotal = -1L
    private val airportStore by lazy { AirportStore(this) }
    private var lastTime = 0L
    private var activeProfileKey = "default"
    private var activeProfileName: String? = null
    private var lastLeafNode = ""

    private companion object {
        const val SELECTOR_GROUP = "节点选择·自动/手动"
        const val AUTO_NODE = "自动优选·最低延迟（点此恢复自动）"
    }

    /**
     * 0.8s splash: cat icon fades/scales in, purple ring expands,
     * then overlay fades out. Runs in parallel, never blocks loading.
     */
    private fun showSplashAnimation() {
        try {
            val decor = window.decorView as ViewGroup
            val density = resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()

            val overlay = FrameLayout(this).apply {
                setBackgroundColor(Color.parseColor("#101018"))
                isClickable = false
                isFocusable = false
            }
            val ring = android.view.View(this).apply {
                setBackgroundResource(R.drawable.splash_ring)
                alpha = 0f
                scaleX = 0.6f
                scaleY = 0.6f
            }
            overlay.addView(
                ring,
                FrameLayout.LayoutParams(dp(150), dp(150), Gravity.CENTER)
            )
            val icon = ImageView(this).apply {
                setImageResource(R.mipmap.ic_launcher)
                alpha = 0f
                scaleX = 0.7f
                scaleY = 0.7f
            }
            overlay.addView(
                icon,
                FrameLayout.LayoutParams(dp(96), dp(96), Gravity.CENTER)
            )
            val label = TextView(this).apply {
                text = "Clash"
                setTextColor(Color.WHITE)
                textSize = 20f
                alpha = 0f
                gravity = Gravity.CENTER
            }
            overlay.addView(
                label,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                ).apply { topMargin = dp(110) }
            )
            decor.addView(
                overlay,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            icon.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(380).start()
            ring.animate().alpha(0.9f).scaleX(1.45f).scaleY(1.45f).setDuration(650).start()
            label.animate().alpha(1f).setStartDelay(180).setDuration(300).start()
            overlay.postDelayed({
                overlay.animate().alpha(0f).setDuration(220).withEndAction {
                    decor.removeView(overlay)
                }.start()
            }, 800)
        } catch (e: Exception) {
            // Splash must never break startup.
        }
    }

    private fun backgroundFile(): File = File(filesDir, "main_background")

    override suspend fun main() {
        showSplashAnimation()

        val design = MainDesign(this)

        setContentDesign(design)

        design.fetch()
        design.setUpdateLog(lastUpdateText())
        design.setBackgroundImage(backgroundFile().takeIf { it.exists() })

        this@MainActivity.launch {
            design.silentAutoUpdate()
        }

        val ticker = ticker(TimeUnit.SECONDS.toMillis(1))

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ActivityStart,
                        Event.ServiceRecreated,
                        Event.ClashStop, Event.ClashStart,
                        Event.ProfileLoaded, Event.ProfileChanged -> design.fetch()
                        Event.ProfileUpdateCompleted -> {
                            design.fetch()
                            LegacyCleanup.run(this@MainActivity)

                            if (refreshing) {
                                refreshing = false
                                design.setRefreshing(false)
                                design.showToast(DesignR.string.orion_refresh_ok, ToastDuration.Short)
                            }
                        }
                        Event.ProfileUpdateFailed -> {
                            if (refreshing) {
                                refreshing = false
                                design.setRefreshing(false)
                                design.showToast(DesignR.string.orion_refresh_fail, ToastDuration.Short)
                            }
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        MainDesign.Request.ToggleStatus -> {
                            if (clashRunning)
                                stopClashService()
                            else
                                design.startClash()
                        }
                        MainDesign.Request.OpenProxy -> {
                            if (clashRunning) {
                                NodeSheet(
                                    this@MainActivity,
                                    this@MainActivity,
                                    loadNames = {
                                        withClash {
                                            queryProxyGroupNames(true).ifEmpty { queryProxyGroupNames(false) }
                                        }
                                    },
                                    loadGroup = { name ->
                                        withClash { queryProxyGroup(name, uiStore.proxySort) }
                                    },
                                    selectNode = { group, node ->
                                        withClash { patchSelector(group, node) }
                                    },
                                    testGroup = { group, _ ->
                                        withClash { healthCheck(group) }
                                    },
                                    openFull = { startActivity(ProxyActivity::class.intent) },
                                    onChanged = { design.fetchCurrentNode() },
                                ).show()
                            } else {
                                design.showToast(DesignR.string.tap_to_start, ToastDuration.Short)
                            }
                        }
                        MainDesign.Request.SwitchMode -> {
                            if (clashRunning) {
                                val picked = design.showModeDialog(design.lastMode)

                                if (picked != null && picked != design.lastMode) {
                                    withClash {
                                        val o = queryOverride(Clash.OverrideSlot.Session)

                                        o.mode = picked

                                        patchOverride(Clash.OverrideSlot.Session, o)
                                    }

                                    design.setMode(picked)
                                    design.fetchCurrentNode()
                                }
                            }
                        }
                        MainDesign.Request.PrevProfile, MainDesign.Request.NextProfile -> {
                            val next = it == MainDesign.Request.NextProfile
                            val all = withProfile { queryAll() }.filter { p -> p.imported }
                            val idx = all.indexOfFirst { p -> p.active }

                            if (all.size > 1 && idx >= 0) {
                                val target = all[(idx + (if (next) 1 else all.size - 1)) % all.size]

                                design.animateProfileSwitch(next)
                                withProfile { setActive(target) }
                                design.fetch()
                            }
                        }
                        MainDesign.Request.EditLink -> {
                            when (design.showLinkMenu(airportStore.autoDaily)) {
                                0 -> this@MainActivity.launch { design.manualEditLink() }
                                1 -> {
                                    airportStore.autoDaily = !airportStore.autoDaily

                                    design.showToast(
                                        if (airportStore.autoDaily) DesignR.string.orion_auto_enabled
                                        else DesignR.string.orion_auto_disabled,
                                        ToastDuration.Short
                                    )
                                }
                                2 -> design.showUpdateLogDialog(airportStore.readUpdateLog())
                                else -> Unit
                            }
                        }
                        MainDesign.Request.RestoreAuto,
                        MainDesign.Request.ToggleAuto -> {
                            if (clashRunning) {
                                try {
                                    val nowAuto = withClash {
                                        val group = queryProxyGroup(SELECTOR_GROUP, ProxySort.Default)
                                        val auto = group.now == AUTO_NODE
                                        patchSelector(
                                            SELECTOR_GROUP,
                                            if (auto) lastLeafNode.ifEmpty { AUTO_NODE } else AUTO_NODE
                                        )
                                        auto
                                    }
                                    design.showToast(
                                        if (nowAuto) DesignR.string.orion_manual_locked
                                        else DesignR.string.orion_restored_auto,
                                        ToastDuration.Short
                                    )
                                    design.fetchCurrentNode()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    design.showExceptionToast(e)
                                    design.fetchCurrentNode()
                                }
                            } else {
                                design.showToast(DesignR.string.tap_to_start, ToastDuration.Short)
                                design.fetchCurrentNode()
                            }
                        }
                        MainDesign.Request.PrevNode, MainDesign.Request.NextNode -> {
                            if (clashRunning) {
                                val next = it == MainDesign.Request.NextNode
                                try {
                                    val picked = withClash {
                                        val group = queryProxyGroup(SELECTOR_GROUP, ProxySort.Default)
                                        val nodes = group.proxies.map { p -> p.name }
                                            .filter { n -> n != AUTO_NODE }
                                        if (nodes.isEmpty()) {
                                            null
                                        } else {
                                            val idx = nodes.indexOf(group.now)
                                            val target = when {
                                                idx < 0 -> if (next) nodes.first() else nodes.last()
                                                next -> nodes[(idx + 1) % nodes.size]
                                                else -> nodes[(idx + nodes.size - 1) % nodes.size]
                                            }
                                            patchSelector(SELECTOR_GROUP, target)
                                            target
                                        }
                                    }
                                    if (picked != null) {
                                        design.showToast(picked, ToastDuration.Short)
                                    }
                                    design.fetchCurrentNode()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    design.showExceptionToast(e)
                                }
                            } else {
                                design.showToast(DesignR.string.tap_to_start, ToastDuration.Short)
                            }
                        }
                        MainDesign.Request.OpenAirportSite -> design.openAirportSite()
                        MainDesign.Request.OpenProfiles ->
                            startActivity(ProfilesActivity::class.intent)
                        MainDesign.Request.OpenProviders ->
                            startActivity(ProvidersActivity::class.intent)
                        MainDesign.Request.OpenLogs -> {
                            if (LogcatService.running) {
                                startActivity(LogcatActivity::class.intent)
                            } else {
                                startActivity(LogsActivity::class.intent)
                            }
                        }
                        MainDesign.Request.OpenSettings ->
                            startActivity(SettingsActivity::class.intent)
                        MainDesign.Request.OpenHelp ->
                            startActivity(HelpActivity::class.intent)
                        MainDesign.Request.OpenAbout ->
                            design.showAbout(queryAppVersionName())
                        MainDesign.Request.ChangeBackground -> {
                            val uri = startActivityForResult(
                                ActivityResultContracts.GetContent(),
                                "image/*"
                            )

                            if (uri != null) {
                                withContext(Dispatchers.IO) {
                                    contentResolver.openInputStream(uri)?.use { input ->
                                        FileOutputStream(backgroundFile()).use { output ->
                                            input.copyTo(output)
                                        }
                                    }
                                }

                                design.setBackgroundImage(backgroundFile())
                                design.showToast(DesignR.string.background_changed, ToastDuration.Short)
                            }
                        }
                        MainDesign.Request.RestoreBackground -> {
                            backgroundFile().delete()

                            design.setBackgroundImage(null)
                            design.showToast(DesignR.string.background_restored, ToastDuration.Short)
                        }
                        MainDesign.Request.RefreshProfile -> design.refreshActiveProfile()
                    }
                }
                if (clashRunning) {
                    ticker.onReceive {
                        design.fetchTraffic()

                        tick++
                        if (tick % 5 == 0) {
                            design.fetchCurrentNode()
                        }
                    }
                }
            }
        }
    }

    private suspend fun MainDesign.fetch() {
        setClashRunning(clashRunning)

        val state = withClash {
            queryTunnelState()
        }
        val providers = withClash {
            queryProviders()
        }

        setMode(state.mode)
        setHasProviders(providers.isNotEmpty())

        fetchCurrentNode()

        withProfile {
            val active = queryActive()
            activeProfileKey = active?.uuid?.toString() ?: "default"
            activeProfileName = active?.name
            setAirportSite(
                airportStore.siteFor(activeProfileKey),
                airportStore.siteNameFor(activeProfileKey).ifEmpty { active?.name ?: "" }
            )
            setProfileName(active?.name)
            val imported = queryAll().filter { p -> p.imported }
            setProfileIndex(imported.size, imported.indexOfFirst { p -> p.active })
            setSubscription(
                active != null,
                active?.total ?: 0L,
                active?.upload ?: 0L,
                active?.download ?: 0L,
                active?.expire ?: 0L
            )
        }
    }

    private suspend fun MainDesign.fetchCurrentNode() {
        if (!clashRunning) {
            healthChecked = false
            lastTotal = -1L
            setCurrentNode(null)
            setNodeMode(null)
            return
        }

        try {
            val result = withClash {
                val names = queryProxyGroupNames(false)
                var groupName = names.firstOrNull() ?: return@withClash Triple("", null as String?, "")
                var title = ""
                var delayMs = 0
                var rootGroup = groupName
                var rootNow = ""

                for (i in 0 until 5) {
                    val group = queryProxyGroup(groupName, ProxySort.Default)
                    val picked = group.proxies.firstOrNull { it.name == group.now }

                    if (i == 0) {
                        rootGroup = groupName
                        rootNow = group.now
                    }
                    title = picked?.title ?: group.now
                    delayMs = picked?.delay ?: 0

                    if (picked != null && picked.isGroup && names.contains(picked.name)) {
                        groupName = picked.name
                    } else {
                        break
                    }
                }

                val text = if (title.isEmpty()) null
                else if (delayMs > 0) "$title · ${delayMs}ms"
                else title

                Triple(rootGroup, text, rootNow)
            }

            result.second?.let { nodeText ->
                lastLeafNode = nodeText.substringBefore(" · ")
            }
            setCurrentNode(result.second)
            setNodeMode(
                when {
                    result.third.startsWith("自动优选") -> true
                    result.first.startsWith("节点选择") && result.third.isNotEmpty() -> false
                    else -> null
                }
            )

            if (!healthChecked && result.first.isNotEmpty()) {
                healthChecked = true

                this@MainActivity.launch {
                    try {
                        withClash { healthCheck(result.first) }
                        fetchCurrentNode()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
        }
    }

    private suspend fun MainDesign.fetchTraffic() {
        withClash {
            val total = queryTrafficTotal()
            val totalBytes = total.trafficTotalBytes()
            val now = SystemClock.elapsedRealtime()
            var speed = ""

            if (lastTotal >= 0 && now > lastTime) {
                val bps = ((totalBytes - lastTotal) * 1000 / (now - lastTime)).coerceAtLeast(0L)

                speed = "\u2195 " + formatSpeed(bps) + " \u00b7 "
            }

            lastTotal = totalBytes
            lastTime = now

            setForwarded(total, speed)
        }
    }


    private suspend fun MainDesign.maybePromptAirportSite(link: String) {
        if (airportStore.siteFor(activeProfileKey).isNotEmpty()) return
        val host = try {
            android.net.Uri.parse(link).host
        } catch (e: Exception) {
            null
        } ?: return
        if (showConfirmAirportSite(host)) {
            airportStore.setSiteFor(activeProfileKey, "https://" + host)
            refreshAirportSite()
            showToast(DesignR.string.orion_airport_site_saved, ToastDuration.Short)
        }
    }

    private suspend fun MainDesign.editAirportSite() {
        val picked = requestModelTextInput(
            initial = airportStore.siteFor(activeProfileKey),
            title = getString(DesignR.string.orion_airport_site),
            reset = getString(DesignR.string.orion_paste_clipboard),
            hint = getString(DesignR.string.orion_airport_site_hint),
            error = getString(DesignR.string.invalid_url),
            validator = { text -> isHttpLink(text.trim()) }
        )
        val url: String? = if (picked == null) readClipboardLink() else picked.trim()
        if (url == null) {
            showToast(DesignR.string.invalid_url, ToastDuration.Short)
        } else {
            airportStore.setSiteFor(activeProfileKey, url)
            refreshAirportSite()
            showToast(DesignR.string.orion_airport_site_saved, ToastDuration.Short)
        }
    }

    private suspend fun MainDesign.refreshAirportSite() {
        setAirportSite(
            airportStore.siteFor(activeProfileKey),
            airportStore.siteNameFor(activeProfileKey).ifEmpty { activeProfileName ?: "" }
        )
    }

    private suspend fun MainDesign.editAirportName() {
        val picked = requestModelTextInput(
            initial = airportStore.siteNameFor(activeProfileKey)
                .ifEmpty { activeProfileName ?: "" },
            title = getString(DesignR.string.orion_airport_site_name),
            reset = getString(DesignR.string.orion_paste_clipboard),
            hint = getString(DesignR.string.orion_airport_name_hint),
            error = getString(DesignR.string.empty_name),
            validator = { text -> text.trim().isNotEmpty() }
        )
        if (picked != null) {
            airportStore.setSiteNameFor(activeProfileKey, picked.trim())
            refreshAirportSite()
            showToast(DesignR.string.orion_airport_name_saved, ToastDuration.Short)
        }
    }

    private suspend fun MainDesign.openAirportSite() {
        val url = airportStore.siteFor(activeProfileKey)
        if (url.isEmpty()) {
            editAirportSite()
            return
        }
        val choice = showAirportSiteMenu()
        when (choice) {
            0, 1 -> {
                // Built-in page: login (cookies/storage) is isolated per
                // profile, never shared between profiles. Menu item 1 also
                // refreshes this profile's own subscription in background.
                val keyAtOpen = activeProfileKey
                val nameAtOpen = airportStore.siteNameFor(keyAtOpen)
                    .ifEmpty { activeProfileName ?: "" }
                if (choice == 1) {
                    // One tap: open the site and update this profile now.
                    this@MainActivity.launch { refreshActiveProfile() }
                }
                val intent = Intent(this@MainActivity, AirportWebActivity::class.java)
                    .putExtra(AirportWebActivity.EXTRA_URL, url)
                    .putExtra(AirportWebActivity.EXTRA_PROFILE_KEY, keyAtOpen)
                    .putExtra(AirportWebActivity.EXTRA_PROFILE_NAME, nameAtOpen)
                this@MainActivity.launch {
                    val result = startActivityForResult(
                        ActivityResultContracts.StartActivityForResult(), intent
                    )
                    val data = result.data
                    val link = data?.getStringExtra(AirportWebActivity.EXTRA_IMPORT_URL)
                    if (result.resultCode == RESULT_OK && link != null) {
                        importFromSite(
                            data?.getStringExtra(AirportWebActivity.EXTRA_PROFILE_KEY).orEmpty(), link
                        )
                    } else if (result.resultCode == RESULT_OK &&
                        data?.getBooleanExtra(AirportWebActivity.EXTRA_UPDATE_SUBSCRIPTION, false) == true &&
                        data.getStringExtra(AirportWebActivity.EXTRA_PROFILE_KEY) == activeProfileKey
                    ) {
                        refreshActiveProfile()
                    }
                }
            }
            2 -> editAirportSite()
            3 -> editAirportName()
            4 -> {
                airportStore.setSiteFor(activeProfileKey, "")
                refreshAirportSite()
                showToast(DesignR.string.orion_airport_site_cleared, ToastDuration.Short)
            }
            else -> Unit
        }
    }

    /** 覆盖打开官网的那个配置（名字不变、只换链接），或另建一个。 */
    private suspend fun MainDesign.importFromSite(key: String, link: String) {
        val target = withProfile { queryAll() }
            .firstOrNull { it.uuid.toString() == key && it.type == Profile.Type.Url }

        val choice: Int = suspendCancellableCoroutine { c ->
            val builder = AlertDialog.Builder(this@MainActivity)
                .setTitle("导入订阅")
                .setMessage(
                    if (target != null) "用新链接覆盖「${target.name}」，还是新建一个配置？"
                    else "新建一个配置？"
                )
                .setNeutralButton("新建配置") { _, _ -> c.resume(2) }
                .setNegativeButton("取消") { _, _ -> c.resume(0) }
                .setOnCancelListener { c.resume(0) }
            if (target != null) {
                builder.setPositiveButton("覆盖原配置") { _, _ -> c.resume(1) }
            }
            val dialog = builder.show()
            c.invokeOnCancellation { dialog.dismiss() }
        }
        if (choice == 0) return

        setRefreshing(true)
        showToast("正在下载订阅…", ToastDuration.Short)
        try {
            if (choice == 1 && target != null) {
                patchActiveLink(target, link)
            } else {
                val name = android.net.Uri.parse(link).host ?: "新配置"
                val uuid = withProfile { create(Profile.Type.Url, name) }
                try {
                    withProfile {
                        patch(uuid, name, link, 0L, null)
                        commit(uuid)
                    }
                } catch (e: Exception) {
                    withProfile { delete(uuid) }
                    throw e
                }
            }
            showToast("导入成功", ToastDuration.Short)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showExceptionToast(e)
        } finally {
            setRefreshing(false)
            fetch()
        }
    }

    private suspend fun MainDesign.manualEditLink() {
        val active = withProfile { queryActive() }

        if (active == null || active.type != Profile.Type.Url) {
            showToast(DesignR.string.orion_link_only_url, ToastDuration.Short)
            return
        }

        val picked = requestModelTextInput(
            initial = active.source,
            title = getString(DesignR.string.orion_edit_link),
            reset = getString(DesignR.string.orion_paste_clipboard),
            hint = getString(DesignR.string.orion_link_hint),
            error = getString(DesignR.string.invalid_url),
            validator = { text -> isHttpLink(text.trim()) }
        )
        val link: String? = if (picked == null) readClipboardLink() else picked.trim()

        if (link == null) {
            showToast(DesignR.string.invalid_url, ToastDuration.Short)
        } else if (link != active.source) {
            setRefreshing(true)

            try {
                patchActiveLink(active, link)
                maybePromptAirportSite(link)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showExceptionToast(e)
            } finally {
                setRefreshing(false)
                fetch()
            }
        }
    }

    private suspend fun MainDesign.refreshActiveProfile() {
        if (refreshing) return
        val active = withProfile { queryActive() }

        if (active == null || !active.imported || active.type == Profile.Type.File) {
            showToast(DesignR.string.orion_add_profile, ToastDuration.Short)
            return
        }

        refreshing = true
        setRefreshing(true)
        showToast(DesignR.string.orion_refresh_started, ToastDuration.Short)

        // Always the active profile's own link: profiles never share links.
        withProfile { update(active.uuid) }

        launch {
            delay(20000)

            if (refreshing) {
                refreshing = false
                setRefreshing(false)
            }

            fetch()
        }
    }

    private suspend fun MainDesign.silentAutoUpdate() {
        if (!airportStore.autoDaily) return

        val now = System.currentTimeMillis()

        // 以自然日为界：今天 0 点之后已更新过就不再重复（配合凌晨 0 点闹钟）
        val todayMidnight = java.util.Calendar.getInstance().apply {
            timeInMillis = now
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

        if (airportStore.lastAuto >= todayMidnight) return

        try {
            // No airport account anymore: refresh the active profile from
            // its own subscription link only, never another profile's.
            val active = withProfile { queryActive() }

            if (active == null || active.type != Profile.Type.Url) return

            withProfile { update(active.uuid) }

            airportStore.lastAuto = now
            airportStore.appendUpdateLog("自动更新成功：" + active.name)
            setUpdateLog(lastUpdateText())

            fetch()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            airportStore.appendUpdateLog("自动更新失败：" + localizeError(e.message))
            setUpdateLog(lastUpdateText())
            showToast(DesignR.string.orion_auto_failed, ToastDuration.Long)
        }
    }

    private fun lastUpdateText(): String? {
        val first = airportStore.readUpdateLog().lines().firstOrNull() ?: return null
        return getString(DesignR.string.orion_last_update, first)
    }

    private suspend fun patchActiveLink(active: Profile, link: String) {
        if (link == active.source) {
            withProfile { update(active.uuid) }
            return
        }

        try {
            withProfile {
                // Name, interval and key stay; only this profile's link changes.
                patch(active.uuid, active.name, link, active.interval, active.ageSecretKey)
                commit(active.uuid)
            }
        } catch (e: Exception) {
            withProfile { release(active.uuid) }
            throw e
        }
    }

    private fun isHttpLink(text: String): Boolean {
        return text.startsWith("http://") || text.startsWith("https://")
    }

    private fun readClipboardLink(): String? {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()?.trim()

        return if (text != null && isHttpLink(text)) text else null
    }

    private fun formatSpeed(bytesPerSecond: Long): String {
        return when {
            bytesPerSecond >= 1_048_576L -> String.format("%.1f MB/s", bytesPerSecond / 1_048_576.0)
            bytesPerSecond >= 1024L -> String.format("%.0f KB/s", bytesPerSecond / 1024.0)
            else -> "$bytesPerSecond B/s"
        }
    }

    private suspend fun MainDesign.startClash() {
        val active = withProfile { queryActive() }

        if (active == null || !active.imported) {
            showToast(DesignR.string.no_profile_selected, ToastDuration.Long) {
                setAction(DesignR.string.profiles) {
                    startActivity(ProfilesActivity::class.intent)
                }
            }

            return
        }

        val vpnRequest = startClashService()

        try {
            if (vpnRequest != null) {
                val result = startActivityForResult(
                    ActivityResultContracts.StartActivityForResult(),
                    vpnRequest
                )

                if (result.resultCode == RESULT_OK)
                    startClashService()
            }
        } catch (e: Exception) {
            design?.showToast(DesignR.string.unable_to_start_vpn, ToastDuration.Long)
        }
    }

    private suspend fun queryAppVersionName(): String {
        return withContext(Dispatchers.IO) {
            packageManager.getPackageInfo(packageName, 0).versionName + "\n" + Bridge.nativeCoreVersion().replace("_", "-")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val requestPermissionLauncher =
                registerForActivityResult(RequestPermission()
                ) { isGranted: Boolean ->
                }
            if (ContextCompat.checkSelfPermission(
                    this,
                    android.Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        setupShortcuts()
    }

    private fun setupShortcuts() {
        // Skip dynamic shortcut setup when the app icon is hidden.
        if (uiStore.hideAppIcon) return

        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS or
            Intent.FLAG_ACTIVITY_NO_ANIMATION

        val toggle = ShortcutInfoCompat.Builder(this, "toggle_clash")
            .setShortLabel(getString(DesignR.string.shortcut_toggle_short))
            .setLongLabel(getString(DesignR.string.shortcut_toggle_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_all))
            .setIntent(
                Intent(Intents.ACTION_TOGGLE_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(0)
            .build()

        val start = ShortcutInfoCompat.Builder(this, "start_clash")
            .setShortLabel(getString(DesignR.string.shortcut_start_short))
            .setLongLabel(getString(DesignR.string.shortcut_start_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_on))
            .setIntent(
                Intent(Intents.ACTION_START_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(1)
            .build()

        val stop = ShortcutInfoCompat.Builder(this, "stop_clash")
            .setShortLabel(getString(DesignR.string.shortcut_stop_short))
            .setLongLabel(getString(DesignR.string.shortcut_stop_long))
            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_toggle_off))
            .setIntent(
                Intent(Intents.ACTION_STOP_CLASH)
                    .setClassName(this, ExternalControlActivity::class.java.name)
                    .addFlags(flags)
            )
            .setRank(2)
            .build()

        ShortcutManagerCompat.setDynamicShortcuts(this, listOf(toggle, start, stop))
    }
}
