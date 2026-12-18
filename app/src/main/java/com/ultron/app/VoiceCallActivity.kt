package com.ultron.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class VoiceCallActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var muteBtn: ImageButton
    private lateinit var endBtn: ImageButton
    private lateinit var minimizeBtn: ImageButton
    private lateinit var muteLabel: TextView
    private lateinit var orbInner: View

    private var muted = false
    private var pulseAnimator: ObjectAnimator? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startBackgroundListening()
        } else {
            statusText.text = "Microphone permission denied"
            subtitleText.text = "Mic permission needed for voice mode."
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                UltronOverlayService.ACTION_LISTEN_STATE -> {
                    val listening = intent.getBooleanExtra("listening", false)
                    val isMuted = intent.getBooleanExtra("muted", false)
                    val paused = intent.getBooleanExtra("paused", false)
                    val heard = intent.getStringExtra("heard") ?: ""
                    muted = isMuted
                    muteLabel.text = if (muted) "Unmute" else "Mute"
                    statusText.text = when {
                        muted -> "Muted"
                        paused -> "Paused"
                        listening -> "Ultron is listening..."
                        heard.isNotBlank() -> "Heard: ${heard.take(60)}"
                        else -> "Ready to listen..."
                    }
                }
                UltronOverlayService.ACTION_SCREEN_READ -> {
                    val text = intent.getStringExtra("text") ?: ""
                    if (text.isNotBlank() && statusText.text.toString().startsWith("Ultron is listening")) {
                        // keep listening status; result is handled by MainActivity
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice_call)

        statusText = findViewById(R.id.callStatus)
        subtitleText = findViewById(R.id.callSubtitle)
        muteBtn = findViewById(R.id.btnCallMute)
        endBtn = findViewById(R.id.btnCallEnd)
        minimizeBtn = findViewById(R.id.btnCallMinimize)
        muteLabel = findViewById(R.id.labelMute)
        orbInner = findViewById(R.id.callOrbInner)

        muteBtn.setOnClickListener { toggleMute() }
        endBtn.setOnClickListener { endCall() }
        minimizeBtn.setOnClickListener { minimizeCall() }

        startPulse()
        ensureMicAndStart()
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter().apply {
            addAction(UltronOverlayService.ACTION_LISTEN_STATE)
            addAction(UltronOverlayService.ACTION_SCREEN_READ)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") registerReceiver(stateReceiver, filter)
        } catch (_: Exception) {}
    }

    override fun onPause() {
        try { unregisterReceiver(stateReceiver) } catch (_: Exception) {}
        super.onPause()
    }

    override fun onDestroy() {
        pulseAnimator?.cancel()
        super.onDestroy()
    }

    private fun ensureMicAndStart() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startBackgroundListening() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startBackgroundListening() {
        val svcIntent = Intent(this, UltronOverlayService::class.java).apply {
            action = UltronOverlayService.ACTION_START_BACKGROUND_LISTEN
            putExtra(UltronOverlayService.EXTRA_SHOW_OVERLAY, false)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svcIntent) else startService(svcIntent)
            statusText.text = "Ultron is listening..."
            subtitleText.text = "Keeps listening if you leave this screen."
        } catch (e: Exception) {
            statusText.text = "Could not start listening"
            subtitleText.text = e.message ?: "Service start failed"
        }
    }

    private fun toggleMute() {
        muted = !muted
        muteLabel.text = if (muted) "Unmute" else "Mute"
        statusText.text = if (muted) "Muted" else "Ultron is listening..."
        val i = Intent(this, UltronOverlayService::class.java).apply {
            action = if (muted) UltronOverlayService.ACTION_MUTE else UltronOverlayService.ACTION_UNMUTE
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        } catch (_: Exception) {}
    }

    private fun minimizeCall() {
        // Keep background listening service running; no floating popup window.
        // Ensure service is in background-listen mode (no overlay).
        val i = Intent(this, UltronOverlayService::class.java).apply {
            action = UltronOverlayService.ACTION_START_BACKGROUND_LISTEN
            putExtra(UltronOverlayService.EXTRA_SHOW_OVERLAY, false)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(i) else startService(i)
        } catch (_: Exception) {}
        moveTaskToBack(true)
    }

    private fun endCall() {
        try { stopService(Intent(this, UltronOverlayService::class.java)) } catch (_: Exception) {}
        finish()
    }

    private fun startPulse() {
        pulseAnimator = ObjectAnimator.ofFloat(orbInner, "alpha", 0.55f, 1.0f).apply {
            duration = 900
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }
}
