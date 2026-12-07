package com.example.arenanetmonitor

import android.app.Activity
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private lateinit var monitorPage: LinearLayout
    private lateinit var reportPage: LinearLayout
    private lateinit var reportText: TextView
    private var reportFile: File? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(16), dp(18), dp(12)) }
        root.addView(TextView(this).apply { text = "Arena Net Monitor"; textSize = 24f; gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(12)) })
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val tab1 = Button(this).apply { text = "Монитор"; setOnClickListener { show(false) } }
        val tab2 = Button(this).apply { text = "Разбор игры"; setOnClickListener { show(true); refreshReport() } }
        tabs.addView(tab1, LinearLayout.LayoutParams(0, dp(48), 1f))
        tabs.addView(tab2, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(tabs)
        monitorPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, 0) }
        monitorPage.addView(TextView(this).apply {
            text = "Сначала запусти диагностику, затем играй как обычно. Приложение отдельно отмечает: игра закрыта, игра открыта без явной активности, вероятно идёт матч. Началом матча считается только предположение по устойчивому сетевому обмену, а не сам запуск игры."
            textSize = 15f
        })
        monitorPage.addView(Button(this).apply { text = "Разрешение статистики приложений"; setOnClickListener { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } })
        monitorPage.addView(Button(this).apply {
            text = "Начать диагностику"
            setOnClickListener {
                if (!hasUsageAccess()) {
                    Toast.makeText(this@MainActivity, "Сначала разреши доступ к статистике использования", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                } else {
                    val i = Intent(this@MainActivity, MonitorService::class.java).setAction(MonitorService.ACTION_START)
                    if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                    Toast.makeText(this@MainActivity, "Диагностика запущена", Toast.LENGTH_SHORT).show()
                }
            }
        })
        monitorPage.addView(Button(this).apply {
            text = "Остановить и сохранить отчёт"
            setOnClickListener {
                startService(Intent(this@MainActivity, MonitorService::class.java).setAction(MonitorService.ACTION_STOP))
                Toast.makeText(this@MainActivity, "Отчёт сохранён. Открой вкладку «Разбор игры».", Toast.LENGTH_LONG).show()
            }
        })
        monitorPage.addView(TextView(this).apply {
            text = "Запись экрана пока не включена: она требует отдельного разрешения Android, расходует батарею и сама по себе не доказывает регистрацию попадания сервером."
            textSize = 13f
            setPadding(0, dp(16), 0, 0)
        })
        reportPage = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        reportPage.addView(Button(this).apply { text = "Обновить разбор"; setOnClickListener { refreshReport() } })
        reportPage.addView(Button(this).apply {
            text = "Скопировать разбор"
            setOnClickListener {
                if (reportFile == null) { Toast.makeText(this@MainActivity, "Сначала создай отчёт", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                val cb = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cb.setPrimaryClip(ClipData.newPlainText("Разбор матча", reportText.text))
                Toast.makeText(this@MainActivity, "Скопировано", Toast.LENGTH_SHORT).show()
            }
        })
        reportPage.addView(Button(this).apply {
            text = "Поделиться разбором"
            setOnClickListener {
                if (reportFile == null) { Toast.makeText(this@MainActivity, "Сначала создай отчёт", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, reportText.text.toString()) }
                startActivity(Intent.createChooser(i, "Поделиться разбором"))
            }
        })
        reportText = TextView(this).apply { textSize = 14f; setTextIsSelectable(true); setPadding(0, dp(12), 0, dp(20)) }
        val scroll = ScrollView(this).apply { addView(reportText) }
        reportPage.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(monitorPage, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(reportPage, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        show(false)
    }

    private fun show(report: Boolean) {
        monitorPage.visibility = if (report) View.GONE else View.VISIBLE
        reportPage.visibility = if (report) View.VISIBLE else View.GONE
    }

    @Suppress("DEPRECATION")
    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun refreshReport() {
        val dir = File(getExternalFilesDir(null), "reports")
        reportFile = dir.listFiles()?.filter { it.extension.equals("csv", true) }?.maxByOrNull { it.lastModified() }
        val f = reportFile
        if (f == null || !f.exists()) {
            reportText.text = "Отчёт пока не найден. Запусти диагностику, поиграй и останови её. Затем нажми «Обновить разбор»."
            return
        }
        val lines = try { f.readLines() } catch (_: Exception) { emptyList() }
        val rows = lines.drop(1).mapNotNull { it.split(",").takeIf { p -> p.size >= 10 } }
        if (rows.isEmpty()) { reportText.text = "Файл найден, но в нём пока нет данных."; return }
        val likely = rows.count { it[1] == "MATCH_LIKELY" }
        val idle = rows.count { it[1] == "GAME_OPEN_IDLE" }
        val outside = rows.count { it[1] == "GAME_NOT_FOREGROUND" }
        val unknown = rows.count { it[1] == "GAME_ACTIVITY_UNKNOWN" }
        val wifi = rows.mapNotNull { it[6].toIntOrNull()?.takeIf { n -> n in -100..-1 } }
        val tcp = rows.mapNotNull { it[8].toLongOrNull()?.takeIf { n -> n >= 0 } }.sorted()
        val failed = rows.count { it[8].toLongOrNull() == -1L }
        val out = StringBuilder()
        out.append("РАЗБОР ПОСЛЕДНЕЙ ДИАГНОСТИКИ\n")
        out.append("Период: ${rows.first()[0]} — ${rows.last()[0]}\nЗамеров: ${rows.size}\n\n")
        out.append("ЧТО ПРОИСХОДИЛО\n")
        out.append("• Вероятный матч: $likely замеров (примерно ${likely * 5 / 60} мин). Это оценка по трафику игры, не точная отметка начала матча.\n")
        out.append("• Игра открыта, но явной активности не видно: $idle замеров — вероятно меню, ожидание или загрузка.\n")
        out.append("• Игра была не на переднем плане: $outside замеров.\n")
        if (unknown > 0) out.append("• Не удалось прочитать трафик игры: $unknown замеров. В эти моменты матч определить нельзя.\n")
        out.append("\nСОЕДИНЕНИЕ\n")
        if (wifi.isNotEmpty()) out.append("• Wi-Fi сигнал: ${wifi.minOrNull()}…${wifi.maxOrNull()} dBm. Чем ближе значение к нулю, тем сильнее сигнал.\n")
        else out.append("• Уровень Wi-Fi не удалось измерить.\n")
        if (tcp.isNotEmpty()) out.append("• Контрольное TCP-подключение к игровому адресу: медиана ${tcp[tcp.size / 2]} мс. Это не игровой ping.\n")
        else out.append("• Контрольных TCP-замеров нет.\n")
        out.append("• Неудачных контрольных подключений: $failed. Это не означает потерю игровых пакетов.\n\n")
        out.append("ВАЖНО\n")
        out.append("Приложение не видит подтверждение попаданий сервером. Вероятный матч определяется по активности игры и может ошибаться. Запись экрана можно добавить отдельно, только с твоего разрешения; она поможет отмечать видимые выстрелы/изменения интерфейса, но не докажет регистрацию попадания.")
        reportText.text = out.toString()
    }
}
