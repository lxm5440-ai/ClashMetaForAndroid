package com.github.kr328.clash

import android.content.Context
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import com.github.kr328.clash.design.MainDesign

class MainActivity : BaseActivity<MainDesign>() {

    private val prefs by lazy {
        getSharedPreferences("custom_ui_prefs", Context.MODE_PRIVATE)
    }

    private val pickBackgroundLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
            }
            val uriStr = uri.toString()
            prefs.edit().putString(KEY_BG_URI, uriStr).apply()
            design?.applyBackground(uriStr)
        }
    }

    override suspend fun main() {
        val mainDesign = MainDesign(
            context = this,
            onOpenLogs = { },
            onOpenSettings = { },
            onOpenHelp = { },
            onOpenAbout = { },
            onRequestPickBackground = {
                pickBackgroundLauncher.launch(arrayOf("image/*"))
            },
            onResetBackground = {
                prefs.edit().remove(KEY_BG_URI).apply()
                design?.applyBackground(null)
            },
        )
        design = mainDesign
        mainDesign.applyBackground(prefs.getString(KEY_BG_URI, null))
    }

    companion object {
        private const val KEY_BG_URI = "bg_image_uri"
    }
}
