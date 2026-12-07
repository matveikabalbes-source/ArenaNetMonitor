package com.example.arenanetmonitor2

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * On-device OCR of visible game UI. It records observable clues, not server-confirmed game events.
 */
class GameEventAnalyzer(private val outputDir: File) {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var busy = false
    private var lastState = "UNKNOWN"
    private var lastEventAt = 0L
    private var lastSampleAt = 0L
    private val logFile: File by lazy {
        outputDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        File(outputDir, "game_events_$stamp.csv").apply {
            writeText("timestamp,elapsed_ms,event,state,ocr_text\n")
        }
    }

    @Synchronized
    fun analyze(bitmap: Bitmap) {
        if (busy) return
        busy = true
        val elapsed = SystemClock.elapsedRealtime()
        val wall = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date())
        val ownedBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        try {
            recognizer.process(InputImage.fromBitmap(ownedBitmap, 0))
                .addOnSuccessListener { result ->
                    val text = result.text.replace("\n", " ").replace("\r", " ").trim()
                    val normalized = text.lowercase(Locale.US)
                    val state = classifyState(normalized)
                    val marker = classifyMarker(normalized)
                    // Periodic samples distinguish empty OCR from unrecognized visible text.
                    if (elapsed - lastSampleAt >= 5_000L) {
                        append(wall, elapsed, "OCR_SAMPLE", state, text)
                        lastSampleAt = elapsed
                    }
                    if (state != lastState) {
                        append(wall, elapsed, "STATE_CHANGE", state, text)
                        lastState = state
                    }
                    if (marker != null && elapsed - lastEventAt > 700) {
                        append(wall, elapsed, marker, state, text)
                        lastEventAt = elapsed
                    }
                }
                .addOnFailureListener { error ->
                    append(wall, elapsed, "OCR_ERROR", "PROCESSING_FAILED", error.javaClass.simpleName)
                }
                .addOnCompleteListener {
                    ownedBitmap.recycle()
                    synchronized(this) { busy = false }
                }
        } catch (_: Exception) {
            ownedBitmap.recycle()
            busy = false
        }
    }

    private fun classifyState(t: String): String = when {
        listOf("loading", "connecting", "matchmaking", "reconnecting", "загрузка").any { it in t } -> "LOADING_OR_CONNECTING"
        listOf("eliminated", "you are dead", "killed by", "spectating", "убит", "погиб").any { it in t } -> "DEAD_OR_SPECTATING"
        listOf("extract", "extraction", "time left", "survive", "ammo", "reload", "health", "armor", "撤离").any { it in t } -> "LIKELY_MATCH_HUD"
        listOf("play", "start", "lobby", "warehouse", "loadout", "оператор", "склад").any { it in t } -> "LIKELY_MENU"
        else -> "GAME_VISIBLE_STATE_UNCERTAIN"
    }

    private fun classifyMarker(t: String): String? = when {
        listOf("hit", "hit marker", "damage dealt", "knocked down", "击中").any { it in t } -> "POSSIBLE_HIT_INDICATOR"
        listOf("eliminated", "killed by", "you are dead", "убит", "погиб").any { it in t } -> "DEATH_INDICATOR"
        listOf("match found", "deploying", "insertion", "raid started").any { it in t } -> "POSSIBLE_MATCH_START"
        listOf("extracted", "mission complete", "raid over").any { it in t } -> "POSSIBLE_MATCH_END"
        else -> null
    }

    @Synchronized
    private fun append(timestamp: String, elapsed: Long, event: String, state: String, text: String) {
        val safe = text.replace("\\", "\\\\").replace("\"", "\"\"").replace("\n", " ")
        logFile.appendText("\"$timestamp\",$elapsed,$event,$state,\"$safe\"\n")
    }

    fun close() {
        recognizer.close()
    }
}
