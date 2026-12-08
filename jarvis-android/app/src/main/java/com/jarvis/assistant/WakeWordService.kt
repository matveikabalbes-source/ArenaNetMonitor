package com.jarvis.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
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
    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Jarvis", NotificationManager.IMPORTANCE_LOW)
            )
        }

        startForeground(NOTIFICATION_ID, buildNotification("Ожидаю слово «Джарвис»"))
        postStatus("Служба запущена. Инициализация TTS…")

        val installedEngines = try {
            TextToSpeech(this).getEngines().joinToString { it.name }
        } catch (e: Exception) {
            "unavailable:${e.javaClass.simpleName}"
        }
        report("TTS engines installed: $installedEngines")
        report("Creating TTS with Android system default engine")
        // Do not hard-code Google TTS: use the engine selected in Android settings.
        tts = TextToSpeech(this, this)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                report("TTS: воспроизведение началось; id=$id")
            }

            override fun onDone(id: String?) {
                report("TTS: воспроизведение завершено; id=$id")
                abandonFocus()
                handler.post { listen() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                report("TTS: ошибка воспроизведения; id=$id")
                abandonFocus()
                handler.postDelayed({ listen() }, 700)
            }

            override fun onError(id: String?, errorCode: Int) {
                report("TTS: ошибка воспроизведения; id=$id; errorCode=$errorCode")
                abandonFocus()
                handler.postDelayed({ listen() }, 700)
            }
        })

        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            rec = SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(this)
            }
            handler.postDelayed({ listen() }, 500)
        } else {
            report("Ошибка: служба распознавания речи недоступна")
        }
    }

    private fun buildNotification(message: String): Notification {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Jarvis")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("Jarvis")
                .setContentText(message)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .build()
        }
    }

    private fun report(message: String) {
        Log.i(TAG, message)
        postStatus(message)
    }

    private fun postStatus(message: String) {
        val intent = Intent(ACTION_TTS_STATUS).setPackage(packageName)
            .putExtra(EXTRA_STATUS, message)
        sendBroadcast(intent)
        if (::audioManager.isInitialized) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(message.take(100)))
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
            report("startListening: ошибка ${e.javaClass.simpleName}: ${e.message}")
            handler.postDelayed({ listen() }, 1200)
        }
    }

    override fun onInit(status: Int) {
        val engineName = try {
            tts?.defaultEngine ?: "null"
        } catch (e: Exception) {
            "unavailable:${e.javaClass.simpleName}"
        }
        report("onInit: status=$status; engine=$engineName")

        if (status != TextToSpeech.SUCCESS) {
            ready = false
            report("TTS init FAILED: code=$status; engine=$engineName")
            return
        }

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val attributesResult = tts?.setAudioAttributes(attributes) ?: TextToSpeech.ERROR
        report("setAudioAttributes: code=$attributesResult; engine=$engineName")

        val languageResult = tts?.setLanguage(Locale("ru", "RU")) ?: TextToSpeech.ERROR
        report("setLanguage(ru-RU): code=$languageResult; engine=$engineName")
        ready = languageResult >= TextToSpeech.LANG_AVAILABLE

        if (ready) {
            report("TTS готов; язык принят (code=$languageResult); engine=$engineName")
            pending?.let { queued ->
                pending = null
                speak(queued)
            }
        } else {
            report("Русский голос недоступен: setLanguage code=$languageResult; engine=$engineName")
        }
    }

    private fun requestFocus(): Int {
        val speechAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(speechAttributes)
                .setOnAudioFocusChangeListener { change ->
                    report("audioFocus changed: code=$change")
                }
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = request
            audioManager.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            )
        }
        hasAudioFocus = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        report("requestAudioFocus(AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK): code=$result; granted=$hasAudioFocus")
        return result
    }

    private fun abandonFocus() {
        if (!hasAudioFocus) return
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) } ?: AudioManager.AUDIOFOCUS_REQUEST_FAILED
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
        hasAudioFocus = false
        report("abandonAudioFocus: code=$result")
    }

    private fun speak(text: String) {
        val engineName = try {
            tts?.defaultEngine ?: "null"
        } catch (e: Exception) {
            "unavailable:${e.javaClass.simpleName}"
        }
        report("speak requested: engine=$engineName; ready=$ready; textLength=${text.length}")

        if (!ready) {
            pending = text
            report("speak deferred: TTS not ready; engine=$engineName")
            return
        }

        val focusResult = requestFocus()
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            report("speak NOT called: audio focus denied; focusCode=$focusResult; engine=$engineName")
            handler.postDelayed({ listen() }, 700)
            return
        }

        val speakResult = try {
            tts?.speak(
                text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                "jarvis_${System.currentTimeMillis()}"
            ) ?: TextToSpeech.ERROR
        } catch (e: Exception) {
            report("speak threw ${e.javaClass.simpleName}: ${e.message}; engine=$engineName")
            TextToSpeech.ERROR
        }
        report("speak: code=$speakResult; engine=$engineName; textLength=${text.length}")
        if (speakResult != TextToSpeech.SUCCESS) {
            abandonFocus()
            handler.postDelayed({ listen() }, 700)
        }
    }

    override fun onPartialResults(results: Bundle?) {
        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull().orEmpty().lowercase(Locale("ru", "RU"))
        if ("джарвис" in text && !wakeDetected) {
            wakeDetected = true
            report("Wake word detected")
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
            report("Final result received after wake word")
            return
        }
        if (text.isNotBlank()) {
            if ("джарвис" in text.lowercase(Locale("ru", "RU"))) speak("Слушаю")
            else speak("Вы сказали: $text")
        } else {
            handler.postDelayed({ listen() }, 300)
        }
    }

    override fun onError(error: Int) {
        listening = false
        wakeDetected = false
        report("SpeechRecognizer error=$error")
        handler.postDelayed({ listen() }, if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1600 else 800)
    }

    override fun onReadyForSpeech(params: Bundle?) { Log.i(TAG, "Recognizer ready") }
    override fun onBeginningOfSpeech() { Log.i(TAG, "Speech started") }
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() { Log.i(TAG, "Speech ended") }
    override fun onEvent(eventType: Int, params: Bundle?) {}

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        abandonFocus()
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
        const val ACTION_TTS_STATUS = "com.jarvis.assistant.TTS_STATUS"
        const val EXTRA_STATUS = "status"
        private const val TAG = "JARVIS_TTS"
        private const val CHANNEL_ID = "jarvis_voice"
        private const val NOTIFICATION_ID = 1
    }
}
