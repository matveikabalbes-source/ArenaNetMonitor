package com.example.arenanetmonitor2

import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.ClipboardManager
import android.content.ClipData
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ImageView
import android.os.Handler
import android.os.Looper
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : Activity() {
    private val captureRequest = 701
    private val exportRequest = 702
    private var latestRawReport = "Отчёт ещё не сформирован."
    private var pendingExportText = ""
    private val gamePackage = "com.proximabeta.mf.uamo"
    private lateinit var gameStatus: TextView
    private val uiHandler = Handler(Looper.getMainLooper())
    private val gameCheck = object : Runnable { override fun run() { updateGameIndicator(); uiHandler.postDelayed(this, 2000) } }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private lateinit var status: TextView
    private lateinit var monitorPage: ScrollView
    private lateinit var reportPage: ScrollView
    private lateinit var reportText: TextView
    private lateinit var technicalPage: ScrollView
    private lateinit var technicalText: TextView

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
        val gameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        val gameIcon = ImageView(this).apply {
            try { setImageDrawable(packageManager.getApplicationIcon(gamePackage)) }
            catch (_: Exception) { setImageResource(android.R.drawable.sym_def_app_icon) }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        }
        gameRow.addView(gameIcon)
        gameStatus = TextView(this).apply {
            text = "Arena Breakout: проверяю доступность…"
            textSize = 15f
            setPadding(dp(12), 0, 0, 0)
        }
        gameRow.addView(gameStatus)
        root.addView(gameRow)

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
            text = "ПОСМОТРЕТЬ ПОСЛЕДНИЙ ОТЧЁТ"
            textSize = 16f
            setOnClickListener {
                refreshReport()
                monitorPage.visibility = android.view.View.GONE
                reportPage.visibility = android.view.View.VISIBLE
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
        monitorPage = scroll
        reportText = TextView(this).apply { textSize = 14f; setTextIsSelectable(true); setPadding(dp(14), dp(12), dp(14), dp(20)) }
        reportPage = ScrollView(this)
        val reportContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        reportContent.addView(Button(this).apply { text = "Обновить понятный разбор"; setOnClickListener { refreshReport() } })
        reportContent.addView(reportText)
        reportPage.addView(reportContent)
        technicalText = TextView(this).apply { textSize = 12f; setTextIsSelectable(true); setPadding(dp(12), dp(12), dp(12), dp(20)) }
        technicalPage = ScrollView(this)
        val technicalContent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        technicalContent.addView(Button(this).apply { text = "Обновить технические данные"; setOnClickListener { refreshTechnicalReport() } })
        technicalContent.addView(Button(this).apply { text = "Скопировать все данные"; setOnClickListener { copyTechnicalReport() } })
        technicalContent.addView(Button(this).apply { text = "Сохранить текстовый отчёт"; setOnClickListener { saveTechnicalReport() } })
        technicalContent.addView(Button(this).apply { text = "Сохранить полный пакет с кадрами (ZIP)"; setOnClickListener { saveFullPackage() } })
        technicalContent.addView(Button(this).apply { text = "Отправить ChatGPT на анализ"; setOnClickListener { shareTechnicalReport() } })
        technicalContent.addView(technicalText)
        technicalPage.addView(technicalContent)
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabs.addView(Button(this@MainActivity).apply {
            text = "Монитор"
            setOnClickListener { monitorPage.visibility = android.view.View.VISIBLE; reportPage.visibility = android.view.View.GONE; technicalPage.visibility = android.view.View.GONE }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        tabs.addView(Button(this@MainActivity).apply {
            text = "Разбор игры"
            setOnClickListener { monitorPage.visibility = android.view.View.GONE; reportPage.visibility = android.view.View.VISIBLE; technicalPage.visibility = android.view.View.GONE; refreshReport() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        tabs.addView(Button(this@MainActivity).apply {
            text = "Для ChatGPT"
            setOnClickListener { monitorPage.visibility = android.view.View.GONE; reportPage.visibility = android.view.View.GONE; technicalPage.visibility = android.view.View.VISIBLE; refreshTechnicalReport() }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        root.addView(tabs)
        root.addView(monitorPage, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(reportPage, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(technicalPage, LinearLayout.LayoutParams(-1, 0, 1f))
        technicalPage.visibility = android.view.View.GONE
        reportPage.visibility = android.view.View.GONE
        setContentView(root)
        updateGameIndicator()
        uiHandler.post(gameCheck)
    }


    private fun updateGameIndicator() {
        if (!hasUsageAccess()) {
            gameStatus.text = "Arena Breakout: доступ не выдан"
            return
        }
        try {
            val manager = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val end = System.currentTimeMillis()
            val events = manager.queryEvents(end - 10 * 60 * 1000L, end)
            val event = UsageEvents.Event()
            var last: Int? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.packageName == gamePackage) {
                    when (event.eventType) {
                        UsageEvents.Event.MOVE_TO_FOREGROUND -> last = UsageEvents.Event.MOVE_TO_FOREGROUND
                        UsageEvents.Event.MOVE_TO_BACKGROUND -> last = UsageEvents.Event.MOVE_TO_BACKGROUND
                    }
                }
            }
            gameStatus.text = when (last) {
                UsageEvents.Event.MOVE_TO_FOREGROUND -> "Arena Breakout: ИГРА ОТКРЫТА ✓"
                UsageEvents.Event.MOVE_TO_BACKGROUND -> "Arena Breakout: сейчас не на экране"
                else -> if (isGameInstalled()) "Arena Breakout установлена; ожидаю запуск" else "Arena Breakout не найдена на устройстве"
            }
        } catch (_: Exception) {
            gameStatus.text = "Не удалось проверить состояние Arena Breakout"
        }
    }

    private fun isGameInstalled(): Boolean = try {
        packageManager.getApplicationInfo(gamePackage, 0)
        true
    } catch (_: Exception) { false }

    override fun onDestroy() {
        uiHandler.removeCallbacks(gameCheck)
        super.onDestroy()
    }

    private fun refreshTechnicalReport() {
        val dir = File(getExternalFilesDir(null), "reports")
        val report = dir.listFiles()?.filter { it.extension.equals("csv", true) }?.maxByOrNull { it.lastModified() }
        if (report == null) { latestRawReport = "ОТЧЁТ НЕ НАЙДЕН. Сначала запусти диагностику и останови её после игры."; technicalText.text = latestRawReport; return }
        val raw = try { report.readText() } catch (e: Exception) { "Ошибка чтения CSV: ${e.message}" }
        val capturesDir = File(getExternalFilesDir(null), "captures")
        val captures = capturesDir.listFiles()?.count { it.extension.equals("jpg", true) } ?: 0
        latestRawReport = "ARENA NET MONITOR — TECHNICAL EXPORT\nФайл: ${report.name}\nРазмер: ${report.length()} bytes\nСохранено кадров: $captures\nПакет игры: $gamePackage\nВАЖНО: DNS/TCP — контрольные проверки, не игровой ping и не измерение потери игровых пакетов.\nЗахват экрана пока сохраняет кадры периодически и не распознаёт попадания автоматически.\n=== RAW CSV ===\n$raw\n=== END ===\n"
        technicalText.text = latestRawReport
    }

    private fun copyTechnicalReport() {
        refreshTechnicalReport()
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Arena Net Monitor report", latestRawReport))
        Toast.makeText(this, "Технический отчёт скопирован", Toast.LENGTH_LONG).show()
    }

    private fun saveTechnicalReport() {
        refreshTechnicalReport()
        pendingExportText = latestRawReport
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "ArenaNetMonitor_technical_report.txt")
        }
        startActivityForResult(intent, exportRequest)
    }

    private fun saveFullPackage() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, "ArenaNetMonitor_FullReport.zip")
        }
        startActivityForResult(intent, 703)
    }
    private fun zipDirectory(zip: ZipOutputStream, directory: File, prefix: String) {
        val files = directory.listFiles() ?: return
        for (file in files) {
            if (file.isDirectory) zipDirectory(zip, file, prefix + file.name + "/")
            else {
                zip.putNextEntry(ZipEntry(prefix + file.name))
                file.inputStream().use { input -> input.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }
    private fun writeFullPackage(uri: android.net.Uri) {
        contentResolver.openOutputStream(uri)?.use { output ->
            ZipOutputStream(output).use { zip ->
                val base = getExternalFilesDir(null)
                for (folder in listOf("reports", "events", "captures")) {
                    val dir = File(base, folder)
                    if (dir.exists()) zipDirectory(zip, dir, "$folder/")
                }
                zip.putNextEntry(ZipEntry("README.txt"))
                val note = "OCR events describe visible UI clues only; they do not prove server-side hit registration. DNS/TCP probes are control checks, not in-game ping or proof of game packet loss.\n"
                zip.write(note.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        } ?: throw IllegalStateException("Не удалось открыть файл для записи")
    }

    private fun shareTechnicalReport() {
        refreshTechnicalReport()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Arena Net Monitor — технический отчёт")
            putExtra(Intent.EXTRA_TEXT, latestRawReport)
        }
        startActivity(Intent.createChooser(send, "Отправить технический отчёт"))
    }
    private fun refreshTechnicalReport() {
        val base = getExternalFilesDir(null)
        val reports = File(base, "reports")
        val report = reports.listFiles()?.filter { it.extension.equals("csv", true) }?.maxByOrNull { it.lastModified() }
        val events = File(base, "events").listFiles()?.filter { it.extension.equals("csv", true) }?.maxByOrNull { it.lastModified() }
        val captures = File(base, "captures").listFiles()?.count { it.extension.equals("jpg", true) } ?: 0
        val raw = if (report == null) "Сетевой CSV не найден." else try { report.readText() } catch (e: Exception) { "Ошибка чтения: ${e.message}" }
        val eventRaw = if (events == null) "Файл событий ещё не создан." else try { events.readText() } catch (e: Exception) { "Ошибка чтения: ${e.message}" }
        latestRawReport = "ARENA NET MONITOR 2 — FULL TECHNICAL EXPORT\nСетевой файл: ${report?.name ?: "нет"}\nФайл игровых событий: ${events?.name ?: "нет"}\nСохранено кадров: $captures\n\nВАЖНО: контрольные DNS/TCP замеры не равны игровому ping и не доказывают потерю игровых пакетов. OCR описывает только видимые признаки интерфейса; он не подтверждает серверную регистрацию урона.\n\n=== NETWORK CSV ===\n$raw\n=== GAME EVENTS CSV ===\n$eventRaw\n=== END ==="
        technicalText.text = latestRawReport
    }
    private fun copyTechnicalReport() {
        refreshTechnicalReport()
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Arena Net Monitor 2 report", latestRawReport))
        Toast.makeText(this, "Технический отчёт скопирован", Toast.LENGTH_LONG).show()
    }
    private fun saveTechnicalReport() {
        refreshTechnicalReport()
        pendingExportText = latestRawReport
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "ArenaNetMonitor_full_report.txt")
        }
        startActivityForResult(intent, exportRequest)
    }
    private fun shareTechnicalReport() {
        refreshTechnicalReport()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Arena Net Monitor 2 — полный отчёт")
            putExtra(Intent.EXTRA_TEXT, latestRawReport)
        }
        startActivity(Intent.createChooser(send, "Отправить технический отчёт"))
    }

    private fun refreshReport() {
        val dir = File(getExternalFilesDir(null), "reports")
        val report = dir.listFiles()?.filter { it.extension.equals("csv", true) }?.maxByOrNull { it.lastModified() }
        if (report == null) {
            reportText.text = "Отчёта пока нет.\n\n1. Перейди во вкладку «Монитор».\n2. Разреши доступ к статистике приложений.\n3. Запусти диагностику и поиграй.\n4. Останови диагностику и вернись сюда."
            return
        }
        val rows = try { report.readLines().drop(1).map { it.split(",") }.filter { it.size >= 10 } } catch (_: Exception) { emptyList() }
        if (rows.isEmpty()) { reportText.text = "Файл отчёта найден, но данных в нём пока нет."; return }
        val foreground = rows.count { it[2] == "true" }
        val outside = rows.size - foreground
        val wifi = rows.mapNotNull { it[6].toIntOrNull()?.takeIf { v -> v in -100..-1 } }
        val tcp = rows.mapNotNull { it[8].toLongOrNull()?.takeIf { v -> v >= 0 } }.sorted()
        val failed = rows.count { it[8].toLongOrNull() == -1L }
        val captures = File(getExternalFilesDir(null), "captures").listFiles()?.count { it.extension.equals("jpg", true) } ?: 0
        val eventFile = File(getExternalFilesDir(null), "events").listFiles()?.filter { it.name.startsWith("game_events_") && it.extension.equals("csv", true) }?.maxByOrNull { it.lastModified() }
        val eventLines = try { eventFile?.readLines()?.drop(1) ?: emptyList() } catch (_: Exception) { emptyList() }
        val stateChanges = eventLines.count { it.contains(",STATE_CHANGE,") }
        val hitClues = eventLines.count { it.contains("POSSIBLE_HIT_INDICATOR") }
        val deathClues = eventLines.count { it.contains("DEATH_INDICATOR") }
        val lastEvents = eventLines.takeLast(8).joinToString("\n") { it.take(180) }
        val median = if (tcp.isEmpty()) "нет данных" else "${tcp[tcp.size / 2]} мс"
        val wifiText = if (wifi.isEmpty()) "не измерен" else "${wifi.minOrNull()}…${wifi.maxOrNull()} dBm"
        reportText.text = "РАЗБОР ПОСЛЕДНЕЙ ДИАГНОСТИКИ\n\nПериод: ${rows.first()[0]} — ${rows.last()[0]}\nВсего сетевых замеров: ${rows.size}\n\nЧТО ПРОИСХОДИЛО\n• Arena Breakout была на экране: $foreground замеров (примерно ${foreground * 5 / 60} мин).\n• Игра не была на экране: $outside замеров.\n• Сохранено кадров: $captures.\n• OCR-событий и смен состояний: ${eventLines.size}; смен состояний: $stateChanges.\n• Возможных видимых маркеров попадания: $hitClues; индикаторов смерти: $deathClues.\n\nПОСЛЕДНИЕ СОБЫТИЯ OCR\n${if (lastEvents.isBlank()) "Нет распознанных событий. Убедись, что включён захват экрана." else lastEvents}\n\nСЕТЬ\n• Уровень Wi-Fi: $wifiText. Чем ближе к нулю, тем сильнее сигнал.\n• Медиана контрольного TCP-подключения к игровому адресу: $median. Это НЕ игровой ping.\n• Неудачных контрольных подключений: $failed. Это не означает потерю игровых пакетов.\n\nОГРАНИЧЕНИЯ\nOCR определяет только текстовые признаки интерфейса: меню, загрузку, вероятный HUD матча, смерть и возможные hit-маркеры. Это оценка, а не подтверждённое состояние матча. Выстрелы, попадания и регистрацию урона на сервере приложение не может надёжно подтвердить без телеметрии игры."
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == exportRequest && resultCode == RESULT_OK && data?.data != null) {
            try { contentResolver.openOutputStream(data.data!!)?.use { it.write(pendingExportText.toByteArray(Charsets.UTF_8)) }; Toast.makeText(this, "Отчёт сохранён", Toast.LENGTH_LONG).show() }
            catch (e: Exception) { Toast.makeText(this, "Ошибка сохранения: ${e.message}", Toast.LENGTH_LONG).show() }
            return
        }
        if (requestCode == 703 && resultCode == RESULT_OK && data?.data != null) {
            try { writeFullPackage(data.data!!); Toast.makeText(this, "Полный пакет с кадрами сохранён", Toast.LENGTH_LONG).show() }
            catch (e: Exception) { Toast.makeText(this, "Ошибка ZIP-экспорта: ${e.message}", Toast.LENGTH_LONG).show() }
            return
        }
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
