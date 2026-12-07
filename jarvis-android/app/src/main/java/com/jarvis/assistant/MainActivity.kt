package com.jarvis.assistant
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(32,32,32,32) }
        val title = TextView(this).apply { text = "J.A.R.V.I.S."; textSize = 30f; gravity = Gravity.CENTER }
        status = TextView(this).apply { text = "Готов к запуску"; textSize = 17f; gravity = Gravity.CENTER; setPadding(0,28,0,28) }
        val start = Button(this).apply { text = "АКТИВИРОВАТЬ ДЖАРВИС"; setOnClickListener { requestAndStart() } }
        val stop = Button(this).apply { text = "ОСТАНОВИТЬ ПРОСЛУШИВАНИЕ"; setOnClickListener { stopService(Intent(this@MainActivity, WakeWordService::class.java)); status.text = "Ожидание отключено" } }
        root.addView(title); root.addView(status); root.addView(start); root.addView(stop); setContentView(root)
    }
    private fun requestAndStart() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 7) else startJarvis()
    }
    private fun startJarvis() {
        val intent = Intent(this, WakeWordService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        status.text = "Активен. Скажите: «Джарвис»"
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) startJarvis()
        else status.text = "Для работы нужен доступ к микрофону и уведомлениям"
    }
}
