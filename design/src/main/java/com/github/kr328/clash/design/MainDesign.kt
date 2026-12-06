package com.github.kr328.clash.design

import android.content.Context
import android.graphics.RenderEffect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu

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

    private val rootView: View = LayoutInflater.from(context).inflate(R.layout.design_main, null, false)
    override val root: View
        get() = rootView

    private val bgImage: ImageView? = rootView.findViewById(R.id.bg_image)
    private val bgScrim: View? = rootView.findViewById(R.id.bg_scrim)
    private val menuMore: ImageButton? = rootView.findViewById(R.id.menu_more)
    val contentContainer: FrameLayout? = rootView.findViewById(R.id.content_container)

    init {
        menuMore?.setOnClickListener { anchor ->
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
        val imageView = bgImage ?: return
        if (uriString.isNullOrBlank()) {
            imageView.setImageDrawable(null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                imageView.setRenderEffect(null)
            }
            bgScrim?.alpha = 0.15f
            return
        }

        val uri: Uri = Uri.parse(uriString)
        imageView.setImageURI(uri)
        bgScrim?.alpha = 0.45f

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val effect = RenderEffect.createBlurEffect(
                blurRadius,
                blurRadius,
                Shader.TileMode.CLAMP
            )
            imageView.setRenderEffect(effect)
        }
    }
}
