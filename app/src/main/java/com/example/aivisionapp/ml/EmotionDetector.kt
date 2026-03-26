package com.example.aivisionapp.ml

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.Interpreter
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

class EmotionDetector(private val context: Context) {

    companion object {
        private const val TAG = "EmotionDetector"
        private const val MODEL_FILE = "emotion_model.tflite"
        private const val LABELS_FILE = "emotion_labels.txt"
        // FER+ model: 48×48 grayscale → 8 classes
        // [neutral, happy, surprise, sad, angry, disgust, fear, contempt]
        private const val INPUT_SIZE = 48
        private const val NUM_BYTES_PER_CHANNEL = 4 // float32
    }

    private var interpreter: Interpreter? = null
    private var labels: List<String> = emptyList()
    var isAvailable = false
        private set

    init {
        try {
            val model = loadModelFile()
            val options = Interpreter.Options().apply { numThreads = 2 }
            interpreter = Interpreter(model, options)
            labels = loadLabels()
            isAvailable = true
            Log.d(TAG, "EmotionDetector initialized with ${labels.size} emotions.")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize EmotionDetector: ${e.message}")
            isAvailable = false
        }
    }

    /**
     * Runs emotion detection. Should only be called when a person was detected.
     * @param bitmap The full camera frame.
     * @return Top-1 emotion label, or null if detection fails.
     */
    fun detect(bitmap: Bitmap): String? {
        val interp = interpreter ?: return null
        val resized = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val inputBuffer = bitmapToGrayscaleByteBuffer(resized)

        val output = Array(1) { FloatArray(labels.size) }
        return try {
            interp.run(inputBuffer, output)
            val scores = output[0]
            val maxIndex = scores.indices.maxByOrNull { scores[it] } ?: return null
            labels.getOrNull(maxIndex)
        } catch (e: Exception) {
            Log.e(TAG, "Emotion detection error: ${e.message}")
            null
        }
    }

    /** Converts result to a natural sentence. */
    fun toSentence(emotion: String?, locale: String = "en"): String {
        if (emotion == null) return if (locale == "hi") "भावना पहचान नहीं हुई" else "Could not detect emotion"
        return if (locale == "hi") emotionSentenceHindi(emotion) else emotionSentenceEnglish(emotion)
    }

    private fun emotionSentenceEnglish(emotion: String) = when (emotion.lowercase()) {
        "happy"    -> "The person appears to be happy"
        "sad"      -> "The person appears to be sad"
        "angry"    -> "The person appears to be angry"
        "surprise" -> "The person appears to be surprised"
        "fear"     -> "The person appears to be scared"
        "disgust"  -> "The person appears to be disgusted"
        "neutral"  -> "The person appears calm and neutral"
        "contempt" -> "The person appears to be contemptuous"
        else       -> "The person appears to be $emotion"
    }

    private fun emotionSentenceHindi(emotion: String) = when (emotion.lowercase()) {
        "happy"    -> "व्यक्ति खुश लग रहा है"
        "sad"      -> "व्यक्ति दुखी लग रहा है"
        "angry"    -> "व्यक्ति गुस्से में लग रहा है"
        "surprise" -> "व्यक्ति हैरान लग रहा है"
        "fear"     -> "व्यक्ति डरा हुआ लग रहा है"
        "disgust"  -> "व्यक्ति नाराज़ लग रहा है"
        "neutral"  -> "व्यक्ति शांत लग रहा है"
        "contempt" -> "व्यक्ति तिरस्कारपूर्ण लग रहा है"
        else       -> "व्यक्ति $emotion लग रहा है"
    }

    /** Convert to grayscale float buffer for FER-style models */
    private fun bitmapToGrayscaleByteBuffer(bitmap: Bitmap): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(
            NUM_BYTES_PER_CHANNEL * INPUT_SIZE * INPUT_SIZE * 1
        ).apply { order(ByteOrder.nativeOrder()) }
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (pixel in pixels) {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val gray = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0f
            buffer.putFloat(gray.toFloat())
        }
        return buffer
    }

    private fun loadModelFile(): MappedByteBuffer {
        val fd = context.assets.openFd(MODEL_FILE)
        val fis = FileInputStream(fd.fileDescriptor)
        return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
    }

    private fun loadLabels(): List<String> {
        return context.assets.open(LABELS_FILE).use { stream ->
            BufferedReader(InputStreamReader(stream)).readLines()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }
    }

    fun close() {
        interpreter?.close()
        interpreter = null
    }
}
