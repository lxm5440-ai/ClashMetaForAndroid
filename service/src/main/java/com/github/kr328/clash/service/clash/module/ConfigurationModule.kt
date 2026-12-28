package com.github.kr328.clash.service.clash.module

import android.app.Service
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.service.StatusProvider
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.data.Selection
import com.github.kr328.clash.service.data.SelectionDao
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.importedDir
import com.github.kr328.clash.service.util.sendProfileLoaded
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import java.util.*

class ConfigurationModule(service: Service) : Module<ConfigurationModule.LoadException>(service) {
    data class LoadException(val message: String)

    private val store = ServiceStore(service)
    private val reload = Channel<Unit>(Channel.CONFLATED)

    override suspend fun run() {
        val broadcasts = receiveBroadcast {
            addAction(Intents.ACTION_PROFILE_CHANGED)
            addAction(Intents.ACTION_OVERRIDE_CHANGED)
        }

        var loaded: UUID? = null

        reload.trySend(Unit)

        while (true) {
            val changed: UUID? = select {
                broadcasts.onReceive {
                    if (it.action == Intents.ACTION_PROFILE_CHANGED)
                        UUID.fromString(it.getStringExtra(Intents.EXTRA_UUID))
                    else
                        null
                }
                reload.onReceive {
                    null
                }
            }

            try {
                val current = store.activeProfile
                    ?: throw NullPointerException("No profile selected")

                if (current == loaded && changed != null && changed != loaded)
                    continue

                loaded = current

                val active = ImportedDao().queryByUUID(current)
                    ?: throw NullPointerException("No profile selected")

                Clash.setAgeSecretKey(active.ageSecretKey?.takeIf { it.isNotBlank() })

                Clash.load(service.importedDir.resolve(active.uuid.toString())).await()

                val saved = SelectionDao().querySelections(active.uuid)
                val savedGroups = saved.map { it.proxy }.toSet()
                val remove = mutableListOf<String>()

                for (item in saved) {
                    val group = renamed(item.proxy)
                    val selected = renamed(item.selected)

                    // 新组名已有记录时，丢掉旧组名的那条
                    if (group != item.proxy && group in savedGroups) {
                        remove.add(item.proxy)
                        continue
                    }

                    val ok = Clash.patchSelector(group, selected)
                    if (ok && (group != item.proxy || selected != item.selected)) {
                        SelectionDao().setSelected(Selection(active.uuid, group, selected))
                    }
                    if (!ok || group != item.proxy) remove.add(item.proxy)
                }

                SelectionDao().removeSelections(active.uuid, remove)

                StatusProvider.currentProfile = active.name

                service.sendProfileLoaded(current)

                Log.d("Profile ${active.name} loaded")
            } catch (e: Exception) {
                return enqueueEvent(LoadException(e.message ?: "Unknown"))
            }
        }
    }

    /** 旧版组名 -> 现在的组名，升级后手动选择不丢。 */
    private fun renamed(name: String): String = when (name) {
        "节点选择·新日美（自动/手动）", "节点选择·新日美台（自动/手动）" -> "节点选择·自动/手动"
        "自动优选·新日美（点此恢复自动）", "自动优选·新日美台（点此恢复自动）" -> "自动优选·最低延迟（点此恢复自动）"
        else -> name
    }
}
