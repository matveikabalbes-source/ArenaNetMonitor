package com.jarvis.assistant

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var glStatus: TextView
    private lateinit var avatar: HologramButlerView
    private var receiverRegistered = false
    private val speechReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val speaking = intent?.getBooleanExtra("speaking", false) == true
            avatar.setSpeaking(speaking)
            val response = intent?.getStringExtra("responseText").orEmpty()
            status.text = if (response.isNotBlank()) (intent?.getStringExtra("status").orEmpty() + "\n" + response) else intent?.getStringExtra("status") ?: if (speaking) "Говорю" else "Ожидаю команду"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(3, 12, 24)
        window.navigationBarColor = Color.rgb(3, 12, 24)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(20, 12, 20, 18)
            setBackgroundColor(Color.rgb(3, 12, 24))
        }
        val title = TextView(this).apply {
            text = "J.A.R.V.I.S."
            textSize = 27f
            letterSpacing = 0.22f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(177, 232, 255))
        }
        val subtitle = TextView(this).apply {
            text = "ПЕРСОНАЛЬНЫЙ ГОЛОСОВОЙ ПОМОЩНИК"
            textSize = 10f
            letterSpacing = 0.14f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(91, 157, 190))
        }
        glStatus = TextView(this).apply {
            text = "3D-сцена: подготовка…"
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(91, 157, 190))
        }
        avatar = HologramButlerView(this) { message ->
            runOnUiThread { if (::glStatus.isInitialized) glStatus.text = message }
        }
        avatar.setBackgroundColor(Color.rgb(3, 12, 24))
        status = TextView(this).apply {
            text = "Готов к запуску"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(177, 232, 255))
            setPadding(4, 8, 4, 12)
        }
        val start = Button(this).apply {
            text = "АКТИВИРОВАТЬ ДЖАРВИС"
            setOnClickListener { requestAndStart() }
        }
        val stop = Button(this).apply {
            text = "ОСТАНОВИТЬ ПРОСЛУШИВАНИЕ"
            setOnClickListener {
                stopService(Intent(this@MainActivity, WakeWordService::class.java))
                avatar.setSpeaking(false)
                status.text = "Ожидание отключено"
            }
        }
        root.addView(title)
        root.addView(subtitle)
        root.addView(avatar, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(glStatus)
        root.addView(status)
        root.addView(start, LinearLayout.LayoutParams(-1, -2))
        root.addView(stop, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(WakeWordService.ACTION_SPEECH_STATE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(speechReceiver, filter, RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(speechReceiver, filter)
        receiverRegistered = true
    }

    override fun onStop() {
        if (receiverRegistered) unregisterReceiver(speechReceiver)
        receiverRegistered = false
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (::avatar.isInitialized) avatar.onResume()
    }

    override fun onPause() {
        if (::avatar.isInitialized) avatar.onPause()
        super.onPause()
    }

    private fun requestAndStart() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 7) else startJarvis()
    }

    private fun startJarvis() {
        status.text = "Передаю команду запуска голосовой службе…"
        val intent = Intent(this, WakeWordService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        } catch (e: SecurityException) {
            status.text = "Android запретил фоновый микрофон: ${e.message ?: "проверьте разрешения"}"
        } catch (e: Exception) {
            status.text = "Не удалось запустить службу: ${e.javaClass.simpleName}: ${e.message ?: "без подробностей"}"
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startJarvis()
        else status.text = "Для работы нужен доступ к микрофону и уведомлениям"
    }
}
