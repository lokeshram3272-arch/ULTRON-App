package com.ultron.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Switch
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ultron.app.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val history = mutableListOf<Pair<String, String>>()
    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false
    private var listening = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            startListening(UltronListeningService.ACTION_START)
        } else {
            appendLog("System: Microphone permission denied.")
            binding.statusText.text = "Mic permission denied"
            UltronTts.speak("Microphone permission zaroori hai.")
        }
    }

    private val callPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        if (grants[Manifest.permission.RECORD_AUDIO] == true) {
            startActivity(Intent(this, VoiceCallActivity::class.java))
        } else {
            appendLog("System: Mic permission denied; call mode needs microphone.")
            UltronTts.speak("Call mode ke liye microphone permission chahiye.")
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val received = intent ?: return
            when (received.action) {
                UltronListeningService.ACTION_STATE -> {
                    listening = received.getBooleanExtra(UltronListeningService.EXTRA_LISTENING, false)
                    val muted = received.getBooleanExtra(UltronListeningService.EXTRA_MUTED, false)
                    val heard = received.getStringExtra(UltronListeningService.EXTRA_HEARD)?.trim().orEmpty()
                    val reason = received.getStringExtra(UltronListeningService.EXTRA_REASON)?.trim().orEmpty()
                    binding.btnListen.text = if (listening && !muted) "STOP" else "TAP\nTO TALK"
                    binding.statusText.text = when {
                        muted -> "Muted"
                        heard.isNotEmpty() -> "Heard: ${heard.take(60)}"
                        listening -> "Listening... (Hindi / Hinglish / English)"
                        reason.isNotEmpty() -> reason
                        else -> "Ready. Tap to talk."
                    }
                }
                UltronListeningService.ACTION_HEARD -> {
                    val text = received.getStringExtra(UltronListeningService.EXTRA_TEXT)?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        binding.inputCommand.setText(text)
                        appendLog("Heard: $text")
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        UltronTts.init(this)
        setupUi()
        updateAccessibilityBadge()
        appendLog("Ultron ready. Tap the mic, type a command, or open the call orb.")
        appendLog("Safety: banking, payment and password apps are blocked from automation.")
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityBadge()
        registerStateReceiver()
    }

    override fun onPause() {
        unregisterStateReceiver()
        super.onPause()
    }

    private fun setupUi() {
        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnListen.setOnClickListener {
            if (listening) {
                sendServiceAction(UltronListeningService.ACTION_MUTE)
                binding.statusText.text = "Muted"
            } else {
                startListening(UltronListeningService.ACTION_START)
            }
        }
        binding.btnSend.setOnClickListener { submitTypedCommand() }
        binding.inputCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitTypedCommand()
                true
            } else {
                false
            }
        }
        binding.fabOrb.setOnClickListener { openVoiceCall() }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> {
                    binding.statusText.text = if (listening) "Listening..." else "Ready. Tap to talk."
                    true
                }
                R.id.nav_chat -> {
                    binding.inputCommand.requestFocus()
                    true
                }
                R.id.nav_history -> {
                    showHistoryDialog()
                    true
                }
                R.id.nav_settings -> {
                    showSettingsDialog()
                    true
                }
                R.id.nav_call -> {
                    openVoiceCall()
                    true
                }
                else -> false
            }
        }
        binding.bottomNav.selectedItemId = R.id.nav_home
    }

    private fun submitTypedCommand() {
        val text = binding.inputCommand.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        binding.inputCommand.setText("")
        UltronBrain.handle(
            context = this,
            text = text,
            history = history,
            onLog = { line -> appendLog(line) },
            onStatus = { status -> binding.statusText.text = status }
        )
    }

    private fun startListening(action: String) {
        val missing = requiredPermissions()
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        sendServiceAction(action)
        binding.statusText.text = "Listening... (Hindi / Hinglish / English)"
    }

    private fun openVoiceCall() {
        val missing = requiredPermissions()
        if (missing.isNotEmpty()) {
            callPermissionLauncher.launch(missing.toTypedArray())
            return
        }
        startActivity(Intent(this, VoiceCallActivity::class.java))
    }

    private fun requiredPermissions(): List<String> {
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
        return missing
    }

    private fun sendServiceAction(action: String) {
        val intent = Intent(this, UltronListeningService::class.java).setAction(action)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
            appendLog("System: Service start failed: ${e.message?.take(120).orEmpty()}")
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

    private fun showSettingsDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }

        val apiInput = EditText(this).apply {
            setText(Prefs.getApiKey(this@MainActivity))
            hint = "Gemini API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }
        val modeInput = EditText(this).apply {
            setText(Prefs.getMode(this@MainActivity))
            hint = "Mode: normal / serious / friendly"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }
        val voiceSwitch = Switch(this).apply {
            isChecked = Prefs.isFemaleVoice(this@MainActivity)
            text = if (isChecked) "Female voice" else "Male voice"
            setTextColor(Color.WHITE)
            setOnCheckedChangeListener { _, checked ->
                text = if (checked) "Female voice" else "Male voice"
                UltronTts.setFemaleVoice(this@MainActivity, checked)
            }
        }

        container.addView(apiInput)
        container.addView(modeInput)
        container.addView(voiceSwitch)

        AlertDialog.Builder(this)
            .setTitle("Ultron Settings")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setApiKey(this, apiInput.text?.toString().orEmpty())
                Prefs.setMode(this, modeInput.text?.toString().orEmpty())
                UltronTts.setFemaleVoice(this, voiceSwitch.isChecked)
                appendLog("System: settings saved on this device.")
                UltronTts.speak("Settings save ho gayi.")
            }
            .setNeutralButton("Accessibility") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showHistoryDialog() {
        val text = if (history.isEmpty()) {
            "No history yet."
        } else {
            history.takeLast(30).joinToString("\n") { (role, message) ->
                val who = if (role == "user") "You" else "Ultron"
                "$who: ${message.take(180)}"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("History")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear") { _, _ ->
                history.clear()
                appendLog("System: history cleared.")
            }
            .show()
    }

    private fun updateAccessibilityBadge() {
        val on = UltronAccessibilityService.isEnabled()
        binding.accessibilityBadge.text = if (on) "ACCESSIBILITY: ON" else "ACCESSIBILITY: OFF"
        binding.accessibilityBadge.setTextColor(
            ContextCompat.getColor(
                this,
                if (on) R.color.ultron_success else R.color.ultron_text_muted
            )
        )
    }

    private fun appendLog(line: String) {
        if (line.isBlank()) return
        val current = binding.logText.text?.toString().orEmpty()
        val next = (current + "\n" + line).trim().takeLast(4000)
        binding.logText.text = next
        handler.post {
            try {
                binding.logText.scrollTo(0, binding.logText.height)
            } catch (_: Exception) {
            }
        }
    }
}
