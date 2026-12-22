package com.ultron.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var router: CommandRouter
    private lateinit var logText: TextView
    private lateinit var inputBox: EditText
    private lateinit var scrollView: ScrollView
    private lateinit var statusText: TextView
    private lateinit var listenBtn: Button

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val micOk = granted[Manifest.permission.RECORD_AUDIO] == true
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            granted[Manifest.permission.POST_NOTIFICATIONS] == true
        } else true
        if (micOk && notifOk) {
            startVoiceService()
        } else {
            appendLog("Permissions denied. Mic: $micOk, Notification: $notifOk")
            updateStatus()
        }
    }

    private val commandResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != UltronVoiceService.ACTION_COMMAND_RESULT) return
            val cmd = intent.getStringExtra(UltronVoiceService.EXTRA_COMMAND).orEmpty()
            val result = intent.getStringExtra(UltronVoiceService.EXTRA_RESULT).orEmpty()
            appendLog("> [voice] $cmd\nUltron: $result")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        router = CommandRouter(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0F18"))
            setPadding(40, 80, 40, 40)
        }

        val title = TextView(this).apply {
            text = "ULTRON v1.0"
            textSize = 24f
            setTextColor(Color.parseColor("#00E5FF"))
        }

        val subtitle = TextView(this).apply {
            text = "Modular assistant • 12 modules wired"
            textSize = 13f
            setTextColor(Color.parseColor("#9AA7C7"))
            setPadding(0, 8, 0, 20)
        }

        statusText = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#7CFF9B"))
            setPadding(0, 0, 0, 16)
            text = "Status: ready"
        }

        logText = TextView(this).apply {
            text = "Ready. Try: help, all apps, open youtube, torch on, brightness 40"
            textSize = 14f
            setTextColor(Color.WHITE)
            setLineSpacing(6f, 1f)
        }

        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            isFillViewport = true
            addView(logText)
        }

        inputBox = EditText(this).apply {
            hint = "Command likho..."
            setHintTextColor(Color.parseColor("#7E8AA8"))
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#1C1F2E"))
            setPadding(30, 28, 30, 28)
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) { runTextCommand(); true } else false
            }
        }

        val runBtn = Button(this).apply {
            text = "RUN COMMAND"
            setBackgroundColor(Color.parseColor("#00A8E8"))
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 16 }
            setOnClickListener { runTextCommand() }
        }

        listenBtn = Button(this).apply {
            text = "START LISTENING"
            setBackgroundColor(Color.parseColor("#2AD37F"))
            setTextColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 12 }
            setOnClickListener { toggleListening() }
        }

        val permsBtn = Button(this).apply {
            text = "OPEN NOTIFICATION ACCESS"
            setBackgroundColor(Color.parseColor("#2A2F45"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 10 }
            setOnClickListener { openNotificationAccessSettings() }
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(statusText)
        root.addView(scrollView)
        root.addView(inputBox)
        root.addView(runBtn)
        root.addView(listenBtn)
        root.addView(permsBtn)
        setContentView(root)

        updateStatus()
        appendLog("Modules: AppLauncher, DeviceController, MemoryManager, MediaEditor, FreeMediaModels, CallHandler, FileManager, SocialAutomation, UltronVoiceService, CodingAgent, ProjectBuilder, MeetingManager")
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(UltronVoiceService.ACTION_COMMAND_RESULT)
        ContextCompat.registerReceiver(this, commandResultReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        updateStatus()
    }

    override fun onStop() {
        super.onStop()
        try { unregisterReceiver(commandResultReceiver) } catch (_: Exception) {}
    }

    private fun runTextCommand() {
        val cmd = inputBox.text.toString().trim()
        if (cmd.isEmpty()) return
        val response = try {
            router.processCommand(cmd)
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
        appendLog("> $cmd\nUltron: $response")
        inputBox.text.clear()
    }

    private fun toggleListening() {
        if (UltronVoiceService.isRunning) {
            stopVoiceService()
        } else {
            ensureVoicePermissionsAndStart()
        }
    }

    private fun ensureVoicePermissionsAndStart() {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        startVoiceService()
    }

    private fun startVoiceService() {
        val intent = Intent(this, UltronVoiceService::class.java).apply {
            action = UltronVoiceService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        appendLog("Voice service start requested.")
        updateStatus()
        Toast.makeText(this, "Ultron listening start", Toast.LENGTH_SHORT).show()
    }

    private fun stopVoiceService() {
        val intent = Intent(this, UltronVoiceService::class.java).apply {
            action = UltronVoiceService.ACTION_STOP
        }
        startService(intent)
        appendLog("Voice service stop requested.")
        updateStatus()
    }

    private fun openNotificationAccessSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (e: Exception) {
            appendLog("Notification access settings open nahi hua: ${e.message}")
        }
    }

    private fun updateStatus() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val running = UltronVoiceService.isRunning
        statusText.text = "Mic: ${if (mic) "OK" else "NO"} | Notif: ${if (notif) "OK" else "NO"} | Voice: ${if (running) "RUNNING" else "STOPPED"}"
        listenBtn.text = if (running) "STOP LISTENING" else "START LISTENING"
    }

    private fun appendLog(msg: String) {
        logText.append("\n\n$msg")
        scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
    }
}
