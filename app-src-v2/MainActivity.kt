package com.example.arenanetmonitor2

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val captureRequest = 701
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        root.addView(TextView(this).apply {
            text = "🎄 ARENA NET MONITOR 2 🎄"
            textSize = 23f
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(4))
        })
        root.addView(TextView(this).apply {
            text = "✨  🎁   🎄   🎁  ✨"
            textSize = 25f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        })
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply {
            textSize = 15f
            text = "Новая отдельная версия. Сначала разреши доступ к статистике использования."
            setPadding(0, dp(8), 0, dp(12))
        }
        content.addView(status)
        content.addView(Button(this).apply {
            text = "Разрешить определение запуска игры"
            setOnClickListener { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        })
        content.addView(Button(this).apply {
            text = "Начать сетевую диагностику"
            setOnClickListener {
                if (!hasUsageAccess()) {
                    Toast.makeText(this@MainActivity, "Сначала разреши доступ к статистике приложений", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } else {
                    val i = Intent(this@MainActivity, MonitorService::class.java).setAction(MonitorService.ACTION_START)
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                    status.text = "Диагностика работает. Открой игру; приложение отметит, когда она на переднем плане."
                }
            }
        })
        content.addView(Button(this).apply {
            text = "Включить захват экрана (по разрешению)"
            setOnClickListener {
                val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION")
                startActivityForResult(manager.createScreenCaptureIntent(), captureRequest)
            }
        })
        content.addView(Button(this).apply {
            text = "Остановить захват экрана"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                status.text = "Захват экрана остановлен."
            }
        })
        content.addView(Button(this).apply {
            text = "Остановить диагностику"
            setOnClickListener {
                startService(Intent(this@MainActivity, MonitorService::class.java).setAction(MonitorService.ACTION_STOP))
                status.text = "Диагностика остановлена. Отчёт сохранён."
            }
        })
        content.addView(TextView(this).apply {
            text = "\nКАК ЭТО РАБОТАЕТ\n• Определяет, когда Arena Breakout находится на экране, без чтения чужого UID-трафика.\n• Сетевые проверки идут отдельно и не выдаются за игровой ping.\n• Захват экрана запускается только после системного разрешения Android. Сохраняются кадры с временными метками раз в 2 секунды; это не непрерывное видео и пока не распознаёт попадания автоматически.\n• Матч не будет объявляться подтверждённым только по факту открытия игры."
            textSize = 14f
            setPadding(0, dp(10), 0, dp(20))
        })
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == captureRequest && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            status.text = "Захват экрана разрешён. Кадры будут сохраняться каждые 2 секунды."
        } else if (requestCode == captureRequest) {
            status.text = "Захват экрана не включён: разрешение не выдано."
        }
    }

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }
}
