package com.github.kr328.clash

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.common.util.setUUID
import com.github.kr328.clash.design.R
import com.github.kr328.clash.remote.StatusClient
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.util.startClashService
import com.github.kr328.clash.util.stopClashService
import com.github.kr328.clash.util.withProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.UUID
import java.util.concurrent.TimeUnit

class ExternalControlActivity : Activity(), CoroutineScope by MainScope() {
    // 防重复点确认/重复弹窗导致并发导入卡死
    private val importing = AtomicBoolean(false)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)

        when (intent.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return finish()
                val url = uri.getQueryParameter("url")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return finish()
                handleImport(uri, url)
                return
            }

            Intents.ACTION_TOGGLE_CLASH, "com.github.metacubex.clash.meta.action.TOGGLE" -> {
                if (isClashRunning()) stopClash() else startClash()
            }

            Intents.ACTION_START_CLASH, "com.github.metacubex.clash.meta.action.START" -> {
                if (isClashRunning()) {
                    Toast.makeText(this, R.string.external_control_started, Toast.LENGTH_LONG).show()
                } else {
                    startClash()
                }
            }

            Intents.ACTION_STOP_CLASH, "com.github.metacubex.clash.meta.action.STOP" -> {
                stopClash()
            }
        }
        return finish()
    }

    /**
     * 网页一键导入: 不自动覆盖、不无条件新增。
     * 已有订阅配置时弹窗让用户自由选择要替换哪一条; 替换时原配置名字不变,
     * 只换订阅链接(自动更新间隔/密钥也保留原样)。也可以选择新增一条。
     * 选完进入保存页确认下载, 在保存页取消则 pending 被 release, 原配置不动。
     */
    private fun handleImport(uri: android.net.Uri, url: String) {
        val type = when (uri.getQueryParameter("type")?.lowercase(Locale.getDefault())) {
            "file" -> Profile.Type.File
            else -> Profile.Type.Url
        }
        val rawName = uri.getQueryParameter("name")?.trim()?.takeIf { it.isNotEmpty() }
        val importedName = rawName ?: getString(R.string.new_profile)
        val parsedInterval = uri.getQueryParameter("update-interval")?.toLongOrNull() ?: 0L
        val intervalMs = if (parsedInterval > 0) {
            TimeUnit.MINUTES.toMillis(parsedInterval.coerceAtLeast(15L))
        } else {
            0L
        }

        launch {
            // 服务没响应也不能无限等：10 秒超时就当没有已有配置走新增，界面不卡死
            val candidates = runCatching {
                withTimeoutOrNull(10_000) { withProfile { queryAll() } }
            }.getOrNull().orEmpty()
                .filter { it.type == Profile.Type.Url && it.imported }
                .sortedWith(compareByDescending<Profile> { it.active }.thenBy { it.name.lowercase(Locale.getDefault()) })

            if (isFinishing || isDestroyed) return@launch

            if (candidates.isEmpty()) {
                val done = runCatching {
                    withTimeoutOrNull(15_000) { createNew(type, importedName, url, intervalMs); true }
                }
                if (done.getOrNull() != true) {
                    Toast.makeText(this@ExternalControlActivity, "导入超时或失败，请重试", Toast.LENGTH_LONG).show()
                    finish()
                }
                return@launch
            }

            fun hostOf(s: String): String? = try {
                android.net.Uri.parse(s.trim()).host?.lowercase(Locale.getDefault())
            } catch (e: Exception) {
                null
            }
            val newHost = hostOf(url)

            // 预选最像的一条(同链接 > 同名+同域名 > 正在用的), 但只是预选, 用户可改选
            var checked = candidates.indexOfFirst { it.source.trim() == url }
            if (checked < 0 && rawName != null) {
                checked = candidates.indexOfFirst {
                    it.name.trim().equals(rawName, ignoreCase = true) &&
                        hostOf(it.source) != null && hostOf(it.source) == newHost
                }
            }
            if (checked < 0) checked = candidates.indexOfFirst { it.active }
            if (checked < 0) checked = 0

            val labels = candidates.map { p ->
                buildString {
                    append(p.name)
                    if (p.active) append(getString(R.string.import_choose_active_suffix))
                    hostOf(p.source)?.let { append(" · ").append(it) }
                }
            } + getString(R.string.import_choose_new, importedName)

            var selected = checked
            val night = resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
            val dialogTheme = if (night) {
                android.R.style.Theme_Material_Dialog_Alert
            } else {
                android.R.style.Theme_Material_Light_Dialog_Alert
            }

            AlertDialog.Builder(this@ExternalControlActivity, dialogTheme)
                .setTitle(R.string.import_choose_title)
                .setMessage(
                    getString(
                        R.string.import_choose_message,
                        newHost ?: url
                    )
                )
                .setSingleChoiceItems(labels.toTypedArray(), checked) { _, which ->
                    selected = which
                }
                .setPositiveButton(R.string.ok) { _, _ ->
                    if (!importing.compareAndSet(false, true)) return@setPositiveButton
                    Toast.makeText(this@ExternalControlActivity, "正在导入…", Toast.LENGTH_SHORT).show()
                    launch {
                        // 确认后重活全后台（withProfile 走 IO），15 秒超时明说失败，
                        // 绝不无限等服务/文件拷贝把界面卡死；失败原配置不动。
                        val done = runCatching {
                            withTimeoutOrNull(15_000) {
                                if (selected >= candidates.size) {
                                    createNew(type, importedName, url, intervalMs)
                                } else {
                                    replaceLinkOnly(candidates[selected], url)
                                }
                                true
                            }
                        }
                        if (done.getOrNull() != true) {
                            importing.set(false)
                            Toast.makeText(
                                this@ExternalControlActivity,
                                "导入超时或失败，原配置没动，请重试",
                                Toast.LENGTH_LONG
                            ).show()
                            finish()
                        }
                    }
                }
                .setNegativeButton(R.string.cancel) { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
        }
    }

    private suspend fun createNew(
        type: Profile.Type,
        name: String,
        url: String,
        intervalMs: Long
    ) {
        val uuid: UUID = withProfile {
            create(type, name).also { patch(it, name, url, intervalMs, null) }
        }
        openProperties(uuid)
    }

    private suspend fun replaceLinkOnly(existing: Profile, url: String) {
        // 原名字不变、自动更新间隔不变、密钥不变, 只换订阅链接
        withProfile {
            patch(existing.uuid, existing.name, url, existing.interval, existing.ageSecretKey)
        }
        Toast.makeText(
            this,
            getString(R.string.import_replaced_keep_name, existing.name),
            Toast.LENGTH_LONG
        ).show()
        openProperties(existing.uuid)
    }

    private fun openProperties(uuid: UUID) {
        if (isFinishing || isDestroyed) return
        startActivity(PropertiesActivity::class.intent.setUUID(uuid))
        finish()
    }

    private fun isClashRunning(): Boolean {
        return StatusClient(this).currentProfile() != null
    }

    private fun startClash() {
        val vpnRequest = startClashService()
        if (vpnRequest != null) {
            Toast.makeText(this, R.string.unable_to_start_vpn, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, R.string.external_control_started, Toast.LENGTH_LONG).show()
    }

    private fun stopClash() {
        stopClashService()
        Toast.makeText(this, R.string.external_control_stopped, Toast.LENGTH_LONG).show()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
