package com.github.kr328.clash.service

import android.content.Context
import java.io.File

/** 删掉旧版本留下的设置和缓存文件。 */
object LegacyCleanup {
    fun run(c: Context) {
        runCatching {
            for (name in listOf("node_region", "node_region_banned")) {
                c.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            }
            val dir = File(c.filesDir, "clash")
            for (name in listOf(
                "region_scope.txt", "region_scope_v2.txt",
                "node_region_verdicts.json", "node_region_banned.json"
            )) {
                File(dir, name).delete()
            }
        }
    }
}
