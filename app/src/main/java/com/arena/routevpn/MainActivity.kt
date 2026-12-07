package com.arena.routevpn

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val orange = Color.rgb(255, 106, 0)
    private val graphite = Color.rgb(32, 35, 41)
    private val panel = Color.rgb(48, 53, 61)
    private val muted = Color.rgb(174, 180, 190)
    private val requestVpn = 4103

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = graphite
        window.navigationBarColor = graphite
        renderHome()
    }

    private fun renderHome() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(18))
            setBackgroundColor(graphite)
        }
        root.addView(label("ARENA ROUTE", 25, Color.WHITE, true))
        root.addView(label("VPN • ROUTE OPTIMIZER", 11, muted, true).apply {
            setPadding(0, dp(4), 0, dp(28))
        })

        val status = label("ПОИСК ТУННЕЛЕЙ", 19, orange, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(8))
        }
        root.addView(status)
        root.addView(label("Проверенные туннели пока не добавлены", 13, muted, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(20))
        })

        val power = Button(this).apply {
            text = "VPN НЕ ПОДКЛЮЧЁН"
            textSize = 16f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(Color.rgb(85, 91, 100)))
            setOnClickListener {
                val prepare = VpnService.prepare(this@MainActivity)
                if (prepare != null) startActivityForResult(prepare, requestVpn)
                else startSearchService()
            }
        }
        root.addView(power, LinearLayout.LayoutParams(-1, dp(58)))

        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(panel)
        }
        info.addView(label("ТЕКУЩЕЕ СОЕДИНЕНИЕ", 12, muted, true))
        info.addView(label("Активный туннель: нет", 15, Color.WHITE, false).apply { setPadding(0, dp(12), 0, dp(8)) })
        info.addView(label("Задержка: —     Потери: —     Jitter: —", 13, muted, false))
        val infoParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24) }
        root.addView(info, infoParams)

        val search = Button(this).apply {
            text = "ПОИСК ТУННЕЛЕЙ"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(orange))
            setOnClickListener { startSearchService(); Toast.makeText(this@MainActivity, "Фоновый статус поиска запущен", Toast.LENGTH_SHORT).show() }
        }
        root.addView(search, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(18) })

        val admin = Button(this).apply {
            text = "ПАНЕЛЬ АДМИНИСТРАТОРА"
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundTintList(android.content.res.ColorStateList.valueOf(panel))
            setOnClickListener { Toast.makeText(this@MainActivity, "Пароль администратора добавим в следующем этапе", Toast.LENGTH_LONG).show() }
        }
        root.addView(admin, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(10) })
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(label("Оранжевый • графитовый • Android 8+", 11, muted, false).apply { gravity = Gravity.CENTER })
        setContentView(root)
    }

    private fun startSearchService() {
        val intent = Intent(this, TunnelVpnService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
    }

    @Deprecated("Deprecated in Android API; retained for broad compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestVpn && resultCode == RESULT_OK) startSearchService()
        else if (requestCode == requestVpn) Toast.makeText(this, "Разрешение VPN не выдано", Toast.LENGTH_SHORT).show()
    }

    private fun label(text: String, size: Int, color: Int, bold: Boolean) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
