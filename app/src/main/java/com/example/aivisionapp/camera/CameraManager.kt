package com.example.aivisionapp.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Log
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraManager(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val onFrameReady: (Bitmap) -> Unit
) {
    companion object {
        private const val TAG = "CameraManager"
        private const val FRAME_INTERVAL_MS = 1500L // throttle: process one frame every 1.5 seconds
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private var lastFrameTimestamp = 0L
    var previewView: PreviewView? = null

    fun start() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        cameraProviderFuture.addListener({
            try {
                cameraProvider = cameraProviderFuture.get()
                bindCameraUseCases()
            } catch (e: Exception) {
                Log.e(TAG, "Camera provider failed: ${e.message}", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun bindCameraUseCases() {
        val provider = cameraProvider ?: return

        val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

        // Optional preview (for debug UI)
        val previewUseCase = previewView?.let {
            Preview.Builder().build().also { preview ->
                preview.surfaceProvider = it.surfaceProvider
            }
        }

        // Image analysis for ML inference — throttled
        val imageAnalysis = ImageAnalysis.Builder()
            .setTargetRotation(android.view.Surface.ROTATION_0)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()

        imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
            val now = System.currentTimeMillis()
            if (now - lastFrameTimestamp >= FRAME_INTERVAL_MS) {
                lastFrameTimestamp = now
                val bitmap = imageProxy.toBitmap()
                val rotated = rotateBitmap(bitmap, imageProxy.imageInfo.rotationDegrees.toFloat())
                onFrameReady(rotated)
            }
            imageProxy.close()
        }

        try {
            provider.unbindAll()
            val useCases: Array<UseCase> = if (previewUseCase != null) {
                arrayOf(previewUseCase, imageAnalysis)
            } else {
                arrayOf(imageAnalysis)
            }
            provider.bindToLifecycle(lifecycleOwner, cameraSelector, *useCases)
            Log.d(TAG, "Camera bound successfully.")
        } catch (e: Exception) {
            Log.e(TAG, "Camera binding failed: ${e.message}", e)
        }
    }

    private fun rotateBitmap(source: Bitmap, degrees: Float): Bitmap {
        if (degrees == 0f) return source
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun stop() {
        cameraProvider?.unbindAll()
        Log.d(TAG, "Camera stopped.")
    }

    fun release() {
        stop()
        cameraExecutor.shutdown()
    }
}
