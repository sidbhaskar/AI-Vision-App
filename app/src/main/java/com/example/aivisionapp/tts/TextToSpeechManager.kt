package com.example.aivisionapp.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID

class TextToSpeechManager(private val context: Context) {

    companion object {
        private const val TAG = "TTSManager"
    }

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var currentLocale = Locale.US
    private val pendingQueue = mutableListOf<String>()
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private val utteranceCallbacks = mutableMapOf<String, () -> Unit>()

    var isSpeaking = false
        private set

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                applyLocale(currentLocale)
                isReady = true
                Log.d(TAG, "TTS initialized with locale: $currentLocale")
                pendingQueue.forEach { speak(it) }
                pendingQueue.clear()
            } else {
                Log.e(TAG, "TTS initialization failed with status: $status")
            }
        }

        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                isSpeaking = true
                requestAudioFocus()
            }
            override fun onDone(utteranceId: String?) {
                isSpeaking = false
                abandonAudioFocus()
                utteranceId?.let { uid ->
                    utteranceCallbacks.remove(uid)?.invoke()
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                isSpeaking = false
                abandonAudioFocus()
                utteranceId?.let { uid -> utteranceCallbacks.remove(uid) }
            }
        })
    }

    fun speak(text: String, flush: Boolean = false, onDone: (() -> Unit)? = null) {
        if (!isReady) {
            if (flush) pendingQueue.clear()
            pendingQueue.add(text)
            return
        }
        val uid = UUID.randomUUID().toString()
        if (onDone != null) utteranceCallbacks[uid] = onDone
        val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(text, queueMode, null, uid)
        Log.d(TAG, "Speaking [$currentLocale] (flush=$flush): $text")
    }

    fun setLanguage(locale: Locale) {
        currentLocale = locale
        if (isReady) applyLocale(locale)
    }

    fun switchToHindi() = setLanguage(Locale("hi", "IN"))
    fun switchToEnglish() = setLanguage(Locale.US)
    fun isHindi() = currentLocale.language == "hi"

    private fun applyLocale(locale: Locale) {
        val result = tts?.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            Log.w(TAG, "Language not supported: $locale, falling back to EN")
            tts?.setLanguage(Locale.US)
        }
    }

    private fun requestAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .build()
            audioManager.requestAudioFocus(audioFocusRequest!!)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }

    fun stop() {
        tts?.stop()
    }

    fun release() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        isReady = false
    }
}
