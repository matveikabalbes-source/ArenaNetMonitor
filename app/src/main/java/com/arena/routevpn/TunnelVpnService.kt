package com.arena.routevpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.net.VpnService

/**
 * Foreground VPN lifecycle foundation.
 * No tunnel is established until a vetted, compatible endpoint and protocol are available.
 * This prevents accidental direct-routing or pretending that a tunnel is active.
 */
class TunnelVpnService : VpnService() {
    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val notification = builder
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Arena Route VPN")
            .setContentText("Поиск туннелей — подключение ещё не установлено")
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification)
        return Service.START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = super.onBind(intent)

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Состояние Arena Route", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    companion object {
        const val CHANNEL_ID = "arena_route_status"
        const val NOTIFICATION_ID = 4102
    }
}
