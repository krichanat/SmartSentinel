package com.smartsentinel.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.smartsentinel.MainActivity
import com.smartsentinel.R
import com.smartsentinel.data.HubEvent
import com.smartsentinel.ui.eventBody
import com.smartsentinel.ui.eventTitle

/** Notification channels and the "something happened at home" notification. */
class AlertNotifier(private val context: Context) {

    fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.channel_alerts_desc)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_MONITOR, context.getString(R.string.channel_monitor), NotificationManager.IMPORTANCE_MIN).apply {
                description = context.getString(R.string.channel_monitor_desc)
            }
        )
    }

    fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    fun notify(e: HubEvent) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val n = NotificationCompat.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(eventTitle(context, e.type, e.active))
            .setContentText(eventBody(context, e.type, e.value))
            .setWhen(e.atMillis)
            .setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(e.type.hashCode(), n)
    }

    companion object {
        const val CH_ALERTS = "alerts"
        const val CH_MONITOR = "monitor"
    }
}
