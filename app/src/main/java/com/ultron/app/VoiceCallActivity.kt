package com.ultron.app

import android.Manifest
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.animation.LinearInterpolator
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
    private var rotateAnimator: ObjectAnimator? = null
    private var colorAnimator: ValueAnimator? = null
    private var scaleXAnimator: ObjectAnimator? = null
    private var scaleYAnimator: ObjectAnimator? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startListeningService() else {
            statusText.text = "Microphone permission needed"
            subtitleText.text = "Allow mic permission, then tap orb again."
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val i = intent ?: return
            if (i.action != UltronVoiceService.ACTION_STATE) return
            val listening = i.getBooleanExtra(UltronVoiceService.EXTRA_LISTENING, false)
            val isMuted = i.getBooleanExtra(UltronVoiceService.EXTRA_MUTED, false)
            val status = i.getStringExtra(UltronVoiceService.EXTRA_STATUS) ?: ""
            val heard = i.getStringExtra(UltronVoiceService.EXTRA_HEARD) ?: ""
            muted = isMuted
            muteLabel.text = if (muted) "Unmute" else "Mute"
            statusText.text = when {
                heard.isNotBlank() -> "Heard: ${heard.take(60)}"
                status.isNotBlank() -> status
                listening -> "Ultron is listening..."
                else -> "Idle. Tap mute to resume."
            }
            subtitleText.text = "Keeps listening if you leave this screen."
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

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(UltronVoiceService.ACTION_STATE)
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") registerReceiver(stateReceiver, filter)
        } catch (_: Exception) {}
    }

    override fun onStop() {
        try { unregisterReceiver(stateReceiver) } catch (_: Exception) {}
        super.onStop()
    }

    override fun onDestroy() {
        pulseAnimator?.cancel()
        rotateAnimator?.cancel()
        colorAnimator?.cancel()
        scaleXAnimator?.cancel()
        scaleYAnimator?.cancel()
        super.onDestroy()
    }

    private fun ensureMicAndStart() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startListeningService() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startListeningService() {
        val svc = Intent(this, UltronVoiceService::class.java).apply { action = UltronVoiceService.ACTION_START_LISTEN }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
            statusText.text = "Ultron is listening..."
        } catch (e: Exception) {
            statusText.text = "Could not start voice service"
            subtitleText.text = e.message ?: "Service start failed"
        }
    }

    private fun toggleMute() {
        muted = !muted
        muteLabel.text = if (muted) "Unmute" else "Mute"
        val action = if (muted) UltronVoiceService.ACTION_MUTE else UltronVoiceService.ACTION_UNMUTE
        val svc = Intent(this, UltronVoiceService::class.java).apply { this.action = action }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
        } catch (_: Exception) {}
        statusText.text = if (muted) "Muted" else "Ultron is listening..."
    }

    private fun minimizeCall() {
        // Keep foreground service running (notification only). No floating popup window.
        val svc = Intent(this, UltronVoiceService::class.java).apply { action = UltronVoiceService.ACTION_START_LISTEN }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
        } catch (_: Exception) {}
        moveTaskToBack(true)
    }

    private fun endCall() {
        val svc = Intent(this, UltronVoiceService::class.java).apply { action = UltronVoiceService.ACTION_END }
        try { startService(svc) } catch (_: Exception) {}
        try { stopService(Intent(this, UltronVoiceService::class.java)) } catch (_: Exception) {}
        finish()
    }

    private fun startPulse() {
        pulseAnimator = ObjectAnimator.ofFloat(orbInner, "alpha", 0.55f, 1.0f).apply {
            duration = 900
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        // Smooth rotation
        rotateAnimator = ObjectAnimator.ofFloat(orbInner, "rotation", 0f, 360f).apply {
            duration = 7000
            repeatMode = ValueAnimator.RESTART
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        // Gentle scale pulse
        scaleXAnimator = ObjectAnimator.ofFloat(orbInner, "scaleX", 0.92f, 1.06f).apply {
            duration = 1200
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        scaleYAnimator = ObjectAnimator.ofFloat(orbInner, "scaleY", 0.92f, 1.06f).apply {
            duration = 1200
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        // Color-changing glow (purple -> blue -> cyan -> purple)
        val c1 = Color.parseColor("#B06CFF")
        val c2 = Color.parseColor("#5C8DFF")
        val c3 = Color.parseColor("#4DD7FF")
        val c4 = Color.parseColor("#D08CFF")
        colorAnimator = ValueAnimator.ofObject(ArgbEvaluator(), c1, c2, c3, c4, c1).apply {
            duration = 4200
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val color = anim.animatedValue as Int
                val bg = orbInner.background
                if (bg is GradientDrawable) {
                    bg.setColor(color)
                } else {
                    orbInner.setBackgroundColor(color)
                }
                orbInner.background?.alpha = 220
            }
            start()
        }
    }
}
