package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.util.Log
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class WakeWordService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    companion object { const val ACTION_SPEECH_STATE = "com.jarvis.assistant.SPEECH_STATE" }
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var ttsInitComplete = false
    private var ttsInitStatus: Int? = null
    private val ttsInitWatchdog = Runnable {
        if (!ttsInitComplete) {
            publish("Android не ответил на запуск синтеза речи. Проверьте выбранный движок TTS в настройках телефона")
            pendingSpeech?.let { publish("Текст ответа сохранён: «$it»") }
        }
    }
    private var waitingForCommand = false
    private var pendingSpeech: String? = null
    private var listening = false
    private val handler = Handler(Looper.getMainLooper())
    private val channelId = "jarvis_listener"
    private val resultWatchdog = Runnable {
        if (listening) {
            listening = false
            publish("Распознаватель не вернул текст. Перезапускаю прослушивание…")
            restartListening(500)
        }
    }

    override fun onCreate() {
        super.onCreate()
        publish("Голосовая служба создана. Подготавливаю микрофон…")
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                val channel = NotificationChannel(channelId, "JARVIS — голосовое ожидание", NotificationManager.IMPORTANCE_LOW)
                getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
            }
            val notification = if (Build.VERSION.SDK_INT >= 26)
                Notification.Builder(this, channelId).setContentTitle("JARVIS активен").setContentText("Ожидаю команду «Джарвис»").setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
            else Notification.Builder(this).setContentTitle("JARVIS активен").setContentText("Ожидаю команду").setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(41, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(41, notification)
            publish("Служба активна. Запускаю синтез речи…")
            tts = TextToSpeech(this, this)
            handler.postDelayed(ttsInitWatchdog, 9000)
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) { publish("Джарвис отвечает", true) }
                override fun onDone(id: String?) {
                    publish(if (waitingForCommand) "Скажите команду" else "Ожидаю слово «Джарвис»")
                    restartListening(350)
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    publish("Ошибка голосового ответа. Проверьте движок озвучивания")
                    restartListening(700)
                }
            })
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                publish("На устройстве нет службы распознавания речи")
            } else {
                publish("Служба распознавания найдена. Создаю распознаватель…")
                recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { it.setRecognitionListener(this) }
                publish("Распознаватель создан. Включаю микрофон…")
                listen()
            }
        } catch (e: SecurityException) {
            publish("Android запретил запуск микрофона: проверьте разрешение и системный доступ к микрофону")
            stopSelf()
        } catch (e: Exception) {
            publish("Сбой запуска голосовой службы: ${e.javaClass.simpleName}: ${e.message ?: "без подробностей"}")
            stopSelf()
        } catch (e: Throwable) {
            publish("Критический сбой голосовой службы: ${e.javaClass.simpleName}")
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        publish("Команда запуска получена. Проверяю голосовые компоненты…")
        return START_STICKY
    }

    private fun publish(message: String, speaking: Boolean = false, responseText: String? = null) {
        sendBroadcast(Intent(ACTION_SPEECH_STATE).setPackage(packageName)
            .putExtra("speaking", speaking).putExtra("status", message)
            .putExtra("responseText", responseText ?: ""))
    }

    private fun listen() {
        if (recognizer == null || tts?.isSpeaking == true || listening) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            // Do not force offline mode: many Android providers have no downloaded ru-RU offline model.
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        }
        try {
            listening = true
            publish("Слушаю. Скажите «Джарвис» и сразу команду")
            recognizer?.startListening(intent)
            handler.removeCallbacks(resultWatchdog)
            handler.postDelayed(resultWatchdog, 12000)
        } catch (e: SecurityException) {
            listening = false
            publish("Нет доступа к микрофону: ${e.message ?: "Android отклонил запрос"}")
            restartListening(1800)
        } catch (e: Exception) {
            listening = false
            publish("Не удалось включить распознавание: ${e.javaClass.simpleName}: ${e.message ?: "без подробностей"}")
            restartListening(1800)
        }
    }

    private fun restartListening(delay: Long = 700) {
        handler.removeCallbacks(resultWatchdog)
        // Keep the independent TTS initialization watchdog alive while restarting speech recognition.
        handler.postDelayed({
            if (recognizer != null && tts?.isSpeaking != true) {
                listening = false
                listen()
            } else if (recognizer != null) restartListening(500)
        }, delay)
    }

    override fun onResults(results: Bundle?) {
        listening = false
        handler.removeCallbacks(resultWatchdog)
        val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.lowercase(Locale("ru", "RU")).orEmpty()
        if (phrase.isBlank()) {
            publish("Пустой ответ распознавателя. Повторите")
            restartListening(500)
            return
        }
        publish("Распознано: «$phrase»")
        val normalized = phrase.replace(Regex("[^а-яё\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val wake = listOf("джарвис", "джервис", "джарвес")
        val wakeWord = wake.firstOrNull { normalized.contains(it) }
        if (waitingForCommand) {
            waitingForCommand = false
            speak(answer(normalized))
            return
        }
        if (wakeWord != null) {
            val command = normalized.substringAfter(wakeWord, "").trim()
            if (command.isNotBlank()) {
                waitingForCommand = false
                publish("Команда распознана: «$command». Выполняю…")
                speak(answer(command))
            } else {
                waitingForCommand = true
                speak("Слушаю вас.")
            }
        } else {
            publish("Слово активации не распознано. Скажите «Джарвис»")
            restartListening(400)
        }
    }

    private fun answer(command: String): String = when {
        command.contains("который час") || command.contains("сколько времени") || command.contains("время") ->
            "Сейчас " + SimpleDateFormat("HH:mm", Locale("ru", "RU")).format(Date()) + "."
        command.contains("дата") || command.contains("число") || command.contains("какое сегодня") ->
            "Сегодня " + SimpleDateFormat("d MMMM yyyy", Locale("ru", "RU")).format(Date()) + " года."
        command.contains("привет") -> "Здравствуйте, сэр. Рад снова быть полезным."
        command.contains("как дела") -> "Системы в норме. В отличие от некоторых представителей окружающей среды."
        command.contains("стоп") || command.contains("замолчи") -> "Разумеется. Перехожу в режим ожидания."
        else -> "Я вас услышал. Команда распознана. Пока мои локальные функции ограничены, но голосовой канал работает."
    }

    private fun speak(text: String) {
        if (!ttsReady) {
            pendingSpeech = text
            publish("Команда принята. Готовлю голосовой ответ…", responseText = text)
            return
        }

        try {
            val engine = tts
            if (engine == null) {
                Log.e("JARVIS_TTS", "speak failed: result=null, initStatus=$ttsInitStatus, reason=TextToSpeech instance is null")
                publish("Синтез речи недоступен. Ответ показан на экране", responseText = text)
                restartListening(700)
                return
            }

            val engineName = try { engine.defaultEngine ?: "null" } catch (e: Exception) { "unavailable:${e.javaClass.simpleName}" }
            val result = engine.speak(
                text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "jarvis_" + System.currentTimeMillis()
            )
            Log.i("JARVIS_TTS", "speak: result=${result} (${if (result == TextToSpeech.SUCCESS) "SUCCESS" else "ERROR"}), initStatus=${ttsInitStatus}, engine=${engineName}, textLength=${text.length}")

            if (result != TextToSpeech.SUCCESS) {
                Log.e("JARVIS_TTS", "speak failed: result=$result, initStatus=$ttsInitStatus")
                publish("Системный движок отклонил озвучивание (код $result). Ответ показан на экране", responseText = text)
                restartListening(700)
            }
        } catch (e: Exception) {
            Log.e("JARVIS_TTS", "speak exception: result=not-returned, initStatus=$ttsInitStatus", e)
            publish("Ошибка вызова синтеза речи: ${e.javaClass.simpleName}. Ответ показан на экране", responseText = text)
            restartListening(700)
        }
    }

    override fun onInit(status: Int) {
        ttsInitComplete = true
        ttsInitStatus = status
        handler.removeCallbacks(ttsInitWatchdog)
        val engineName = try { tts?.defaultEngine ?: "null" } catch (e: Exception) { "unavailable:${e.javaClass.simpleName}" }
        Log.i("JARVIS_TTS", "onInit: status=${status} (${if (status == TextToSpeech.SUCCESS) "SUCCESS" else "ERROR"}), engine=${engineName}")
        if (status == TextToSpeech.SUCCESS) {
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val audioAttributesResult = tts?.setAudioAttributes(audioAttributes) ?: TextToSpeech.ERROR
            Log.i("JARVIS_TTS", "setAudioAttributes: result=${audioAttributesResult} (${if (audioAttributesResult == TextToSpeech.SUCCESS) "SUCCESS" else "ERROR"}), initStatus=${status}, engine=${engineName}")
            if (audioAttributesResult != TextToSpeech.SUCCESS) {
                Log.e("JARVIS_TTS", "setAudioAttributes failed: result=$audioAttributesResult, initStatus=$status, engine=$engineName")
            }
            val result = tts?.setLanguage(Locale("ru", "RU")) ?: TextToSpeech.ERROR
            Log.i("JARVIS_TTS", "setLanguage(ru-RU): result=${result}, initStatus=${status}, engine=${engineName}")
            ttsReady = result >= TextToSpeech.LANG_AVAILABLE
            if (ttsReady) {
                tts?.setPitch(0.82f)
                tts?.setSpeechRate(0.88f)
                publish("Голосовой движок готов")
                pendingSpeech?.let { pendingSpeech = null; speak(it) }
            } else {
                publish("Русский голосовой пакет недоступен (код $result). Установите русский голос в настройках синтеза речи", responseText = pendingSpeech)
                pendingSpeech?.let { text ->
                    val fallback = tts?.setLanguage(Locale.getDefault()) ?: TextToSpeech.ERROR
                    Log.i("JARVIS_TTS", "setLanguage(default=${Locale.getDefault().toLanguageTag()}): result=${fallback}, initStatus=${status}, engine=${engineName}")
                    if (fallback >= TextToSpeech.LANG_AVAILABLE) {
                        ttsReady = true
                        tts?.setPitch(0.82f)
                        tts?.setSpeechRate(0.88f)
                        pendingSpeech = null
                        speak(text)
                    }
                }
            }
        } else {
            publish("Движок синтеза речи не запустился (код $status). Проверьте приложение «Преобразование текста в речь»", responseText = pendingSpeech)
        }
    }

    override fun onReadyForSpeech(params: Bundle?) { publish(if (waitingForCommand) "Слушаю вашу команду…" else "Микрофон слушает. Скажите «Джарвис»") }
    override fun onBeginningOfSpeech() { publish("Слышу речь…") }
    override fun onEndOfSpeech() {
        publish("Речь принята, распознаю…")
        handler.removeCallbacks(resultWatchdog)
        handler.postDelayed(resultWatchdog, 10000)
    }
    override fun onError(error: Int) {
        listening = false
        handler.removeCallbacks(resultWatchdog)
        val message = when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Ошибка аудиозаписи микрофона"
            SpeechRecognizer.ERROR_CLIENT -> "Сбой клиента распознавания речи"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет разрешения на микрофон"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Служба распознавания недоступна по сети"
            SpeechRecognizer.ERROR_NO_MATCH -> "Речь не распознана. Повторите «Джарвис»"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Служба распознавания занята"
            SpeechRecognizer.ERROR_SERVER -> "Ошибка сервера распознавания"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Не услышал речь. Жду слово «Джарвис»"
            else -> "Ошибка распознавания: $error"
        }
        publish(message)
        restartListening(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1800 else 700)
    }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
    override fun onPartialResults(partialResults: Bundle?) {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        publish("Прослушивание остановлено")
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
