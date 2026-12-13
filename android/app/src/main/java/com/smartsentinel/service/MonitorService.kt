package com.smartsentinel.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.smartsentinel.R
import com.smartsentinel.SentinelApp
import com.smartsentinel.notify.AlertNotifier

/**
 * Keeps watching the hub while the app is closed, so alerts still arrive as notifications and
 * Google Home states keep reaching the OLED. Runs as a "connectedDevice" foreground service
 * (the hub is a device on the local network) with a silent, minimum-priority notification.
 */
class MonitorService : Service() {
    private val repo get() = (application as SentinelApp).repository

    override fun onCreate() {
        super.onCreate()
        val notifier = AlertNotifier(this)
        val n = NotificationCompat.Builder(this, AlertNotifier.CH_MONITOR)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.monitor_running))
            .setContentIntent(notifier.openAppIntent())
            .setOngoing(true)
            .setSilent(true)
            .build()
        ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        repo.acquire(foreground = false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        repo.release(foreground = false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        fun start(context: Context) = context.startForegroundService(Intent(context, MonitorService::class.java))
        fun stop(context: Context) = context.stopService(Intent(context, MonitorService::class.java))
    }
}
