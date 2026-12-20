package com.ultron.app

import android.Manifest
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ultron.app.databinding.ActivityVoiceCallBinding

class VoiceCallActivity : AppCompatActivity() {

    private lateinit var binding: ActivityVoiceCallBinding
    private var receiverRegistered = false
    private var muted = false
    private var orbAnimator: ValueAnimator? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            startCallListening()
        } else {
            binding.callStatus.text = "Microphone permission denied"
            binding.callSubtitle.text = "Mic permission is needed for voice mode."
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val received = intent ?: return
            when (received.action) {
                UltronListeningService.ACTION_STATE -> {
                    val listening = received.getBooleanExtra(UltronListeningService.EXTRA_LISTENING, false)
                    muted = received.getBooleanExtra(UltronListeningService.EXTRA_MUTED, false)
                    val heard = received.getStringExtra(UltronListeningService.EXTRA_HEARD)?.trim().orEmpty()
                    val reason = received.getStringExtra(UltronListeningService.EXTRA_REASON)?.trim().orEmpty()

                    binding.labelMute.text = if (muted) "Unmute" else "Mute"
                    binding.callStatus.text = when {
                        muted -> "Muted"
                        heard.isNotEmpty() -> "Heard: ${heard.take(60)}"
                        listening -> "Ultron is listening..."
                        reason.isNotEmpty() -> reason
                        else -> "Ready to listen..."
                    }
                }
                UltronListeningService.ACTION_HEARD -> {
                    val text = received.getStringExtra(UltronListeningService.EXTRA_TEXT)?.trim().orEmpty()
                    if (text.isNotEmpty()) binding.callStatus.text = "Heard: ${text.take(60)}"
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVoiceCallBinding.inflate(layoutInflater)
        setContentView(binding.root)

        UltronTts.init(this)

        binding.btnCallMute.setOnClickListener { toggleMute() }
        binding.btnCallEnd.setOnClickListener { endCall() }
        binding.btnCallMinimize.setOnClickListener { minimizeCall() }

        startOrbAnimation()
        ensurePermissionsAndStart()
    }

    override fun onResume() {
        super.onResume()
        registerStateReceiver()
    }

    override fun onPause() {
        unregisterStateReceiver()
        super.onPause()
    }

    override fun onDestroy() {
        orbAnimator?.cancel()
        orbAnimator = null
        super.onDestroy()
    }

    private fun ensurePermissionsAndStart() {
        val missing = ArrayList<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isEmpty()) {
            startCallListening()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startCallListening() {
        sendServiceAction(UltronListeningService.ACTION_START)
        binding.callStatus.text = "Ultron is listening..."
        binding.callSubtitle.text = "Keeps listening if you leave this screen."
    }

    private fun toggleMute() {
        muted = !muted
        binding.labelMute.text = if (muted) "Unmute" else "Mute"
        binding.callStatus.text = if (muted) "Muted" else "Ultron is listening..."
        sendServiceAction(
            if (muted) UltronListeningService.ACTION_MUTE else UltronListeningService.ACTION_UNMUTE
        )
    }

    private fun minimizeCall() {
        // Notification-only background listening. No floating popup is created.
        sendServiceAction(UltronListeningService.ACTION_START_BACKGROUND)
        binding.callSubtitle.text = "Listening in background. Tap the notification to return."
        moveTaskToBack(true)
    }

    private fun endCall() {
        sendServiceAction(UltronListeningService.ACTION_STOP)
        try {
            stopService(Intent(this, UltronListeningService::class.java))
        } catch (_: Exception) {
        }
        finish()
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, UltronListeningService::class.java).setAction(action)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (_: Exception) {
        }
    }

    private fun registerStateReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(UltronListeningService.ACTION_STATE)
            addAction(UltronListeningService.ACTION_HEARD)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(stateReceiver, filter)
            }
            receiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterStateReceiver() {
        if (!receiverRegistered) return
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
        receiverRegistered = false
    }

    private fun startOrbAnimation() {
        orbAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 950
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { animation ->
                val value = animation.animatedValue as? Float ?: 0f
                binding.callOrbInner.alpha = 0.55f + (0.45f * value)
                binding.callOrbInner.scaleX = 0.94f + (0.14f * value)
                binding.callOrbInner.scaleY = 0.94f + (0.14f * value)
            }
            start()
        }
    }
}
