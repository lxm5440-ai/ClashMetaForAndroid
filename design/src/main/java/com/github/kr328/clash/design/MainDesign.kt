package com.github.kr328.clash.design

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.BitmapFactory
import android.content.res.ColorStateList
import android.text.InputType
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.github.kr328.clash.core.model.TunnelState
import com.github.kr328.clash.core.util.trafficTotal
import com.github.kr328.clash.design.databinding.DesignAboutBinding
import com.github.kr328.clash.design.databinding.DesignMainBinding
import com.github.kr328.clash.design.util.layoutInflater
import com.github.kr328.clash.design.util.resolveThemedColor
import com.github.kr328.clash.design.util.root
import kotlinx.coroutines.Dispatchers
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import java.io.File

class AirportInput(val url: String, val email: String, val password: String?)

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
        ChangeBackground,
        RestoreBackground,
        RefreshProfile,
        SwitchMode,
        PrevProfile,
        NextProfile,
        EditLink,
        RestoreAuto,
        OpenAirportSite,
        ToggleAuto,
        PrevNode,
        NextNode,
    }

    private val binding = DesignMainBinding
        .inflate(context.layoutInflater, context.root, false)

    override val root: View
        get() = binding.root

    private var refreshAnim: ObjectAnimator? = null

    suspend fun setProfileName(name: String?) {
        withContext(Dispatchers.Main) {
            binding.profileName = name
        }
    }

    suspend fun setClashRunning(running: Boolean) {
        withContext(Dispatchers.Main) {
            binding.clashRunning = running
        }
    }

    suspend fun setCurrentNode(text: String?) {
        withContext(Dispatchers.Main) {
            binding.currentNode = text
        }
    }

    suspend fun setNodeMode(auto: Boolean?) {
        withContext(Dispatchers.Main) {
            binding.autoNode = auto == true
            binding.nodeModeText = when (auto) {
                true -> context.getString(R.string.orion_auto_mode)
                false -> context.getString(R.string.orion_manual_mode)
                null -> null
            }
        }
    }

    suspend fun setAirportSite(url: String?, name: String? = null) {
        withContext(Dispatchers.Main) {
            binding.airportSiteText = url?.takeIf { it.isNotEmpty() }
            binding.airportNameText = name?.takeIf { it.isNotEmpty() }
        }
    }

    suspend fun showAirportSiteMenu(): Int? {
        return withContext(Dispatchers.Main) {
            val items = arrayOf(
                context.getString(R.string.orion_airport_site_open),
                context.getString(R.string.orion_airport_site_edit),
                context.getString(R.string.orion_airport_site_name),
                context.getString(R.string.orion_airport_site_clear)
            )
            suspendCancellableCoroutine<Int?> { cont ->
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.orion_airport_site)
                    .setItems(items) { d, which ->
                        if (cont.isActive) cont.resume(which)
                        d.dismiss()
                    }
                    .setOnCancelListener { if (cont.isActive) cont.resume(null) }
                    .show()
                cont.invokeOnCancellation { dialog.dismiss() }
            }
        }
    }

    suspend fun showConfirmAirportSite(host: String): Boolean {
        return withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.orion_airport_site)
                    .setMessage(context.getString(R.string.orion_airport_site_prompt, host))
                    .setPositiveButton(R.string.ok) { _, _ ->
                        if (cont.isActive) cont.resume(true)
                    }
                    .setNegativeButton(R.string.cancel) { _, _ ->
                        if (cont.isActive) cont.resume(false)
                    }
                    .setOnCancelListener { if (cont.isActive) cont.resume(false) }
                    .show()
                cont.invokeOnCancellation { dialog.dismiss() }
            }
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

    suspend fun setForwarded(value: Long, speedText: String = "") {
        withContext(Dispatchers.Main) {
            binding.forwarded = value.trafficTotal()
            binding.speed = speedText
        }
    }

    var lastMode: TunnelState.Mode = TunnelState.Mode.Rule
        private set

    suspend fun setMode(mode: TunnelState.Mode) {
        withContext(Dispatchers.Main) {
            lastMode = mode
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
            var quotaLevel = 0
            var daysLevel = 0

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
                applyLevel(0, 0)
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
                val pct = (remain * 100 / total).toInt()
                binding.quotaRemaining = r.first
                binding.quotaUnit = r.second + " " + c.getString(R.string.orion_remaining)
                binding.quotaUsedText = c.getString(
                    R.string.orion_used_fmt,
                    usedFmt.first + " " + usedFmt.second,
                    t.first + " " + t.second
                )
                binding.quotaPercent = pct
                quotaLevel = when {
                    remain == 0L || pct < 10 -> 2
                    pct < 20 -> 1
                    else -> 0
                }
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
                daysLevel = when {
                    days < 3 -> 2
                    days < 7 -> 1
                    else -> 0
                }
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
            applyLevel(quotaLevel, daysLevel)
        }
    }

    private fun levelColor(level: Int): Int? {
        return when (level) {
            2 -> ContextCompat.getColor(context, R.color.orion_warn_text)
            1 -> ContextCompat.getColor(context, R.color.orion_orange)
            else -> null
        }
    }

    private fun applyLevel(quotaLevel: Int, daysLevel: Int) {
        val q = levelColor(quotaLevel)
        val d = levelColor(daysLevel)

        binding.quotaColor = q ?: ContextCompat.getColor(context, R.color.orion_primary)
        binding.daysColor = d ?: ContextCompat.getColor(context, R.color.orion_title)
        binding.quotaBar.progressTintList = if (q != null) ColorStateList.valueOf(q) else null
    }

    suspend fun setProfileIndex(count: Int, index: Int) {
        withContext(Dispatchers.Main) {
            val base = context.getString(R.string.orion_current_plan)

            binding.planLabel = if (count > 1 && index >= 0) {
                val dots = (0 until count).joinToString(" ") { if (it == index) "\u25cf" else "\u25cb" }
                "$base  $dots"
            } else {
                base
            }
        }
    }

    suspend fun animateProfileSwitch(next: Boolean) {
        withContext(Dispatchers.Main) {
            val card = binding.subCard
            val dist = context.resources.displayMetrics.density * 48 * (if (next) -1 else 1)

            card.animate()
                .translationX(dist)
                .alpha(0.2f)
                .setDuration(110)
                .withEndAction {
                    card.translationX = -dist
                    card.animate().translationX(0f).alpha(1f).setDuration(160).start()
                }
                .start()
        }
    }

    suspend fun showLinkMenu(autoOn: Boolean): Int? {
        return withContext(Dispatchers.Main) {
            val items = arrayOf(
                context.getString(R.string.orion_menu_auto),
                context.getString(R.string.orion_menu_account),
                context.getString(R.string.orion_menu_manual),
                context.getString(if (autoOn) R.string.orion_menu_auto_on else R.string.orion_menu_auto_off),
                context.getString(R.string.orion_menu_log)
            )

            suspendCancellableCoroutine<Int?> { cont ->
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.orion_edit_link)
                    .setItems(items) { d, which ->
                        if (cont.isActive) cont.resume(which)
                        d.dismiss()
                    }
                    .setOnCancelListener {
                        if (cont.isActive) cont.resume(null)
                    }
                    .show()

                cont.invokeOnCancellation { dialog.dismiss() }
            }
        }
    }

    suspend fun setUpdateLog(text: String?) {
        withContext(Dispatchers.Main) { binding.updateLog = text }
    }

    suspend fun showUpdateLogDialog(log: String) {
        withContext(Dispatchers.Main) {
            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.orion_menu_log)
                .setMessage(log.ifEmpty { context.getString(R.string.orion_log_empty) })
                .setPositiveButton(R.string.ok) { _, _ -> }
                .show()
        }
    }

    suspend fun showAirportDialog(url: String, email: String, hasPassword: Boolean): AirportInput? {
        return withContext(Dispatchers.Main) {
            val pad = (20 * context.resources.displayMetrics.density).toInt()
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
            }

            fun field(hintRes: Int, text: String, type: Int): EditText {
                val edit = EditText(context)

                edit.setHint(hintRes)
                edit.setText(text)
                edit.inputType = type
                edit.setSingleLine(true)

                box.addView(
                    edit,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )

                return edit
            }

            val fUrl = field(
                R.string.orion_airport_url,
                url,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            )
            val fEmail = field(
                R.string.orion_airport_email,
                email,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            )
            val fPwd = field(
                if (hasPassword) R.string.orion_airport_pwd_keep else R.string.orion_airport_pwd,
                "",
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            )

            suspendCancellableCoroutine<AirportInput?> { cont ->
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.orion_airport_title)
                    .setMessage(R.string.orion_airport_note)
                    .setView(box)
                    .setPositiveButton(R.string.ok) { _, _ ->
                        val pwd = fPwd.text.toString()

                        if (cont.isActive) {
                            cont.resume(
                                AirportInput(
                                    fUrl.text.toString().trim(),
                                    fEmail.text.toString().trim(),
                                    if (pwd.isEmpty()) null else pwd
                                )
                            )
                        }
                    }
                    .setNegativeButton(R.string.cancel) { _, _ ->
                        if (cont.isActive) cont.resume(null)
                    }
                    .setOnCancelListener {
                        if (cont.isActive) cont.resume(null)
                    }
                    .show()

                cont.invokeOnCancellation { dialog.dismiss() }
            }
        }
    }

    suspend fun showModeDialog(current: TunnelState.Mode): TunnelState.Mode? {
        return withContext(Dispatchers.Main) {
            val modes = listOf(TunnelState.Mode.Rule, TunnelState.Mode.Global, TunnelState.Mode.Direct)
            val names = arrayOf(
                context.getString(R.string.rule_mode),
                context.getString(R.string.global_mode),
                context.getString(R.string.direct_mode)
            )

            suspendCancellableCoroutine<TunnelState.Mode?> { cont ->
                val dialog = MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.orion_mode_title)
                    .setSingleChoiceItems(names, max(modes.indexOf(current), 0)) { d, which ->
                        if (cont.isActive) cont.resume(modes[which])
                        d.dismiss()
                    }
                    .setOnCancelListener {
                        if (cont.isActive) cont.resume(null)
                    }
                    .show()

                cont.invokeOnCancellation { dialog.dismiss() }
            }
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

        binding.menuMore.setOnClickListener { showMoreMenu(it) }

        binding.root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}

            override fun onViewDetachedFromWindow(v: View) {
                refreshAnim?.cancel()
                refreshAnim = null
            }
        })

        binding.speed = ""
        binding.quotaColor = ContextCompat.getColor(context, R.color.orion_primary)
        binding.daysColor = ContextCompat.getColor(context, R.color.orion_title)

        val slop = context.resources.displayMetrics.density * 40

        fun swipeOn(view: View, prev: Request, next: Request) {
            var swiped = false
            val detector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                    val dx = e2.x - (e1?.x ?: e2.x)
                    val dy = e2.y - (e1?.y ?: e2.y)

                    if (abs(dx) > slop && abs(dx) > abs(dy) * 1.5f && abs(velocityX) > 400f) {
                        swiped = true
                        request(if (dx < 0) next else prev)
                        return true
                    }

                    return false
                }
            })
            view.setOnTouchListener { v, event ->
                detector.onTouchEvent(event)

                if (swiped && event.actionMasked == MotionEvent.ACTION_UP) {
                    swiped = false
                    v.isPressed = false
                    true
                } else {
                    false
                }
            }
        }

        // Subscription card: swipe switches profile (and its airport site).
        swipeOn(binding.subCard, Request.PrevProfile, Request.NextProfile)
        // Proxy/node card: swipe switches node manually.
        swipeOn(binding.proxyCard, Request.PrevNode, Request.NextNode)

        binding.colorClashStarted = context.resolveThemedColor(com.google.android.material.R.attr.colorPrimary)
        binding.colorClashStopped = context.resolveThemedColor(R.attr.colorClashStopped)
    }

    suspend fun setBackgroundImage(file: File?) {
        val bitmap = withContext(Dispatchers.IO) {
            if (file == null || !file.exists()) return@withContext null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)

            var sampleSize = 1
            val maxSide = max(bounds.outWidth, bounds.outHeight)
            while (maxSide / sampleSize > 1080) sampleSize *= 2

            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sampleSize }
            )
        }

        withContext(Dispatchers.Main) {
            if (bitmap != null) {
                binding.backgroundImage.setImageBitmap(bitmap)
                binding.backgroundImage.visibility = View.VISIBLE
                binding.backgroundScrim.visibility = View.VISIBLE
            } else {
                binding.backgroundImage.setImageBitmap(null)
                binding.backgroundImage.visibility = View.GONE
                binding.backgroundScrim.visibility = View.GONE
            }
        }
    }

    private fun showMoreMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            menuInflater.inflate(R.menu.menu_main_more, menu)
            menu.findItem(R.id.action_providers)?.isVisible =
                binding.clashRunning && binding.hasProviders
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_providers -> request(Request.OpenProviders)
                    R.id.action_logs -> request(Request.OpenLogs)
                    R.id.action_settings -> request(Request.OpenSettings)
                    R.id.action_help -> request(Request.OpenHelp)
                    R.id.action_about -> request(Request.OpenAbout)
                    R.id.action_change_background -> request(Request.ChangeBackground)
                    R.id.action_restore_background -> request(Request.RestoreBackground)
                    else -> return@setOnMenuItemClickListener false
                }
                true
            }
            show()
        }
    }

    fun request(request: Request) {
        if (request == Request.ToggleStatus) {
            binding.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }

        requests.trySend(request)
    }
}