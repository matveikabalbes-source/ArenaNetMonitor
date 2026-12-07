package com.example.arenanetmonitor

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
import android.net.TrafficStats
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
        const val ACTION_START = "com.example.arenanetmonitor.START"
        const val ACTION_STOP = "com.example.arenanetmonitor.STOP"
        private const val CHANNEL = "arena_monitor"
        private const val NOTIFICATION_ID = 7
        private const val GAME_PACKAGE = "com.proximabeta.mf.uamo"
    }
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var task: ScheduledFuture<*>? = null
    private var report: File? = null
    private var lastProbeAt = 0L
    private var gameForeground = false
    private var gameUid = -1
    private var previousRx = -1L
    private var previousTx = -1L
    private var activeSamples = 0
    private var gameState = "GAME_NOT_FOREGROUND"

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) stopMonitoring() else startMonitoring()
        return START_NOT_STICKY
    }

    private fun startMonitoring() {
        if (task != null) return
        createChannel()
        val n = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        startForeground(NOTIFICATION_ID, n.setContentTitle("Arena Net Monitor").setContentText("Диагностика выполняется")
            .setSmallIcon(android.R.drawable.stat_sys_upload).setOngoing(true).build())
        val dir = File(getExternalFilesDir(null), "reports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        report = File(dir, "arena_monitor_$stamp.csv")
        report?.writeText("timestamp,game_state,game_foreground,game_rx_delta,game_tx_delta,network,wifi_rssi_dbm,dns_ms,tcp_game_port_ms,tcp_cloudflare_ms\n")
        try {
            @Suppress("DEPRECATION")
            gameUid = packageManager.getApplicationInfo(GAME_PACKAGE, 0).uid
        } catch (_: Exception) { gameUid = -1 }
        updateForeground(12 * 60 * 60 * 1000L)
        previousRx = if (gameUid >= 0) TrafficStats.getUidRxBytes(gameUid) else -1
        previousTx = if (gameUid >= 0) TrafficStats.getUidTxBytes(gameUid) else -1
        task = executor.scheduleAtFixedRate({
            try {
                val now = SystemClock.elapsedRealtime()
                updateForeground(20_000L)
                val rx = if (gameUid >= 0) TrafficStats.getUidRxBytes(gameUid) else -1
                val tx = if (gameUid >= 0) TrafficStats.getUidTxBytes(gameUid) else -1
                val drx = if (rx >= 0 && previousRx >= 0) (rx - previousRx).coerceAtLeast(0) else -1L
                val dtx = if (tx >= 0 && previousTx >= 0) (tx - previousTx).coerceAtLeast(0) else -1L
                previousRx = rx; previousTx = tx
                val total = if (drx >= 0 && dtx >= 0) drx + dtx else -1L
                if (!gameForeground) { activeSamples = 0; gameState = "GAME_NOT_FOREGROUND" }
                else if (total < 0) { activeSamples = 0; gameState = "GAME_ACTIVITY_UNKNOWN" }
                else {
                    if (total >= 25_000L) activeSamples++ else activeSamples = (activeSamples - 1).coerceAtLeast(0)
                    gameState = if (activeSamples >= 3) "MATCH_LIKELY" else "GAME_OPEN_IDLE"
                }
                var dns: Long? = null; var tcpGame: Long? = null; var tcpCloud: Long? = null
                if (now - lastProbeAt >= 30_000L) {
                    lastProbeAt = now
                    dns = timedDns()
                    tcpGame = timedTcp("prod-lobby.arenabreakout.com", 20001)
                    tcpCloud = timedTcp("1.1.1.1", 443)
                }
                val line = listOf(
                    csv(SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())),
                    gameState, gameForeground.toString(), drx.toString(), dtx.toString(), networkType(), wifiRssi().toString(),
                    dns?.toString() ?: "", tcpGame?.toString() ?: "", tcpCloud?.toString() ?: ""
                ).joinToString(",") + "\n"
                synchronized(this) { report?.appendText(line) }
            } catch (_: Exception) { }
        }, 0, 5, TimeUnit.SECONDS)
    }

    private fun updateForeground(windowMs: Long) {
        val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val end = System.currentTimeMillis()
        val events = usm.queryEvents(end - windowMs, end)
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
            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }
    @Suppress("DEPRECATION")
    private fun wifiRssi(): Int {
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        return wm.connectionInfo?.rssi ?: -127
    }
    private fun timedDns(): Long {
        val start = SystemClock.elapsedRealtime()
        return try { java.net.InetAddress.getAllByName("prod-lobby.arenabreakout.com"); SystemClock.elapsedRealtime() - start }
        catch (_: Exception) { -1L }
    }
    private fun timedTcp(host: String, port: Int): Long {
        val start = SystemClock.elapsedRealtime()
        return try { Socket().use { it.connect(InetSocketAddress(host, port), 2500) }; SystemClock.elapsedRealtime() - start }
        catch (_: Exception) { -1L }
    }
    private fun csv(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Arena diagnostics", NotificationManager.IMPORTANCE_LOW))
    }
    override fun onDestroy() { task?.cancel(true); executor.shutdownNow(); super.onDestroy() }
}
