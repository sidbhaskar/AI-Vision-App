package com.example.aivisionapp.ml

import android.graphics.Bitmap
import android.util.Log

/**
 * WeatherDetector — fully offline, rule-based weather classification.
 *
 * Uses the same HSV-colour + brightness analysis algorithm as the Python
 * weather_detector.py. No TFLite model is required.
 *
 * Weather classes: sunny, cloudy, rainy, foggy, partly_cloudy, snowy
 * Approach:
 *   1. Extract per-pixel HSV values from the Bitmap.
 *   2. Compute brightness, contrast, and colour-ratio features.
 *   3. Score each weather class with rule-based thresholds.
 *   4. Apply temporal smoothing: keep a rolling history of the last 7
 *      predictions and return the most common one.
 */
class WeatherDetector {

    companion object {
        private const val TAG = "WeatherDetector"

        // Temporal smoothing window
        private const val HISTORY_SIZE = 7
        private const val MIN_HISTORY  = 4
    }

    // Always available — no model to load
    val isAvailable: Boolean = true

    // Temporal smoothing
    private val weatherHistory = ArrayDeque<String>(HISTORY_SIZE)

    // ------------------------------------------------------------------ //
    //  Weather info (mirrors Python weather_info dict)
    // ------------------------------------------------------------------ //
    private data class WeatherInfo(
        val tempRange     : String,
        val tempEstimate  : String,
        val description   : String
    )

    private val weatherInfo = mapOf(
        "sunny"        to WeatherInfo("warm to hot",    "25–35°C", "Clear and sunny"),
        "cloudy"       to WeatherInfo("mild",           "15–25°C", "Overcast skies"),
        "rainy"        to WeatherInfo("cool",           "10–20°C", "Wet and rainy"),
        "foggy"        to WeatherInfo("cool to cold",   "5–15°C",  "Low visibility"),
        "snowy"        to WeatherInfo("cold",           "below 5°C","Snow present"),
        "partly_cloudy" to WeatherInfo("pleasant",       "20–28°C", "Partly sunny")
    )

    // ------------------------------------------------------------------ //
    //  Public API
    // ------------------------------------------------------------------ //

    /**
     * Classify the weather from a camera frame.
     * Applies temporal smoothing; returns null if not enough history yet.
     */
    fun detect(bitmap: Bitmap): String? {
        val (weather, confidence) = classifyFrame(bitmap)
        Log.d(TAG, "Raw prediction: $weather (conf=${"%.2f".format(confidence)})")

        if (confidence < 0.25f) return smoothedWeather()

        // Add to rolling history
        if (weatherHistory.size >= HISTORY_SIZE) weatherHistory.removeFirst()
        weatherHistory.addLast(weather)

        return smoothedWeather()
    }

    /**
     * One-shot classification (no smoothing) — used by the
     * "Check weather" voice command for immediate feedback.
     */
    fun detectOnce(bitmap: Bitmap): String? {
        val (weather, _) = classifyFrame(bitmap)
        return weather
    }

    /** Build a natural English / Hindi sentence from a weather label. */
    fun toSentence(result: String?, locale: String = "en"): String {
        if (result == null)
            return if (locale == "hi") "मौसम की जानकारी नहीं मिली" else "Could not determine weather"
        return when (locale) {
            "hi" -> sentenceHindi(result)
            else -> sentenceEnglish(result)
        }
    }

    /** Reset the history (e.g. when user says "Reset"). */
    fun reset() {
        weatherHistory.clear()
    }

    fun close() { /* nothing to release */ }

    // ------------------------------------------------------------------ //
    //  Core classification — ported from Python weather_detector.py
    // ------------------------------------------------------------------ //

    private data class Features(
        val brightness   : Float,
        val contrast     : Float,
        val blueRatio    : Float,
        val grayRatio    : Float,
        val whiteRatio   : Float,
        val darkRatio    : Float,
        val avgSaturation: Float,
        val avgValue     : Float
    )

    /** Extract HSV-based features from a Bitmap. */
    private fun extractFeatures(bitmap: Bitmap): Features {
        val w = bitmap.width
        val h = bitmap.height
        val total = w * h

        val pixels = IntArray(total)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        var sumGray    = 0.0
        var sumGraySq  = 0.0
        var blueCount  = 0
        var grayCount  = 0
        var whiteCount = 0
        var darkCount  = 0
        var sumSat     = 0.0
        var sumVal     = 0.0

        for (px in pixels) {
            val r = ((px shr 16) and 0xFF) / 255f
            val g = ((px shr 8)  and 0xFF) / 255f
            val b = ( px         and 0xFF) / 255f

            // Grayscale luminance
            val gray = 0.299f * r + 0.587f * g + 0.114f * b
            sumGray   += gray
            sumGraySq += gray * gray

            // HSV conversion
            val cMax  = maxOf(r, g, b)
            val cMin  = minOf(r, g, b)
            val delta = cMax - cMin

            val saturation = if (cMax > 0f) delta / cMax else 0f
            val value      = cMax

            sumSat += saturation
            sumVal += value

            val satI = (saturation * 255).toInt()
            val valI = (value      * 255).toInt()

            // Hue calculation (0..179 like OpenCV)
            val hue = when {
                delta == 0f -> 0f
                cMax == r   -> 30f * (((g - b) / delta) % 6)
                cMax == g   -> 30f * (((b - r) / delta) + 2)
                else        -> 30f * (((r - g) / delta) + 4)
            }.let { if (it < 0) it + 180f else it }

            // Blue sky: hue 100–130, saturation > 30
            if (hue >= 100 && hue <= 130 && satI > 30) blueCount++

            // Gray: low saturation
            if (satI < 40) grayCount++

            // White / cloud / fog: high value, low saturation
            if (valI > 180 && satI < 50) whiteCount++

            // Dark: low value
            if (valI < 80) darkCount++
        }

        val avgGray  = (sumGray / total).toFloat()
        val variance = (sumGraySq / total - (sumGray / total) * (sumGray / total)).toFloat()
        val contrast = Math.sqrt(variance.toDouble()).toFloat() * 255f

        return Features(
            brightness    = avgGray * 255f,
            contrast      = contrast,
            blueRatio     = blueCount.toFloat()  / total,
            grayRatio     = grayCount.toFloat()  / total,
            whiteRatio    = whiteCount.toFloat() / total,
            darkRatio     = darkCount.toFloat()  / total,
            avgSaturation = (sumSat / total * 255).toFloat(),
            avgValue      = (sumVal / total * 255).toFloat()
        )
    }

    /** Score each weather class using the same rule thresholds as Python. */
    private fun classifyWeather(f: Features): Pair<String, Float> {
        val scores = mutableMapOf<String, Int>()

        // ---- Sunny ----
        var s = 0
        if (f.brightness    > 140) s += 30
        if (f.blueRatio     > 0.25f) s += 35
        if (f.avgSaturation > 40)  s += 20
        if (f.contrast      > 40)  s += 15
        scores["sunny"] = s.coerceAtMost(100)

        // ---- Cloudy ----
        s = 0
        if (f.grayRatio  > 0.45f)         s += 30
        if (f.whiteRatio > 0.30f)          s += 25
        if (f.contrast   < 35)             s += 20
        if (f.brightness in 100f..160f)    s += 25
        scores["cloudy"] = s.coerceAtMost(100)

        // ---- Foggy ----
        s = 0
        if (f.grayRatio  > 0.55f) s += 30
        if (f.whiteRatio > 0.40f) s += 25
        if (f.contrast   < 25)   s += 30
        if (f.avgValue   < 120)   s += 15
        scores["foggy"] = s.coerceAtMost(100)

        // ---- Rainy ----
        s = 0
        if (f.brightness    < 90)    s += 35
        if (f.darkRatio     > 0.30f) s += 30
        if (f.grayRatio     > 0.50f) s += 20
        if (f.avgSaturation < 30)    s += 15
        scores["rainy"] = s.coerceAtMost(100)

        // ---- Partly cloudy ----
        s = 0
        if (f.blueRatio  in 0.15f..0.35f) s += 30
        if (f.grayRatio  in 0.30f..0.50f) s += 25
        if (f.brightness in 110f..150f)    s += 25
        if (f.contrast   in 30f..50f)      s += 20
        scores["partly_cloudy"] = s.coerceAtMost(100)

        // ---- Snowy ----
        s = 0
        if (f.whiteRatio    > 0.50f) s += 40
        if (f.brightness    > 160)   s += 30
        if (f.avgSaturation < 25)    s += 30
        scores["snowy"] = s.coerceAtMost(100)

        val best       = scores.maxByOrNull { it.value }!!
        val confidence = best.value / 100f
        return Pair(best.key, confidence)
    }

    private fun classifyFrame(bitmap: Bitmap): Pair<String, Float> {
        return try {
            // Downscale for speed (analysis does not need full resolution)
            val small = Bitmap.createScaledBitmap(bitmap, 160, 120, false)
            val feats = extractFeatures(small)
            classifyWeather(feats)
        } catch (e: Exception) {
            Log.e(TAG, "Classification error: ${e.message}")
            Pair("cloudy", 0.3f)
        }
    }

    /** Return the most common weather across the rolling history. */
    private fun smoothedWeather(): String? {
        if (weatherHistory.size < MIN_HISTORY) return null
        return weatherHistory.groupBy { it }.maxByOrNull { it.value.size }?.key
    }

    // ------------------------------------------------------------------ //
    //  Natural language sentences (matches Python + existing Hindi strings)
    // ------------------------------------------------------------------ //

    private fun sentenceEnglish(label: String): String {
        val info = weatherInfo[label]
        return if (info != null) {
            "It looks ${info.description.lowercase()}. " +
            "Temperature feels ${info.tempRange}, around ${info.tempEstimate}"
        } else {
            "The environment appears to be $label"
        }
    }

    private fun sentenceHindi(label: String): String = when (label) {
        "sunny"         -> "बाहर धूप वाला दिन लग रहा है, तापमान ${weatherInfo["sunny"]!!.tempEstimate} के आसपास है"
        "cloudy"        -> "आकाश में बादल हैं, तापमान ${weatherInfo["cloudy"]!!.tempEstimate} के आसपास है"
        "rainy"         -> "बाहर बारिश हो रही है, तापमान ${weatherInfo["rainy"]!!.tempEstimate} के आसपास है"
        "foggy"         -> "बाहर कोहरा है, दृश्यता कम हो सकती है"
        "snowy"         -> "बाहर बर्फ गिर रही है, बहुत ठंड है"
        "partly_cloudy" -> "आंशिक रूप से धूप है, मौसम सुहावना है"
        else            -> "वातावरण $label जैसा लग रहा है"
    }
}
