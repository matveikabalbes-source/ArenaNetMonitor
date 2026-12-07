package com.example.arenanetmonitor2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class MonitorService : Service() {
    companion object {
        const val ACTION_START = "com.example.arenanetmonitor2.START"
        const val ACTION_STOP = "com.example.arenanetmonitor2.STOP"
        private const val CHANNEL = "arena_monitor_2"
        private const val GAME_PACKAGE = "com.proximabeta.mf.uamo"
    }
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var task: ScheduledFuture<*>? = null
    private var report: File? = null
    private var gameForeground = false
    private var lastProbeAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopMonitoring() else startMonitoring()
        return START_NOT_STICKY
    }
    private fun startMonitoring() {
        if (task != null) return
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Arena diagnostics", NotificationManager.IMPORTANCE_LOW))
        }
        val notification = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        startForeground(21, notification.setContentTitle("Arena Net Monitor 2")
            .setContentText("Определение активности игры и сети")
            .setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).build())
        val dir = File(getExternalFilesDir(null), "reports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        report = File(dir, "arena_monitor_2_$stamp.csv")
        report?.writeText("timestamp,game_foreground,game_state,network,wifi_rssi_dbm,dns_ms,tcp_lobby_ms,tcp_control_ms\n")
        task = executor.scheduleAtFixedRate({
            try {
                updateForeground()
                var dns: Long? = null
                var lobby: Long? = null
                var control: Long? = null
                val now = SystemClock.elapsedRealtime()
                if (now - lastProbeAt >= 30_000L) {
                    lastProbeAt = now
                    dns = timedDns()
                    lobby = timedTcp("prod-lobby.arenabreakout.com", 20001)
                    control = timedTcp("1.1.1.1", 443)
                }
                val state = if (gameForeground) "GAME_IN_FOREGROUND" else "GAME_NOT_FOREGROUND"
                val line = listOf(
                    csv(SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())),
                    gameForeground.toString(), state, networkType(), wifiRssi().toString(),
                    dns?.toString() ?: "", lobby?.toString() ?: "", control?.toString() ?: ""
                ).joinToString(",") + "\n"
                synchronized(this) { report?.appendText(line) }
            } catch (_: Exception) { }
        }, 0, 5, TimeUnit.SECONDS)
    }
    private fun updateForeground() {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val end = System.currentTimeMillis()
        val events = usm.queryEvents(end - 15_000L, end)
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.packageName == GAME_PACKAGE) when (event.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> gameForeground = true
                UsageEvents.Event.MOVE_TO_BACKGROUND -> gameForeground = false
            }
        }
    }
    private fun stopMonitoring() {
        task?.cancel(true); task = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    private fun networkType(): String {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val n = cm.activeNetwork ?: return "none"
        val c = cm.getNetworkCapabilities(n) ?: return "unknown"
        return when {
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }
    }
    @Suppress("DEPRECATION")
    private fun wifiRssi(): Int {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        return wm.connectionInfo?.rssi ?: -127
    }
    private fun timedDns(): Long = try {
        val t = SystemClock.elapsedRealtime()
        java.net.InetAddress.getAllByName("prod-lobby.arenabreakout.com")
        SystemClock.elapsedRealtime() - t
    } catch (_: Exception) { -1L }
    private fun timedTcp(host: String, port: Int): Long = try {
        val t = SystemClock.elapsedRealtime()
        Socket().use { it.connect(InetSocketAddress(host, port), 2500) }
        SystemClock.elapsedRealtime() - t
    } catch (_: Exception) { -1L }
    private fun csv(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    override fun onDestroy() { task?.cancel(true); executor.shutdownNow(); super.onDestroy() }
}
