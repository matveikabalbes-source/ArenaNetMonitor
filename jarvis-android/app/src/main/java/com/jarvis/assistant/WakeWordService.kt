package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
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
import android.util.Log
import java.util.Locale

class WakeWordService : Service(), RecognitionListener, TextToSpeech.OnInitListener {
    private var rec: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ready = false
    private var pending: String? = null
    private var listening = false
    private var wakeDetected = false
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Jarvis", NotificationManager.IMPORTANCE_LOW)
            )
        }

        val notification = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Jarvis")
                .setContentText("Ожидаю слово «Джарвис»")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Jarvis")
                .setContentText("Ожидаю слово «Джарвис»")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
        }
        startForeground(NOTIFICATION_ID, notification)

        Log.i(TAG, "Starting explicit TTS engine: $GOOGLE_TTS")
        tts = TextToSpeech(this, this, GOOGLE_TTS)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                Log.i(TAG, "TTS utterance started: id=$id")
            }

            override fun onDone(id: String?) {
                Log.i(TAG, "TTS utterance done: id=$id")
                handler.post { listen() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                Log.e(TAG, "TTS utterance error: id=$id")
                handler.postDelayed({ listen() }, 700)
            }

            override fun onError(id: String?, errorCode: Int) {
                Log.e(TAG, "TTS utterance error: id=$id, errorCode=$errorCode")
                handler.postDelayed({ listen() }, 700)
            }
        })

        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            rec = SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(this)
            }
            handler.postDelayed({ listen() }, 500)
        } else {
            Log.e(TAG, "Speech recognition service is not available")
        }
    }

    private fun listen() {
        if (listening || tts?.isSpeaking == true || rec == null) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        try {
            listening = true
            rec?.startListening(intent)
            Log.i(TAG, "Speech recognition listening")
        } catch (e: Exception) {
            listening = false
            Log.e(TAG, "startListening failed: ${e.javaClass.simpleName}: ${e.message}", e)
            handler.postDelayed({ listen() }, 1200)
        }
    }

    override fun onInit(status: Int) {
        val engineName = try {
            tts?.defaultEngine ?: "null"
        } catch (e: Exception) {
            "unavailable:${e.javaClass.simpleName}"
        }
        Log.i(TAG, "onInit: status=$status, engine=$engineName")

        if (status != TextToSpeech.SUCCESS) {
            ready = false
            Log.e(TAG, "TTS initialization failed: status=$status, engine=$engineName")
            return
        }

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val audioResult = tts?.setAudioAttributes(audioAttributes) ?: TextToSpeech.ERROR
        Log.i(TAG, "setAudioAttributes result=$audioResult, engine=$engineName")

        val languageResult = tts?.setLanguage(Locale("ru", "RU")) ?: TextToSpeech.ERROR
        Log.i(TAG, "setLanguage(ru-RU) result=$languageResult, engine=$engineName")
        ready = languageResult >= TextToSpeech.LANG_AVAILABLE

        if (ready) {
            pending?.let {
                pending = null
                speak(it)
            }
        } else {
            Log.e(TAG, "Russian voice is unavailable: result=$languageResult, engine=$engineName")
        }
    }

    private fun speak(text: String) {
        if (!ready) {
            pending = text
            Log.w(TAG, "TTS not ready; queued text. init engine=${tts?.defaultEngine}")
            return
        }
        val result = tts?.speak(
            text,
            TextToSpeech.QUEUE_FLUSH,
            null,
            "jarvis_${System.currentTimeMillis()}"
        ) ?: TextToSpeech.ERROR
        Log.i(TAG, "speak result=$result, engine=${tts?.defaultEngine}, textLength=${text.length}")
        if (result != TextToSpeech.SUCCESS) {
            Log.e(TAG, "speak rejected: result=$result")
            handler.postDelayed({ listen() }, 700)
        }
    }

    override fun onPartialResults(results: Bundle?) {
        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull().orEmpty().lowercase(Locale("ru", "RU"))
        if ("джарвис" in text && !wakeDetected) {
            wakeDetected = true
            Log.i(TAG, "Wake word detected in partial result")
            rec?.stopListening()
            speak("Слушаю")
        }
    }

    override fun onResults(results: Bundle?) {
        listening = false
        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull().orEmpty()
        if (wakeDetected) {
            wakeDetected = false
            Log.i(TAG, "Final result received after wake word")
            return
        }

        if (text.isNotBlank()) {
            if ("джарвис" in text.lowercase(Locale("ru", "RU"))) {
                speak("Слушаю")
            } else {
                speak("Вы сказали: $text")
            }
        } else {
            handler.postDelayed({ listen() }, 300)
        }
    }

    override fun onError(error: Int) {
        listening = false
        wakeDetected = false
        Log.w(TAG, "SpeechRecognizer error=$error")
        handler.postDelayed({ listen() }, if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1600 else 800)
    }

    override fun onReadyForSpeech(params: Bundle?) { Log.i(TAG, "Recognizer ready") }
    override fun onBeginningOfSpeech() { Log.i(TAG, "Speech started") }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() { Log.i(TAG, "Speech ended") }
    override fun onEvent(eventType: Int, params: Bundle?) {}
    override fun onPartialResults(partialResults: Bundle?) { onPartialResults(partialResults) }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        rec?.cancel()
        rec?.destroy()
        rec = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "JARVIS_TTS"
        private const val CHANNEL_ID = "jarvis_voice"
        private const val NOTIFICATION_ID = 1
        private const val GOOGLE_TTS = "com.google.android.tts"
    }
}
