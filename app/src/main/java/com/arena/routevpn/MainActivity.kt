package com.arena.routevpn

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.VpnService
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val orange = Color.rgb(255, 106, 0)
    private val graphite = Color.rgb(32, 35, 41)
    private val panel = Color.rgb(48, 53, 61)
    private val muted = Color.rgb(174, 180, 190)
    private val requestVpn = 4103
    private val requestImport = 4104
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var store: TunnelStore
    private lateinit var stateText: TextView
    private lateinit var profileText: TextView
    private lateinit var power: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = TunnelStore(this)
        window.statusBarColor = graphite
        window.navigationBarColor = graphite
        renderHome()
        refreshStatus()
    }

    private fun renderHome() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(18))
            setBackgroundColor(graphite)
        }
        root.addView(label("ARENA ROUTE", 25, Color.WHITE, true))
        root.addView(label("VPN • ROUTE OPTIMIZER", 11, muted, true).apply {
            setPadding(0, dp(4), 0, dp(22))
        })

        stateText = label("ТУННЕЛЬ НЕ ПОДКЛЮЧЁН", 18, orange, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(8))
        }
        root.addView(stateText)
        profileText = label("Импортируй конфигурацию WireGuard (.conf)", 13, muted, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(20))
        }
        root.addView(profileText)

        power = Button(this).apply {
            text = "ПОДКЛЮЧИТЬ VPN"
            textSize = 16f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(orange))
            setOnClickListener { toggleTunnel() }
        }
        root.addView(power, LinearLayout.LayoutParams(-1, dp(58)))

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(panel)
        }
        info.addView(label("СОЕДИНЕНИЕ", 12, muted, true))
        info.addView(label("Движок: WireGuard / wireguard-go", 14, Color.WHITE, false).apply {
            setPadding(0, dp(12), 0, dp(8))
        })
        info.addView(label("RTT: —     Потери: —     Jitter: —", 13, muted, false))
        root.addView(info, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })

        val import = Button(this).apply {
            text = "ИМПОРТИРОВАТЬ .CONF"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(panel))
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, requestImport)
            }
        }
        root.addView(import, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(16) })

        val admin = Button(this).apply {
            text = "НАСТРОИТЬ ALWAYS-ON VPN"
            isAllCaps = false
            setTextColor(muted)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(panel))
            setOnClickListener {\n                try { startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }\n                catch (_: Exception) { Toast.makeText(this@MainActivity, "Открой настройки Android → VPN", Toast.LENGTH_LONG).show() }\n            }
        }
        root.addView(admin, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(label("Оранжевый • графитовый • Android 8+", 11, muted, false).apply { gravity = Gravity.CENTER })
        setContentView(root)
    }

    private fun toggleTunnel() {
        if (!store.hasConfig()) {
            Toast.makeText(this, "Сначала импортируй WireGuard .conf", Toast.LENGTH_LONG).show()
            return
        }
        if (store.state() == "UP") {
            runTunnelAction("Отключение...") { store.disconnect() }
        } else {
            val prepare = VpnService.prepare(this)
            if (prepare != null) startActivityForResult(prepare, requestVpn)
            else connectTunnel()
        }
    }

    private fun connectTunnel() {
        runTunnelAction("Подключение...") { store.connect() }
    }

    private fun runTunnelAction(workingText: String, action: () -> Unit) {
        power.isEnabled = false
        stateText.text = workingText
        worker.execute {
            try {
                action()
                runOnUiThread {
                    power.isEnabled = true
                    refreshStatus()
                    Toast.makeText(this, "Операция VPN завершена", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    power.isEnabled = true
                    refreshStatus()
                    Toast.makeText(this, e.message ?: "Не удалось выполнить операцию", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun refreshStatus() {
        val has = store.hasConfig()
        val up = store.state() == "UP"
        stateText.text = if (up) "VPN ПОДКЛЮЧЁН" else "ТУННЕЛЬ НЕ ПОДКЛЮЧЁН"
        stateText.setTextColor(if (up) Color.rgb(32, 200, 120) else orange)
        profileText.text = if (has) store.profileName() else "Импортируй конфигурацию WireGuard (.conf)"
        power.text = if (up) "ОТКЛЮЧИТЬ VPN" else "ПОДКЛЮЧИТЬ VPN"
        power.setBackgroundTintList(android.content.res.ColorStateList.valueOf(if (up) Color.rgb(85, 91, 100) else orange))
    }

    @Deprecated("Deprecated Android callback retained for API 26 compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestVpn) {
            if (resultCode == RESULT_OK) connectTunnel()
            else Toast.makeText(this, "Разрешение VPN не выдано", Toast.LENGTH_SHORT).show()
        } else if (requestCode == requestImport && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            importConfig(uri)
        }
    }

    private fun importConfig(uri: Uri) {
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: error("Не удалось прочитать файл")
            store.saveConfig(raw)
            refreshStatus()
            Toast.makeText(this, "WireGuard-конфигурация проверена и сохранена в защищённом хранилище", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, e.message ?: "Ошибка импорта конфигурации", Toast.LENGTH_LONG).show()
        }
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
