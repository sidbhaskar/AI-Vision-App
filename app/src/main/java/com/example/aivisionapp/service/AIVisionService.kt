package com.example.aivisionapp.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.*
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.aivisionapp.R
import com.example.aivisionapp.activities.MainActivity
import com.example.aivisionapp.camera.CameraManager
import com.example.aivisionapp.ml.EmotionDetector
import com.example.aivisionapp.ml.ObjectDetector
import com.example.aivisionapp.ml.WeatherDetector
import com.example.aivisionapp.speech.VoiceCommand
import com.example.aivisionapp.tts.TextToSpeechManager
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.*

class AIVisionService : Service() {

    companion object {
        private const val TAG = "AIVisionService"
        const val NOTIFICATION_ID = 101
        const val CHANNEL_ID = "ai_vision_channel"
        const val ACTION_STATUS_UPDATE = "com.example.aivisionapp.STATUS_UPDATE"
        const val EXTRA_STATUS = "status_text"
    }

    enum class DetectionMode { NONE, OBJECT, EMOTION, WEATHER }

    private val serviceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val binder = LocalBinder()

    private lateinit var ttsManager: TextToSpeechManager
    private lateinit var objectDetector: ObjectDetector
    private lateinit var emotionDetector: EmotionDetector
    private lateinit var weatherDetector: WeatherDetector

    // SpeechRecognizerManager is intentionally NOT here.
    // It must live in MainActivity because Android 10+ blocks SpeechRecognizer
    // from binding to the recognition service when created from a Service context.

    var cameraManager: CameraManager? = null
        private set
    var currentMode = DetectionMode.NONE
        private set

    inner class LocalBinder : Binder() {
        fun getService(): AIVisionService = this@AIVisionService
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "AIVisionService created.")
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("AI Vision is active"))
        initComponents()
    }

    private fun initComponents() {
        Log.d(TAG, "initComponents() starting...")
        ttsManager = TextToSpeechManager(applicationContext)
        objectDetector = ObjectDetector(applicationContext)
        emotionDetector = EmotionDetector(applicationContext)
        weatherDetector = WeatherDetector()
        Log.d(TAG, "All detectors initialized")

        // Speak the intro — speech listening is started from MainActivity
        Handler(Looper.getMainLooper()).postDelayed({
            Log.d(TAG, "Speaking intro message via TTS...")
            ttsManager.speak("AI Vision App started. Say a command to begin.")
        }, 1500)
    }

    fun attachCamera(lifecycleOwner: LifecycleOwner) {
        if (cameraManager != null) return
        cameraManager = CameraManager(
            context = applicationContext,
            lifecycleOwner = lifecycleOwner,
            onFrameReady = { bitmap -> processFrame(bitmap) }
        )
        cameraManager!!.start()
        Log.d(TAG, "Camera attached.")
    }

    fun detachCamera() {
        cameraManager?.stop()
        cameraManager = null
        Log.d(TAG, "Camera detached.")
    }

    private var lastSpokenSentence = ""
    private var lastSpeechTime = 0L

    private suspend fun speakIfNotRepeating(sentence: String) = withContext(Dispatchers.Main) {
        val now = System.currentTimeMillis()
        // Throttle exact duplicate sentences to once every 5 seconds
        if (sentence == lastSpokenSentence && (now - lastSpeechTime) < 5000) {
            return@withContext
        }
        lastSpokenSentence = sentence
        lastSpeechTime = now
        ttsManager.speak(sentence)
        broadcastStatus(sentence)
    }

    private fun processFrame(bitmap: Bitmap) {
        if (currentMode == DetectionMode.NONE) return
        
        // CRITICAL FIX: If TTS is currently speaking, do NOT process a new frame.
        // This prevents the infinite queue-buildup of TTS sentences.
        if (ttsManager.isSpeaking) {
            return
        }
        
        Log.d(TAG, "processFrame() — mode=$currentMode")
        serviceScope.launch {
            val locale = if (ttsManager.isHindi()) "hi" else "en"
            when (currentMode) {
                DetectionMode.OBJECT -> {
                    val results = objectDetector.detect(bitmap)
                    val sentence = objectDetector.toSentence(results, locale)
                    speakIfNotRepeating(sentence)
                }
                DetectionMode.EMOTION -> {
                    // ANTI-HALLUCINATION FIX: The emotion model will confidently classify a blank wall
                    // as 'neutral' or 'sad'. We MUST verify a person is present first using ObjectDetector.
                    val objects = objectDetector.detect(bitmap)
                    if (objects.none { it.label.lowercase().contains("person") }) {
                        val noPerson = if (locale == "hi") "कोई व्यक्ति नहीं दिखा" else "No person detected in frame"
                        speakIfNotRepeating(noPerson)
                        return@launch
                    }
                    
                    val emotion = emotionDetector.detect(bitmap)
                    val sentence = emotionDetector.toSentence(emotion, locale)
                    speakIfNotRepeating(sentence)
                }
                DetectionMode.WEATHER -> {
                    val result = weatherDetector.detectOnce(bitmap)
                    val sentence = weatherDetector.toSentence(result, locale)
                    speakIfNotRepeating(sentence)
                    currentMode = DetectionMode.NONE
                }
                DetectionMode.NONE -> Unit
            }
        }
    }

    /** Called from MainActivity when a voice command is recognized. */
    fun handleCommand(command: VoiceCommand) {
        val isHindi = ttsManager.isHindi()
        Log.d(TAG, "========================================")
        Log.d(TAG, "handleCommand() called: $command (isHindi=$isHindi, mode=$currentMode)")
        Log.d(TAG, "========================================")
        
        lastSpokenSentence = "" // reset anti-spam timer on new command
        
        when (command) {
            VoiceCommand.START_OBJECT_DETECTION -> {
                Log.d(TAG, "→ OBJECT detection mode")
                currentMode = DetectionMode.OBJECT
                ttsManager.speak(if (isHindi) "वस्तु पहचान शुरू हो गई" else "Starting object detection", flush = true)
            }
            VoiceCommand.START_EMOTION_MODE -> {
                Log.d(TAG, "→ EMOTION detection mode")
                currentMode = DetectionMode.EMOTION
                ttsManager.speak(if (isHindi) "भावना पहचान शुरू हो गई" else "Starting emotion detection", flush = true)
            }
            VoiceCommand.CHECK_WEATHER -> {
                Log.d(TAG, "→ WEATHER detection mode")
                currentMode = DetectionMode.WEATHER
                ttsManager.speak(if (isHindi) "मौसम देख रहा हूँ" else "Checking weather, please wait", flush = true)
            }
            VoiceCommand.SWITCH_TO_HINDI -> {
                Log.d(TAG, "→ Language: Hindi")
                ttsManager.switchToHindi()
                ttsManager.speak("हिंदी में बदल दिया गया है", flush = true)
                broadcastStatus("Language: Hindi")
            }
            VoiceCommand.SWITCH_TO_ENGLISH -> {
                Log.d(TAG, "→ Language: English")
                ttsManager.switchToEnglish()
                ttsManager.speak("Switched to English", flush = true)
                broadcastStatus("Language: English")
            }
            VoiceCommand.STOP_DETECTION -> {
                Log.d(TAG, "→ Stopping detection")
                currentMode = DetectionMode.NONE
                ttsManager.speak(if (isHindi) "पहचान बंद हो गई" else "Detection stopped", flush = true)
            }
            VoiceCommand.UNKNOWN -> {
                Log.w(TAG, "→ UNKNOWN command")
                ttsManager.speak(if (isHindi) "माफ करें, समझ नहीं आया" else "Sorry, I did not understand", flush = true)
            }
        }
        broadcastStatus("Mode: $currentMode")
    }

    private fun broadcastStatus(status: String) {
        sendBroadcast(Intent(ACTION_STATUS_UPDATE).putExtra(EXTRA_STATUS, status))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AI Vision Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps AI Vision active in background"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("AI Vision")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_vision_notification)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        cameraManager?.release()
        objectDetector.close()
        emotionDetector.close()
        weatherDetector.close()
        ttsManager.release()
        Log.d(TAG, "AIVisionService destroyed.")
    }
}
