package com.example.aivisionapp.speech

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.Locale

enum class VoiceCommand {
    START_OBJECT_DETECTION,
    START_EMOTION_MODE,
    CHECK_WEATHER,
    SWITCH_TO_HINDI,
    SWITCH_TO_ENGLISH,
    STOP_DETECTION,
    UNKNOWN
}

class SpeechRecognizerManager(
    private val context: Context,
    private val onCommand: (VoiceCommand) -> Unit,
    private val onPartialResult: ((String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "SpeechManager"
        // Watchdog: if we haven't heard anything in this long, self-restart
        private const val WATCHDOG_MS = 12_000L
        private const val RESTART_DELAY_MS = 800L
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var shouldRestart = false

    private val watchdogRunnable = Runnable {
        Log.w(TAG, "⚠️ Watchdog fired — mic may have silently stopped. Restarting...")
        restartListening()
    }

    /** Safe to call from ANY thread */
    fun startListening() {
        Log.d(TAG, "startListening() called")
        shouldRestart = true
        mainHandler.post { initAndStart() }
    }

    private fun initAndStart() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Log.e(TAG, "initAndStart() NOT on main thread — re-posting")
            mainHandler.post { initAndStart() }
            return
        }
        if (!shouldRestart) {
            Log.d(TAG, "initAndStart() skipped — shouldRestart=false")
            return
        }
        Log.d(TAG, "initAndStart() — creating SpeechRecognizer on main thread")

        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null

        // NOTE: isRecognitionAvailable() returns false on many OEM devices (Realme, Xiaomi etc.)
        // even when Google recognizer IS installed — do NOT use it as a hard gate.
        val available = SpeechRecognizer.isRecognitionAvailable(context)
        Log.d(TAG, "isRecognitionAvailable = $available (OEM devices may report false even when available)")

        // Try Google's explicit component first (more reliable from Service context),
        // then fall back to the system-default recognizer.
        val googleComponent = ComponentName(
            "com.google.android.googlequicksearchbox",
            "com.google.android.voicesearch.serviceapi.GoogleRecognitionService"
        )

        val recognizer = try {
            val r = SpeechRecognizer.createSpeechRecognizer(context, googleComponent)
            Log.d(TAG, "Created recognizer via explicit Google component")
            r
        } catch (e: Exception) {
            Log.w(TAG, "Google component failed (${e.message}), trying default...")
            try {
                val r = SpeechRecognizer.createSpeechRecognizer(context)
                Log.d(TAG, "Created recognizer via default component")
                r
            } catch (e2: Exception) {
                Log.e(TAG, "❌ Both recognizer creations failed: ${e2.message}")
                return
            }
        }

        speechRecognizer = recognizer
        Log.d(TAG, "SpeechRecognizer instance created: $recognizer")

        recognizer.setRecognitionListener(object : RecognitionListener {

            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                resetWatchdog()
                Log.d(TAG, "✅ Mic OPEN — ready for speech input")
            }

            override fun onBeginningOfSpeech() {
                resetWatchdog() // reset watchdog when user actually speaks
                Log.d(TAG, "🎙️ Speech STARTED by user")
            }

            override fun onRmsChanged(rmsdB: Float) {
                // Uncomment for extra verbose debugging:
                // Log.v(TAG, "RMS: $rmsdB")
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                isListening = false
                Log.d(TAG, "🔇 Speech ENDED — waiting for result")
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull() ?: return
                Log.d(TAG, "Partial: \"$partial\"")
                onPartialResult?.invoke(partial)
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                stopWatchdog()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                Log.d(TAG, "onResults — raw matches: $matches")
                if (!matches.isNullOrEmpty()) {
                    val text = matches[0].lowercase(Locale.getDefault())
                    Log.d(TAG, "📝 Recognized: \"$text\"")
                    val cmd = parseCommand(text)
                    Log.d(TAG, "🗣️ → Parsed command: $cmd")
                    onCommand(cmd)
                } else {
                    Log.w(TAG, "onResults: empty/null matches")
                }
                if (shouldRestart) {
                    Log.d(TAG, "Restarting listener after result...")
                    restartListening()
                }
            }

            override fun onError(error: Int) {
                isListening = false
                stopWatchdog()
                val name = errorName(error)
                Log.w(TAG, "⚠️ onError: $name (code=$error)")
                if (!shouldRestart) return
                when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        Log.e(TAG, "❌ RECORD_AUDIO permission denied — cannot listen!")
                        // Don't restart
                    }
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        // Normal — just restart
                        Log.d(TAG, "No match / silence timeout — restarting")
                        restartListening()
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                        Log.w(TAG, "Recognizer busy — retry in 2s")
                        mainHandler.postDelayed({ if (shouldRestart) initAndStart() }, 2000)
                    }
                    SpeechRecognizer.ERROR_CLIENT -> {
                        Log.w(TAG, "Client error — retry in 1.5s")
                        mainHandler.postDelayed({ if (shouldRestart) initAndStart() }, 1500)
                    }
                    else -> {
                        Log.w(TAG, "Retrying after $name in 1s")
                        mainHandler.postDelayed({ if (shouldRestart) initAndStart() }, 1000)
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {
                Log.d(TAG, "onEvent: $eventType")
            }
        })

        Log.d(TAG, "Calling recognizer.startListening()...")
        recognizer.startListening(buildIntent())
        // Start watchdog in case onReadyForSpeech never fires
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_MS)
    }

    private fun buildIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
    }

    private fun resetWatchdog() {
        mainHandler.removeCallbacks(watchdogRunnable)
        mainHandler.postDelayed(watchdogRunnable, WATCHDOG_MS)
    }

    private fun stopWatchdog() {
        mainHandler.removeCallbacks(watchdogRunnable)
    }

    private fun restartListening() {
        Log.d(TAG, "restartListening() — will re-init in ${RESTART_DELAY_MS}ms")
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
        mainHandler.postDelayed({ if (shouldRestart) initAndStart() }, RESTART_DELAY_MS)
    }

    fun stopListening() {
        Log.d(TAG, "stopListening() called")
        shouldRestart = false
        isListening = false
        mainHandler.removeCallbacksAndMessages(null)
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
        Log.d(TAG, "Speech recognition fully stopped")
    }

    private fun parseCommand(text: String): VoiceCommand {
        Log.d(TAG, "parseCommand(\"$text\")")
        return when {
            text.contains("object detection") || text.contains("start object") || text.contains("detect object") ->
                VoiceCommand.START_OBJECT_DETECTION
            text.contains("emotion") ->
                VoiceCommand.START_EMOTION_MODE
            text.contains("weather") || text.contains("mausam") || text.contains("मौसम") ->
                VoiceCommand.CHECK_WEATHER
            text.contains("hindi") ->
                VoiceCommand.SWITCH_TO_HINDI
            text.contains("english") || text.contains("angrezi") ->
                VoiceCommand.SWITCH_TO_ENGLISH
            text.contains("stop") || text.contains("band karo") || text.contains("ruko") ->
                VoiceCommand.STOP_DETECTION
            else -> {
                Log.w(TAG, "❓ No match for: \"$text\"")
                VoiceCommand.UNKNOWN
            }
        }
    }

    private fun errorName(code: Int) = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "ERROR_LANGUAGE_NOT_SUPPORTED"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "ERROR_LANGUAGE_UNAVAILABLE"
        else -> "UNKNOWN($code)"
    }
}
