package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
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
    private var waitingForCommand = false
    private val handler = Handler(Looper.getMainLooper())
    private val channelId = "jarvis_listener"

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(channelId, "JARVIS — голосовое ожидание", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = if (Build.VERSION.SDK_INT >= 26)
            Notification.Builder(this, channelId).setContentTitle("JARVIS активен").setContentText("Ожидаю команду «Джарвис»").setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        else Notification.Builder(this).setContentTitle("JARVIS активен").setContentText("Ожидаю команду").setSmallIcon(android.R.drawable.ic_btn_speak_now).build()
        startForeground(41, notification)
        tts = TextToSpeech(this, this)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { speechState(true) }
            override fun onDone(id: String?) { speechState(false) }
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { speechState(false) }
        })
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { it.setRecognitionListener(this) }
            listen()
        } else speak("Распознавание речи недоступно на этом устройстве.")
    }

    private fun speechState(value: Boolean) {
        sendBroadcast(Intent(ACTION_SPEECH_STATE).setPackage(packageName).putExtra("speaking", value))
    }

    private fun listen() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try { recognizer?.startListening(intent) } catch (_: Exception) { restartListening(1800) }
    }

    private fun restartListening(delay: Long = 700) {
        handler.postDelayed({ if (recognizer != null && tts?.isSpeaking != true) listen() else if (recognizer != null) restartListening(500) }, delay)
    }

    override fun onResults(results: Bundle?) {
        val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.lowercase(Locale("ru","RU")).orEmpty()
        if (waitingForCommand) { waitingForCommand = false; speak(answer(phrase)) }
        else if (phrase.contains("джарвис") || phrase.contains("джервис")) { waitingForCommand = true; speak("Слушаю вас.") }
        restartListening(if (waitingForCommand) 1300 else 600)
    }

    private fun answer(command: String): String = when {
        command.contains("время") -> "Сейчас " + SimpleDateFormat("HH:mm", Locale("ru","RU")).format(Date()) + "."
        command.contains("дата") || command.contains("число") -> "Сегодня " + SimpleDateFormat("d MMMM yyyy", Locale("ru","RU")).format(Date()) + " года."
        command.contains("привет") -> "Здравствуйте, сэр. Рад снова быть полезным."
        command.contains("как дела") -> "Системы в норме. В отличие от некоторых представителей окружающей среды."
        command.contains("стоп") || command.contains("замолчи") -> "Разумеется. Перехожу в режим ожидания."
        else -> "Я вас услышал. Пока мои локальные функции ограничены. Полноценный интеллектуальный диалог добавим следующим этапом."
    }

    private fun speak(text: String) {
        if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis_" + System.currentTimeMillis())
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val result = tts?.setLanguage(Locale("ru","RU"))
            ttsReady = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
            tts?.setPitch(0.82f)
            tts?.setSpeechRate(0.88f)
        }
    }

    override fun onError(error: Int) { restartListening(1500) }
    override fun onEndOfSpeech() {}
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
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
        speechState(false)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
