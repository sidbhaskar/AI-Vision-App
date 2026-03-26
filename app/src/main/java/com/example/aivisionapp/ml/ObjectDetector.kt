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

data class DetectionResult(val label: String, val confidence: Float)

/**
 * ObjectDetector — YOLOv8n TFLite
 *
 * Model:  yolov8n exported to TFLite (float32)
 *         Generate with:  python export_yolo_tflite.py
 *         Copy result to: app/src/main/assets/object_model.tflite
 *
 * Input:  [1, 320, 320, 3]  — RGB float32, normalised 0..1
 * Output: [1, 84, 2100]
 *           84   = 4 bbox coords (cx, cy, w, h) + 80 COCO class scores
 *           2100 = anchor count for 320×320 input
 */
class ObjectDetector(private val context: Context) {

    companion object {
        private const val TAG                  = "ObjectDetector"
        private const val MODEL_FILE           = "object_model.tflite"
        private const val LABELS_FILE          = "labels.txt"
        private const val INPUT_SIZE           = 320
        private const val CONFIDENCE_THRESHOLD = 0.45f
        private const val IOU_THRESHOLD        = 0.45f
        private const val MAX_DETECTIONS       = 10
        private const val NUM_CLASSES          = 80
        private const val NUM_COORDS           = 4   // cx, cy, w, h
        private const val PIXEL_BYTES          = 4   // float32
    }

    private var interpreter: Interpreter? = null
    private var labels: List<String>      = emptyList()

    var isAvailable = false
        private set

    init {
        try {
            val options = Interpreter.Options().apply { numThreads = 2 }
            interpreter = Interpreter(loadModelFile(), options)
            labels      = loadLabels()
            isAvailable = true
            Log.d(TAG, "ObjectDetector (YOLOv8 TFLite) ready — ${labels.size} labels.")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialise ObjectDetector: ${e.message}")
        }
    }

    // ------------------------------------------------------------------ //
    //  Public API
    // ------------------------------------------------------------------ //

    fun detect(bitmap: Bitmap): List<DetectionResult> {
        val interp = interpreter ?: return emptyList()

        val resized = Bitmap.createScaledBitmap(bitmap, INPUT_SIZE, INPUT_SIZE, true)
        val input   = bitmapToFloatBuffer(resized)

        // YOLOv8 TFLite output: [1, 84, numAnchors]
        val s          = INPUT_SIZE
        val numAnchors = (s / 8) * (s / 8) + (s / 16) * (s / 16) + (s / 32) * (s / 32)
        val output     = Array(1) { Array(NUM_COORDS + NUM_CLASSES) { FloatArray(numAnchors) } }

        return try {
            interp.run(input, output)
            parseAndNms(output[0], numAnchors)
        } catch (e: Exception) {
            Log.e(TAG, "Inference error: ${e.message}")
            emptyList()
        }
    }

    fun toSentence(results: List<DetectionResult>, locale: String = "en"): String {
        if (results.isEmpty())
            return if (locale == "hi") "कुछ नहीं मिला" else "Nothing detected"

        val grouped = results.groupBy { it.label }
        val parts   = grouped.map { (label, list) ->
            if (list.size > 1) "${list.size} ${label}s" else label
        }
        val items = when (parts.size) {
            1    -> parts[0]
            2    -> "${parts[0]} and ${parts[1]}"
            else -> parts.dropLast(1).joinToString(", ") + ", and ${parts.last()}"
        }
        return if (locale == "hi") "मुझे दिख रहा है: $items" else "I can see: $items"
    }

    fun close() {
        interpreter?.close()
        interpreter = null
    }

    // ------------------------------------------------------------------ //
    //  Private helpers
    // ------------------------------------------------------------------ //

    /** Parse YOLOv8 TFLite output and run greedy NMS. */
    private fun parseAndNms(tensor: Array<FloatArray>, numAnchors: Int): List<DetectionResult> {

        // Candidate boxes: [cx, cy, w, h, classIdx, score]
        data class Box(val cx: Float, val cy: Float, val w: Float, val h: Float,
                       val classIdx: Int, val score: Float)

        val candidates = mutableListOf<Box>()

        for (a in 0 until numAnchors) {
            var bestClass = 0
            var bestScore = tensor[NUM_COORDS][a]           // row 4 = class 0
            for (c in 1 until NUM_CLASSES) {
                val s = tensor[NUM_COORDS + c][a]
                if (s > bestScore) { bestScore = s; bestClass = c }
            }
            val prob = sigmoid(bestScore)
            if (prob < CONFIDENCE_THRESHOLD) continue
            candidates.add(
                Box(tensor[0][a], tensor[1][a], tensor[2][a], tensor[3][a], bestClass, prob)
            )
        }

        if (candidates.isEmpty()) return emptyList()

        // Greedy NMS per class
        val kept    = mutableListOf<Box>()
        val byClass = candidates.groupBy { it.classIdx }
        for ((_, boxes) in byClass) {
            val sorted = boxes.sortedByDescending { it.score }.toMutableList()
            while (sorted.isNotEmpty()) {
                val best = sorted.removeAt(0)
                kept.add(best)
                sorted.removeAll { b ->
                    iou(best.cx, best.cy, best.w, best.h,
                        b.cx,   b.cy,   b.w,   b.h) > IOU_THRESHOLD
                }
            }
        }

        return kept
            .sortedByDescending { it.score }
            .take(MAX_DETECTIONS)
            .map { b -> DetectionResult(labels.getOrElse(b.classIdx) { "object" }, b.score) }
    }

    /** IoU of two boxes in cx/cy/w/h format. */
    private fun iou(ax: Float, ay: Float, aw: Float, ah: Float,
                    bx: Float, by: Float, bw: Float, bh: Float): Float {
        val ax1 = ax - aw / 2; val ay1 = ay - ah / 2
        val ax2 = ax + aw / 2; val ay2 = ay + ah / 2
        val bx1 = bx - bw / 2; val by1 = by - bh / 2
        val bx2 = bx + bw / 2; val by2 = by + bh / 2

        val iw = maxOf(0f, minOf(ax2, bx2) - maxOf(ax1, bx1))
        val ih = maxOf(0f, minOf(ay2, by2) - maxOf(ay1, by1))
        val inter = iw * ih
        if (inter == 0f) return 0f
        return inter / ((aw * ah) + (bw * bh) - inter)
    }

    private fun sigmoid(x: Float): Float =
        (1.0 / (1.0 + Math.exp(-x.toDouble()))).toFloat()

    /** Convert bitmap to float32 ByteBuffer normalised to [0, 1]. */
    private fun bitmapToFloatBuffer(bitmap: Bitmap): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(
            PIXEL_BYTES * INPUT_SIZE * INPUT_SIZE * 3
        ).apply { order(ByteOrder.nativeOrder()) }
        val pixels = IntArray(INPUT_SIZE * INPUT_SIZE)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (px in pixels) {
            buf.putFloat(((px shr 16) and 0xFF) / 255.0f)  // R
            buf.putFloat(((px shr 8)  and 0xFF) / 255.0f)  // G
            buf.putFloat( (px         and 0xFF) / 255.0f)  // B
        }
        return buf
    }

    private fun loadModelFile(): MappedByteBuffer {
        val fd  = context.assets.openFd(MODEL_FILE)
        val fis = FileInputStream(fd.fileDescriptor)
        return fis.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
    }

    private fun loadLabels(): List<String> =
        context.assets.open(LABELS_FILE).use { stream ->
            BufferedReader(InputStreamReader(stream)).readLines()
                .map { it.trim() }.filter { it.isNotEmpty() }
        }
}
