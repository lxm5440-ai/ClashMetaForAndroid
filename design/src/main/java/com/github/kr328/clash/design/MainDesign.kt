package com.github.kr328.clash.design

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Context
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import androidx.appcompat.app.AlertDialog
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignMainBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

class MainDesign(context: Context) : Design<MainDesign.Request>(context) {
    enum class Request {
        ToggleStatus,
        OpenProxy,
        OpenProfiles,
        OpenProviders,
        OpenLogs,
        OpenSettings,
        OpenHelp,
        OpenAbout,
        RefreshProfile,
    }

    private val binding = DesignMainBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    suspend fun setProfileName(name: String?) {
        withContext(Dispatchers.Main) {
            binding.profileName = name
        }
    }

    private var spinAnim: ObjectAnimator? = null
    private var pulseAnim: ObjectAnimator? = null
    private var refreshAnim: ObjectAnimator? = null

    private fun updateAnim(running: Boolean) {
        if (running) {
            binding.ringGlow.visibility = View.VISIBLE
            if (spinAnim == null) {
                spinAnim = ObjectAnimator.ofFloat(binding.ringOuter, View.ROTATION, 0f, 360f).apply {
                    duration = 18000
                    repeatCount = ObjectAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    start()
                }
            }
            if (pulseAnim == null) {
                pulseAnim = ObjectAnimator.ofPropertyValuesHolder(
                    binding.ringGlow,
                    PropertyValuesHolder.ofFloat(View.ALPHA, 0.35f, 1f),
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 0.92f, 1.08f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.92f, 1.08f)
                ).apply {
                    duration = 1800
                    repeatCount = ObjectAnimator.INFINITE
                    repeatMode = ObjectAnimator.REVERSE
                    interpolator = AccelerateDecelerateInterpolator()
                    start()
                }
            }
        } else {
            spinAnim?.cancel()
            spinAnim = null
            pulseAnim?.cancel()
            pulseAnim = null
            binding.ringOuter.rotation = 0f
            binding.ringGlow.visibility = View.INVISIBLE
        }
    }

    suspend fun setClashRunning(running: Boolean) {
        withContext(Dispatchers.Main) {
            binding.clashRunning = running
            updateAnim(running)
        }
    }

    suspend fun setCurrentNode(text: String?) {
        withContext(Dispatchers.Main) {
            binding.currentNode = text
        }
    }

    suspend fun setRefreshing(refreshing: Boolean) {
        withContext(Dispatchers.Main) {
            if (refreshing) {
                if (refreshAnim == null) {
                    refreshAnim = ObjectAnimator.ofFloat(binding.refreshIcon, View.ROTATION, 0f, 360f).apply {
                        duration = 900
                        repeatCount = ObjectAnimator.INFINITE
                        interpolator = LinearInterpolator()
                        start()
                    }
                }
            } else {
                refreshAnim?.cancel()
                refreshAnim = null
                binding.refreshIcon.rotation = 0f
            }
        }
    }

    suspend fun setForwarded(value: Long) {
        withContext(Dispatchers.Main) {
            binding.forwarded = value.trafficTotal()
        }
    }

    suspend fun setMode(mode: TunnelState.Mode) {
        withContext(Dispatchers.Main) {
            binding.mode = when (mode) {
                TunnelState.Mode.Direct -> context.getString(R.string.direct_mode)
                TunnelState.Mode.Global -> context.getString(R.string.global_mode)
                TunnelState.Mode.Rule -> context.getString(R.string.rule_mode)
                else -> context.getString(R.string.rule_mode)
            }
        }
    }

    suspend fun setHasProviders(has: Boolean) {
        withContext(Dispatchers.Main) {
            binding.hasProviders = has
        }
    }

    suspend fun setSubscription(hasProfile: Boolean, total: Long, upload: Long, download: Long, expire: Long) {
        withContext(Dispatchers.Main) {
            val c = context
            val used = upload + download
            val none = "--"

            if (!hasProfile) {
                binding.subNormal = false
                binding.subStatus = c.getString(R.string.orion_sub_none)
                binding.quotaRemaining = none
                binding.quotaUnit = ""
                binding.quotaUsedText = c.getString(R.string.orion_add_profile)
                binding.quotaPercent = 0
                binding.quotaUsed = none
                binding.daysLeft = none
                binding.expireText = none
                return@withContext
            }

            var normal = true
            var status = c.getString(R.string.orion_sub_ok)
            val usedFmt = fmtBytes(used)
            binding.quotaUsed = usedFmt.first + " " + usedFmt.second

            if (total > 0) {
                val remain = max(total - used, 0L)
                val r = fmtBytes(remain)
                val t = fmtBytes(total)
                binding.quotaRemaining = r.first
                binding.quotaUnit = r.second + " " + c.getString(R.string.orion_remaining)
                binding.quotaUsedText = c.getString(
                    R.string.orion_used_fmt,
                    usedFmt.first + " " + usedFmt.second,
                    t.first + " " + t.second
                )
                binding.quotaPercent = (remain * 100 / total).toInt()
                if (remain == 0L) {
                    normal = false
                    status = c.getString(R.string.orion_sub_exhausted)
                }
            } else {
                binding.quotaRemaining = "\u221e"
                binding.quotaUnit = c.getString(R.string.orion_unlimited)
                binding.quotaUsedText = c.getString(
                    R.string.orion_used_only_fmt,
                    usedFmt.first + " " + usedFmt.second
                )
                binding.quotaPercent = 100
            }

            if (expire > 0) {
                val ms = if (expire > 100_000_000_000L) expire else expire * 1000
                val days = (ms - System.currentTimeMillis()) / 86_400_000L
                binding.expireText = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(ms))
                if (days < 0) {
                    normal = false
                    status = c.getString(R.string.orion_sub_expired)
                    binding.daysLeft = "0"
                } else {
                    binding.daysLeft = c.getString(R.string.orion_day_unit, days.toInt())
                }
            } else {
                binding.expireText = c.getString(R.string.orion_forever)
                binding.daysLeft = "\u221e"
            }

            binding.subNormal = normal
            binding.subStatus = status
        }
    }

    private fun fmtBytes(b: Long): Pair<String, String> {
        val gb = b / 1073741824.0
        return when {
            gb >= 100 -> Pair(String.format(Locale.US, "%.0f", gb), "GB")
            gb >= 1 -> Pair(String.format(Locale.US, "%.1f", gb), "GB")
            else -> Pair(String.format(Locale.US, "%.1f", b / 1048576.0), "MB")
        }
    }

    suspend fun showAbout(versionName: String) {
        withContext(Dispatchers.Main) {
            val binding = DesignAboutBinding.inflate(context.layoutInflater).apply {
                this.versionName = versionName
            }

            AlertDialog.Builder(context)
                .setView(binding.root)
                .show()
        }
    }

    init {
        binding.self = this

        binding.root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}

            override fun onViewDetachedFromWindow(v: View) {
                spinAnim?.cancel()
                pulseAnim?.cancel()
                refreshAnim?.cancel()
                spinAnim = null
                pulseAnim = null
                refreshAnim = null
            }
        })

        binding.colorClashStarted = context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary)
        binding.colorClashStopped = context.resolveThemedColor(R.attr.colorClashStopped)
    }

    fun request(request: Request) {
        requests.trySend(request)
    }
}