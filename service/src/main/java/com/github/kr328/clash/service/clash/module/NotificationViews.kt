package com.github.kr328.clash.service.clash.module

import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Components
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.service.ProfileReceiver
import com.github.kr328.clash.service.R

/**
 * B-style notification: collapsed one line, expanded three columns
 * (download / upload / total) plus three actions:
 * next profile, pick profile, refresh current subscription.
 */
object NotificationViews {
    private fun broadcastIntent(service: Service, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(action)
            .setComponent(ComponentName(service, ProfileReceiver::class.java))
            .setPackage(service.packageName)
        return PendingIntent.getBroadcast(
            service,
            requestCode,
            intent,
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    private fun pickIntent(service: Service): PendingIntent {
        val intent = Intent()
            .setComponent(Components.PROFILES_ACTIVITY)
            .setFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        return PendingIntent.getActivity(
            service,
            9102,
            intent,
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT)
        )
    }

    fun addActions(builder: NotificationCompat.Builder, service: Service) {
        builder
            .addAction(
                0,
                service.getText(R.string.nf_next_profile),
                broadcastIntent(service, Intents.ACTION_NOTIFICATION_NEXT_PROFILE, 9101)
            )
            .addAction(
                0,
                service.getText(R.string.nf_pick_profile),
                pickIntent(service)
            )
            .addAction(
                0,
                service.getText(R.string.nf_refresh_profile),
                broadcastIntent(service, Intents.ACTION_NOTIFICATION_REFRESH_PROFILE, 9103)
            )
    }

    fun collapsed(
        service: Service,
        title: String,
        speed: String,
        total: String
    ): RemoteViews {
        return RemoteViews(service.packageName, R.layout.notification_clash_collapsed).apply {
            setTextViewText(R.id.nf_title, title)
            setTextViewText(R.id.nf_speed, speed)
            setTextViewText(R.id.nf_total_small, total)
        }
    }

    fun expanded(
        service: Service,
        title: String,
        downSpeed: String,
        upSpeed: String,
        total: String
    ): RemoteViews {
        return RemoteViews(service.packageName, R.layout.notification_clash_expanded).apply {
            setTextViewText(R.id.nf_title_big, title)
            setTextViewText(R.id.nf_down_speed, downSpeed)
            setTextViewText(R.id.nf_up_speed, upSpeed)
            setTextViewText(R.id.nf_total_big, total)
            setOnClickPendingIntent(
                R.id.nf_btn_next,
                broadcastIntent(service, Intents.ACTION_NOTIFICATION_NEXT_PROFILE, 9101)
            )
            setOnClickPendingIntent(R.id.nf_btn_pick, pickIntent(service))
            setOnClickPendingIntent(
                R.id.nf_btn_refresh,
                broadcastIntent(service, Intents.ACTION_NOTIFICATION_REFRESH_PROFILE, 9103)
            )
        }
    }
}
