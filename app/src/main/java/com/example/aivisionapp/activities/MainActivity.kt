package com.example.aivisionapp.activities

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.aivisionapp.R
import com.example.aivisionapp.service.AIVisionService
import com.example.aivisionapp.speech.SpeechRecognizerManager

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val PERMISSION_REQUEST_CODE = 200

        private val REQUIRED_PERMISSIONS = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }.toTypedArray()
    }

    private var aiVisionService: AIVisionService? = null
    private var isServiceBound = false
    private lateinit var statusText: TextView
    private lateinit var previewView: PreviewView

    // SpeechRecognizerManager lives here — must use Activity context so Android
    // can bind to the recognition service (blocked from Service context on API 29+)
    private var speechManager: SpeechRecognizerManager? = null

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: android.content.ComponentName?, binder: IBinder?) {
            val localBinder = binder as? AIVisionService.LocalBinder
            aiVisionService = localBinder?.getService()
            isServiceBound = true
            aiVisionService?.attachCamera(this@MainActivity)
            aiVisionService?.cameraManager?.previewView = previewView
            Log.d(TAG, "Bound to AIVisionService.")

            // Start speech AFTER binding so commands can be forwarded to the service
            startSpeechIfReady()
        }

        override fun onServiceDisconnected(name: android.content.ComponentName?) {
            aiVisionService = null
            isServiceBound = false
            Log.d(TAG, "Disconnected from AIVisionService.")
        }
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val status = intent?.getStringExtra(AIVisionService.EXTRA_STATUS) ?: return
            statusText.text = status
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.tv_status)
        previewView = findViewById(R.id.preview_view)
        statusText.contentDescription = "Status: Waiting for permissions"

        if (allPermissionsGranted()) {
            launchService()
        } else {
            ActivityCompat.requestPermissions(this, REQUIRED_PERMISSIONS, PERMISSION_REQUEST_CODE)
        }
    }

    private fun startSpeechIfReady() {
        if (speechManager != null) {
            Log.d(TAG, "SpeechManager already exists — not re-creating")
            return
        }
        Log.d(TAG, "Creating SpeechRecognizerManager with Activity context")
        speechManager = SpeechRecognizerManager(
            context = this,   // ← Activity context, NOT applicationContext
            onCommand = { command ->
                Log.d(TAG, ">>> Voice command received in MainActivity: $command")
                // Forward to the service which knows the current detection state
                val svc = aiVisionService
                if (svc != null) {
                    svc.handleCommand(command)
                } else {
                    Log.w(TAG, "Service not bound yet — command $command dropped")
                }
            },
            onPartialResult = { partial ->
                Log.d(TAG, "Partial speech: \"$partial\"")
                runOnUiThread { statusText.text = "Hearing: $partial" }
            }
        )
        // Delay slightly so TTS intro from service finishes first
        Log.d(TAG, "Starting speech listener in 3.5s (after TTS intro)...")
        speechManager?.let { mgr ->
            android.os.Handler(mainLooper).postDelayed({
                Log.d(TAG, "Starting speech listener NOW")
                mgr.startListening()
            }, 3500)
        }
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            statusReceiver,
            IntentFilter(AIVisionService.ACTION_STATUS_UPDATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onResume() {
        super.onResume()
        // Re-start listening when activity comes back to foreground
        speechManager?.startListening()
    }

    override fun onPause() {
        super.onPause()
        // Stop listening when app goes to background to save battery / avoid errors
        speechManager?.stopListening()
    }

    override fun onStop() {
        super.onStop()
        unregisterReceiver(statusReceiver)
        if (isServiceBound) {
            aiVisionService?.detachCamera()
            unbindService(serviceConnection)
            isServiceBound = false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        speechManager?.stopListening()
        speechManager = null
        Log.d(TAG, "MainActivity destroyed — speech manager released")
    }

    override fun onRestart() {
        super.onRestart()
        if (allPermissionsGranted() && !isServiceBound) {
            bindToService()
        }
    }

    private fun launchService() {
        val serviceIntent = Intent(this, AIVisionService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)
        bindToService()
        statusText.text = getString(R.string.status_starting)
    }

    private fun bindToService() {
        val intent = Intent(this, AIVisionService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (allPermissionsGranted()) {
                launchService()
            } else {
                statusText.text = getString(R.string.status_permissions_denied)
                Log.e(TAG, "Required permissions not granted.")
            }
        }
    }

    private fun allPermissionsGranted(): Boolean {
        return REQUIRED_PERMISSIONS.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
    }
}
