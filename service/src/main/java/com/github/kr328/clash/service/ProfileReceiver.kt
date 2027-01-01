package com.github.kr328.clash.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.getSystemService
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.compat.startForegroundServiceCompat
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.componentName
import com.github.kr328.clash.common.util.setUUID
import com.github.kr328.clash.service.data.Imported
import com.github.kr328.clash.service.data.ImportedDao
import com.github.kr328.clash.service.model.Profile
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.service.util.importedDir
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

class ProfileReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                Global.launch {
                    reset()

                    val service = Intent(Intents.ACTION_PROFILE_SCHEDULE_UPDATES)
                        .setComponent(ProfileWorker::class.componentName)

                    context.startForegroundServiceCompat(service)
                }
            }
            Intents.ACTION_PROFILE_REQUEST_UPDATE -> {
                val redirect = intent.setComponent(ProfileWorker::class.componentName)

                context.startForegroundServiceCompat(redirect)
            }
            Intents.ACTION_NOTIFICATION_NEXT_PROFILE -> {
                Global.launch {
                    try {
                        val uuids = ImportedDao().queryAllUUIDs()
                        if (uuids.size > 1) {
                            val active = ServiceStore(context).activeProfile
                            val idx = uuids.indexOf(active)
                            val target = uuids[(idx + 1).mod(uuids.size)]
                            ProfileProcessor.active(context, target)
                            Log.i("Notification switch profile to $target")
                        } else {
                            Log.i("Notification switch ignored: only ${uuids.size} profile")
                        }
                    } catch (e: Exception) {
                        Log.e("Notification switch profile failed", e)
                    }
                }
            }
            Intents.ACTION_NOTIFICATION_REFRESH_PROFILE -> {
                Global.launch {
                    try {
                        val active = ServiceStore(context).activeProfile
                        val imported = active?.let { ImportedDao().queryByUUID(it) }
                        if (imported != null && imported.type != Profile.Type.File) {
                            schedule(context, imported)
                            Log.i("Notification refresh profile ${imported.name}")
                        } else {
                            Log.i("Notification refresh ignored: no subscription profile")
                        }
                    } catch (e: Exception) {
                        Log.e("Notification refresh profile failed", e)
                    }
                }
            }
        }
    }

    companion object {
        private val lock = Mutex()
        private var initialized: Boolean = false

        suspend fun rescheduleAll(context: Context) = lock.withLock {
            if (initialized)
                return

            initialized = true

            Log.i("Reschedule all profiles update")

            ImportedDao().queryAllUUIDs()
                .mapNotNull { ImportedDao().queryByUUID(it) }
                .filter { it.type != Profile.Type.File }
                .forEach { scheduleNext(context, it) }
        }

        fun cancelNext(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)
        }

        fun schedule(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.cancel(intent)

            intent.send(context, 0, null)
        }

        fun scheduleNext(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            val alarm = context.getSystemService<AlarmManager>() ?: return

            alarm.cancel(intent)

            if (imported.type == Profile.Type.File)
                return

            // 每天凌晨 0 点自动重新订阅一次。以前 interval 为 0（面板没下发
            // profile-update-interval、一键导入默认 0）时直接 return，永远不排闹钟，
            // 这是自动更新没生效的主因。现在 URL 订阅一律排到下一个 0 点；
            // 若面板给了更短的 interval，取两者较早者。
            val current = System.currentTimeMillis()
            val nextMidnight = java.util.Calendar.getInstance().apply {
                timeInMillis = current
                set(java.util.Calendar.HOUR_OF_DAY, 0)
                set(java.util.Calendar.MINUTE, 0)
                set(java.util.Calendar.SECOND, 0)
                set(java.util.Calendar.MILLISECOND, 0)
                add(java.util.Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis

            var triggerAt = nextMidnight

            if (imported.interval >= TimeUnit.MINUTES.toMillis(15)) {
                val last = context.importedDir
                    .resolve(imported.uuid.toString())
                    .resolve("config.yaml")
                    .lastModified()

                if (last > 0) {
                    val byInterval = last + imported.interval

                    if (byInterval in (current + 1) until triggerAt)
                        triggerAt = byInterval
                }
            }

            // setAndAllowWhileIdle：Doze 下也能唤醒（可能延后数分钟），无需精确闹钟权限
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, intent)
        }

        fun scheduleRetry(context: Context, imported: Imported) {
            val intent = pendingIntentOf(context, imported)

            context.getSystemService<AlarmManager>()?.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1),
                intent
            )
        }

        private suspend fun reset() = lock.withLock {
            initialized = false
        }

        private fun pendingIntentOf(context: Context, imported: Imported): PendingIntent {
            val intent = Intent(Intents.ACTION_PROFILE_REQUEST_UPDATE)
                .setComponent(ProfileReceiver::class.componentName)
                .setUUID(imported.uuid)

            return PendingIntent.getBroadcast(
                context,
                0,
                intent,
                pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
            )
        }
    }
}