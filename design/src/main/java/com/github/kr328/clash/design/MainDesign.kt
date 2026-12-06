package com.github.kr328.clash.design

import android.content.Context
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.ImageView
import android.widget.PopupMenu
import com.github.kr328.clash.design.databinding.DesignMainBinding

class MainDesign(
    context: Context,
    private val onOpenLogs: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onOpenHelp: () -> Unit,
    private val onOpenAbout: () -> Unit,
    private val onRequestPickBackground: () -> Unit,
    private val onResetBackground: () -> Unit,
) : Design<MainDesign.Request>(context) {

    enum class Request {
        ToggleStart,
        OpenProxy,
        OpenProfiles,
        OpenProviders,
        OpenLogs,
        OpenSettings,
        OpenHelp,
        OpenAbout,
    }

    private val binding = DesignMainBinding.inflate(layoutInflater)
    override val root: View get() = binding.root

    init {
        binding.menuMore.setOnClickListener { anchor ->
            showMoreMenu(anchor)
        }
    }

    private fun showMoreMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            menuInflater.inflate(R.menu.menu_main_more, menu)
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    R.id.action_logs -> {
                        onOpenLogs()
                        true
                    }
                    R.id.action_settings -> {
                        onOpenSettings()
                        true
                    }
                    R.id.action_help -> {
                        onOpenHelp()
                        true
                    }
                    R.id.action_about -> {
                        onOpenAbout()
                        true
                    }
                    R.id.action_pick_bg -> {
                        onRequestPickBackground()
                        true
                    }
                    R.id.action_reset_bg -> {
                        onResetBackground()
                        true
                    }
                    else -> false
                }
            }
            show()
        }
    }

    fun applyBackground(uriString: String?, blurRadius: Float = 24f) {
        val bgView: ImageView = binding.bgImage
        if (uriString.isNullOrBlank()) {
            bgView.setImageDrawable(null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                bgView.setRenderEffect(null)
            }
            binding.bgScrim.alpha = 0.15f
            return
        }

        val uri = Uri.parse(uriString)
        bgView.setImageURI(uri)
        binding.bgScrim.alpha = 0.45f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val effect = RenderEffect.createBlurEffect(
                blurRadius,
                blurRadius,
                Shader.TileMode.CLAMP
            )
            bgView.setRenderEffect(effect)
        }
    }
}
