package com.ultron.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.ultron.app.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var binding: ActivityMainBinding
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private val history = mutableListOf<Pair<String, String>>() // role, text
    private val uiHandler = Handler(Looper.getMainLooper())

    private data class AppInfo(val label: String, val packageName: String)

    private var installedApps: List<AppInfo> = emptyList()

    private val overlayReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val action = intent.action ?: return
            when (action) {
                UltronOverlayService.ACTION_LISTEN_REQUEST -> ensureMicAndListen()
                UltronOverlayService.ACTION_SCREEN_READ -> {
                    val text = intent.getStringExtra("text") ?: ""
                    if (text.isNotBlank()) {
                        appendLog("Screen: $text")
                        speak(text.take(180))
                    }
                }
                UltronOverlayService.ACTION_OVERLAY_COMMAND -> {
                    val cmd = intent.getStringExtra(UltronOverlayService.EXTRA_COMMAND)?.trim().orEmpty()
                    if (cmd.isNotBlank()) {
                        appendLog("Overlay: $cmd")
                        handleUserCommand(cmd)
                    }
                }
            }
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startListening()
        } else {
            appendLog("System: Microphone permission denied.")
            speak("Microphone permission zaroori hai.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        tts = TextToSpeech(this, this)
        setupUi()
        refreshInstalledApps()
        updateAccessibilityStatus()
        appendLog("Ultron ready. LIA UI + VoxPilot-style agent loop active.")
        appendLog("Safety: banking/payment/password/OTP apps are blocked from automation.")
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityStatus()
        val filter = IntentFilter().apply {
            addAction(UltronOverlayService.ACTION_LISTEN_REQUEST)
            addAction(UltronOverlayService.ACTION_SCREEN_READ)
            addAction(UltronOverlayService.ACTION_OVERLAY_COMMAND)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(overlayReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(overlayReceiver, filter)
            }
        } catch (_: Exception) {
        }
        handleOverlayCommandIntent(intent)
    }

    override fun onPause() {
        try { unregisterReceiver(overlayReceiver) } catch (_: Exception) {}
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOverlayCommandIntent(intent)
    }

    @Volatile private var lastOverlayCommand: String = ""
    @Volatile private var lastOverlayCommandAt: Long = 0L

    private fun handleOverlayCommandIntent(intent: Intent?) {
        val cmd = intent?.getStringExtra(UltronOverlayService.EXTRA_COMMAND)?.trim().orEmpty()
        if (cmd.isNotEmpty()) {
            val now = System.currentTimeMillis()
            if (cmd == lastOverlayCommand && (now - lastOverlayCommandAt) < 3000) return
            lastOverlayCommand = cmd
            lastOverlayCommandAt = now
            intent?.removeExtra(UltronOverlayService.EXTRA_COMMAND)
            appendLog("Overlay: $cmd")
            handleUserCommand(cmd)
        }
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    private fun setupUi() {
        val female = Prefs.isFemaleVoice(this)
        binding.switchVoiceGender.isChecked = female
        updateVoiceLabel()

        binding.switchVoiceGender.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setFemaleVoice(this, isChecked)
            updateVoiceLabel()
            applyTtsVoice()
            speak(if (isChecked) "Female voice active." else "Male voice active.")
        }

        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnReadScreen.setOnClickListener { doReadScreen() }
        binding.btnOverlay.setOnClickListener { toggleOverlay() }
        binding.fabCallOrb.setOnClickListener { openVoiceCallMode() }
        binding.btnListen.setOnClickListener {
            if (isListening) stopListening() else ensureMicAndListen()
        }
        binding.btnSend.setOnClickListener { submitTypedCommand() }
        binding.inputCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { submitTypedCommand(); true } else false
        }

        // Quick action cards
        binding.cardChat.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_chat
            binding.inputCommand.requestFocus()
            speak("Chat mode. Command bolo ya type karo.")
        }
        binding.cardScreen.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_home
            doReadScreen()
        }
        binding.cardTools.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_settings
            showToolsDialog()
        }

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> { binding.statusText.text = "Ready. Tap to talk."; true }
                R.id.nav_chat -> { binding.inputCommand.requestFocus(); true }
                R.id.nav_history -> { showHistoryDialog(); true }
                R.id.nav_settings -> { showSettingsDialog(); true }
                else -> false
            }
        }
        binding.bottomNav.selectedItemId = R.id.nav_home
    }

    private fun updateVoiceLabel() {
        binding.switchVoiceGender.text = if (binding.switchVoiceGender.isChecked) "Female" else "Male"
    }

    private fun showSettingsDialog() {
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(40, 20, 40, 0)
        }
        val apiInput = EditText(this).apply {
            setText(Prefs.getApiKey(this@MainActivity))
            hint = "Gemini API key"
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
        }
        val ttsProviderInput = EditText(this).apply {
            setText(Prefs.getTtsCloudProvider(this@MainActivity))
            hint = "TTS provider (none/openai/elevenlabs/gemini)"
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
        }
        val ttsKeyInput = EditText(this).apply {
            setText(Prefs.getTtsCloudKey(this@MainActivity))
            hint = "Optional cloud TTS API key (future hook)"
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
        }
        container.addView(apiInput)
        container.addView(ttsProviderInput)
        container.addView(ttsKeyInput)
        val currentMode = Prefs.getMode(this)
        AlertDialog.Builder(this)
            .setTitle("Ultron Settings")
            .setMessage("Mode: $currentMode. Keys are saved locally on device.")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setApiKey(this, apiInput.text?.toString().orEmpty())
                Prefs.setTtsCloudProvider(this, ttsProviderInput.text?.toString().orEmpty().ifBlank { "none" })
                Prefs.setTtsCloudKey(this, ttsKeyInput.text?.toString().orEmpty())
                appendLog("System: settings saved locally.")
                speak("Settings save ho gayi.")
                applyTtsVoice()
            }
            .setNeutralButton("Accessibility") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showToolsDialog() {
        val items = arrayOf(
            "WiFi settings", "Bluetooth settings", "Location settings", "Hotspot settings",
            "Airplane settings", "Display settings", "Sound settings", "Accessibility settings",
            "Toggle torch", "Battery status", "Read screen", "Open overlay"
        )
        AlertDialog.Builder(this)
            .setTitle("System Tools")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openSettingsPanel("wifi")
                    1 -> openSettingsPanel("bluetooth")
                    2 -> openSettingsPanel("location")
                    3 -> openSettingsPanel("hotspot")
                    4 -> openSettingsPanel("airplane")
                    5 -> openSettingsPanel("display")
                    6 -> openSettingsPanel("sound")
                    7 -> openSettingsPanel("accessibility")
                    8 -> toggleTorch(true)
                    9 -> { val s = getBatteryStatusText(); appendLog("Ultron: $s"); speak(s) }
                    10 -> doReadScreen()
                    11 -> toggleOverlay()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showHistoryDialog() {
        val text = if (history.isEmpty()) "No history yet." else history.takeLast(30).joinToString("\n") { (role, msg) ->
            val who = if (role == "user") "You" else "Ultron"
            "$who: ${msg.take(180)}"
        }
        AlertDialog.Builder(this)
            .setTitle("History")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear") { _, _ -> history.clear(); appendLog("System: history cleared.") }
            .show()
    }

    private fun openVoiceCallMode() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        startActivity(Intent(this, VoiceCallActivity::class.java))
    }

    private fun toggleOverlay() {
        // Background listening without floating popup window (notification only).
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        try {
            val svcIntent = Intent(this, UltronOverlayService::class.java).apply {
                action = UltronOverlayService.ACTION_START_BACKGROUND_LISTEN
                putExtra(UltronOverlayService.EXTRA_SHOW_OVERLAY, false)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
            appendLog("System: Background listening started (notification only, no floating window).")
            speak("Background listening on hai. App minimize kar sakte ho.")
        } catch (e: Exception) {
            appendLog("System: Background start failed: ${e.message}")
        }
    }

    private fun ensureMicAndListen() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startListening() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            appendLog("System: SpeechRecognizer not available on this device.")
            speak("Speech recognizer available nahi hai.")
            return
        }
        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListening = true
                        binding.statusText.text = "Listening... (Hindi/Marathi/English)"
                        binding.btnListen.text = "STOP"
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        isListening = false
                        binding.btnListen.text = "TAP\nTO TALK"
                    }
                    override fun onError(error: Int) {
                        isListening = false
                        binding.btnListen.text = "TAP\nTO TALK"
                        binding.statusText.text = "Ready. Tap to talk."
                        appendLog("STT: ${speechErrorMessage(error)}")
                    }
                    override fun onResults(results: Bundle?) {
                        isListening = false
                        binding.btnListen.text = "TAP\nTO TALK"
                        binding.statusText.text = "Processing..."
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val text = matches?.firstOrNull()?.trim().orEmpty()
                        if (text.isNotBlank()) {
                            binding.inputCommand.setText(text)
                            handleUserCommand(text)
                        } else {
                            binding.statusText.text = "Kuch suna nahi. Dobara try karo."
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("hi-IN", "mr-IN", "en-IN", "ta-IN", "en-US"))
        }
        try { speechRecognizer?.startListening(intent) } catch (e: Exception) {
            appendLog("STT error: ${e.message}")
            speak("Mic start nahi ho paya.")
        }
    }

    private fun stopListening() {
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        isListening = false
        binding.btnListen.text = "TAP\nTO TALK"
        binding.statusText.text = "Stopped listening."
    }

    private fun speechErrorMessage(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio error"
        SpeechRecognizer.ERROR_CLIENT -> "Client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission missing"
        SpeechRecognizer.ERROR_NETWORK -> "Network error"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "No speech match"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy"
        SpeechRecognizer.ERROR_SERVER -> "Server error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard"
        else -> "Unknown STT error ($code)"
    }

    private fun submitTypedCommand() {
        val text = binding.inputCommand.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        handleUserCommand(text)
    }

    private fun handleUserCommand(text: String) {
        appendLog("You: $text")

        val t = text.lowercase().trim()
        if ((t.contains("voice") || t.contains("awaaz") || t.contains("आवाज")) && t.contains("female")) {
            binding.switchVoiceGender.isChecked = true
            val reply = "Theek hai, female voice on kar di."
            appendLog("Ultron: $reply"); speak(reply); binding.inputCommand.setText(""); return
        }
        if ((t.contains("voice") || t.contains("awaaz") || t.contains("आवाज")) && t.contains("male")) {
            binding.switchVoiceGender.isChecked = false
            val reply = "Theek hai, male voice on kar di."
            appendLog("Ultron: $reply"); speak(reply); binding.inputCommand.setText(""); return
        }

        binding.statusText.text = "Thinking..."
        val apiKey = Prefs.getApiKey(this)
        val historySnapshot = history.toList()
        thread {
            val action = try {
                val local = localIntent(text)
                if (local != null) {
                    local
                } else {
                    val logCallback: (String) -> Unit = { line -> runOnUiThread { appendLog(line) } }
                    val memCtx = "mode=" + Prefs.getMode(this@MainActivity) +
                        ". memory=" + Prefs.getMemory(this@MainActivity).take(600)
                    GeminiClient.ask(
                        apiKey = apiKey,
                        userText = text,
                        history = historySnapshot,
                        onLog = logCallback,
                        memoryContext = memCtx
                    )
                }
            } catch (e: Exception) {
                UltronAction(intent = "chat", reply = "Error aaya: ${e.message?.take(120)}")
            }
            runOnUiThread { executeAction(action, text) }
        }
    }

    private fun executeAction(action: UltronAction, originalText: String) {
        val replyText = when (action.intent.lowercase()) {
            "open_app" -> openAnyApp(action.app.ifBlank { originalText })
            "youtube_search" -> {
                val q = action.query.ifBlank { originalText }
                val t = originalText.lowercase(Locale.getDefault())
                val wantsPlay = t.contains("play") || t.contains("bajao") || t.contains("chalao") || t.contains("first video") || t.contains("pehla video")
                if (wantsPlay) openYouTubeAndPlay(q) else openYouTubeSearch(q)
            }
            "spotify_search" -> openSpotifySearch(action.query.ifBlank { originalText })
            "whatsapp_msg" -> openWhatsApp(action.phone, action.message)
            "playstore_search" -> openPlayStoreSearch(action.query.ifBlank { originalText })
            "playstore_install" -> openPlayStoreInstall(action.query.ifBlank { originalText })
            "web_research" -> webResearch(action.query.ifBlank { originalText })
            "torch" -> toggleTorch(action.on ?: originalText.contains("on", true) || originalText.contains("chalu", true))
            "volume" -> handleVolume(action)
            "lock_screen" -> doAccessibilityAction("lock")
            "back" -> doAccessibilityAction("back")
            "home" -> doAccessibilityAction("home")
            "recents" -> doAccessibilityAction("recents")
            "read_screen" -> doReadScreen()
            "type_text" -> doTypeTextValue(action.message.ifBlank { extractTypeText(originalText) })
            "tap_node" -> doTapNode(action.query.ifBlank { originalText })
            "tap" -> doTap(action.x, action.y, action.query)
            "scroll" -> doScroll(action.direction.ifBlank { "down" })
            "remember" -> rememberValue(action.memoryValue, originalText)
            "set_mode" -> setModeFromAction(action.mode, originalText)
            "quick_settings" -> openSettingsPanel(action.settingsPanel)
            "battery" -> getBatteryStatusText()
            "multi_step" -> { runMultiStep(action.steps, originalText); "Multi-step agent loop shuru." }
            "chat" -> action.reply.ifBlank { "Haan, main sun raha hoon." }
            else -> action.reply.ifBlank { "Command samajh nahi aaya." }
        }

        val finalReply = if (replyText.isNotBlank()) replyText else (action.reply.ifBlank { "Done." })
        binding.statusText.text = "Ready"
        appendLog("Ultron: $finalReply")
        history.add("user" to originalText)
        history.add("model" to finalReply)
        if (history.size > 40) {
            val keep = history.takeLast(40)
            history.clear(); history.addAll(keep)
        }
        speak(finalReply)
        binding.inputCommand.setText("")
    }

    // ---------- Local quick intents (works even without Gemini) ----------
    private fun localIntent(text: String): UltronAction? {
        val t = text.lowercase().trim()
        if (t.isBlank()) return null

        // Explicit multi-step agent commands (full flow)
        if (t.contains("spotify") && (t.contains("play") || t.contains("bajao") || t.contains("chalao") || t.contains("song") || t.contains("gaana"))) {
            return UltronAction(intent = "multi_step", query = text, reply = "Spotify par play kar raha hoon.")
        }
        if (t.contains("youtube") && (t.contains("search") || t.contains("play") || t.contains("bajao") || t.contains("chalao") || t.contains("dikhao") || t.contains("video"))) {
            // If user asked to play/chalao/bajao -> full agent loop (search + tap first video)
            // If only search -> direct YouTube search intent
            val wantsPlay = t.contains("play") || t.contains("bajao") || t.contains("chalao") || t.contains("first video") || t.contains("pehla video")
            if (wantsPlay) {
                return UltronAction(intent = "multi_step", query = text, reply = "YouTube par search karke play kar raha hoon.")
            }
            val q = extractYoutubeQuery(text)
            if (q.isNotBlank()) return UltronAction(intent = "youtube_search", query = q, reply = "YouTube par '$q' search kar raha hoon.")
            return UltronAction(intent = "open_app", app = "YouTube", reply = "YouTube khol raha hoon.")
        }
        if (t.startsWith("agent ") || t.startsWith("loop ")) {
            return UltronAction(intent = "multi_step", query = text.removePrefix("agent ").removePrefix("loop ").trim(), reply = "Agent loop start.")
        }

        if (t.startsWith("remember ") || t.startsWith("yaad rakho ") || t.contains("yaad rakh")) {
            val value = text.replace(Regex("^(remember|yaad rakho)\\s+", RegexOption.IGNORE_CASE), "").trim()
            return UltronAction(intent = "remember", memoryValue = value.ifEmpty { text }, reply = "Yaad rakh liya.")
        }
        if (t.contains("serious mode") || (t.contains("serious") && t.contains("mode"))) {
            return UltronAction(intent = "set_mode", mode = "serious", reply = "Serious mode on.")
        }
        if (t.contains("friendly mode") || (t.contains("friendly") && t.contains("mode")) || t.contains("dost mode")) {
            return UltronAction(intent = "set_mode", mode = "friendly", reply = "Friendly mode on.")
        }
        if (t.contains("normal mode")) {
            return UltronAction(intent = "set_mode", mode = "normal", reply = "Normal mode on.")
        }
        if (t.contains("wifi") && (t.contains("setting") || t.contains("kholo") || t.contains("open"))) {
            return UltronAction(intent = "quick_settings", settingsPanel = "wifi", reply = "WiFi settings open kar raha hoon.")
        }
        if (t.contains("bluetooth") && (t.contains("setting") || t.contains("kholo") || t.contains("open"))) {
            return UltronAction(intent = "quick_settings", settingsPanel = "bluetooth", reply = "Bluetooth settings open kar raha hoon.")
        }
        if ((t.contains("location") || t.contains("gps")) && (t.contains("setting") || t.contains("kholo") || t.contains("open"))) {
            return UltronAction(intent = "quick_settings", settingsPanel = "location", reply = "Location settings open kar raha hoon.")
        }
        if (t.contains("hotspot") && (t.contains("setting") || t.contains("kholo") || t.contains("open"))) {
            return UltronAction(intent = "quick_settings", settingsPanel = "hotspot", reply = "Hotspot settings open kar raha hoon.")
        }
        if (t.contains("airplane")) {
            return UltronAction(intent = "quick_settings", settingsPanel = "airplane", reply = "Airplane settings open kar raha hoon.")
        }
        if (t.contains("accessibility") && (t.contains("setting") || t.contains("kholo") || t.contains("open"))) {
            return UltronAction(intent = "quick_settings", settingsPanel = "accessibility", reply = "Accessibility settings open kar raha hoon.")
        }

        if (t.contains("read screen") || t.contains("screen read") || t.contains("kya dikh raha") || t.contains("screen par kya")) {
            return UltronAction(intent = "read_screen", reply = "Screen read kar raha hoon.")
        }
        if (t.contains("first video") || t.contains("pehla video") || t.contains("first reel") || t.contains("pehla reel")) {
            return UltronAction(intent = "tap_node", query = "first video", reply = "Pehla video play kar raha hoon.")
        }
        if (t.startsWith("type ") || t.startsWith("likho ")) {
            val value = text.replace(Regex("^(type|likho)\\s+", RegexOption.IGNORE_CASE), "").trim()
            if (value.isNotEmpty()) return UltronAction(intent = "type_text", message = value, reply = "Text type kar raha hoon.")
        }
        if (t == "back" || t == "peeche" || t == "wapas" || t.contains("go back")) return UltronAction(intent = "back", reply = "Back ja raha hoon.")
        if (t == "home" || t == "home karo" || t == "home jao" || t == "go home" ||
            t.contains("home screen") || t.contains("home screen par jao") || t.contains("home screen pe jao") ||
            t.contains("ghar jao") || t.contains("ghar screen") || t.contains("main screen") ||
            t.contains("होम स्क्रीन") || t.contains("होम पर जाओ") || t.contains("होम जाओ")) {
            return UltronAction(intent = "home", reply = "Home screen par ja raha hoon.")
        }
        if (t == "recents" || t == "recent apps") return UltronAction(intent = "recents", reply = "Recent apps khol raha hoon.")
        if (t.contains("niche scroll") || t.contains("neeche scroll") || t == "scroll down" || t == "niche") return UltronAction(intent = "scroll", direction = "down", reply = "Neeche scroll kar raha hoon.")
        if (t.contains("upar scroll") || t == "scroll up" || t == "upar") return UltronAction(intent = "scroll", direction = "up", reply = "Upar scroll kar raha hoon.")

        if (t.contains("torch") || t.contains("flash")) {
            val on = t.contains("on") || t.contains("chalu") || t.contains("jala")
            return UltronAction(intent = "torch", on = on, reply = if (on) "Torch on kar raha hoon." else "Torch off kar raha hoon.")
        }
        if (t.contains("volume")) {
            return when {
                t.contains("up") || t.contains("badha") || t.contains("zyada") -> UltronAction(intent = "volume", volumeAction = "up", reply = "Volume badha raha hoon.")
                t.contains("down") || t.contains("kam") || t.contains("ghata") -> UltronAction(intent = "volume", volumeAction = "down", reply = "Volume kam kar raha hoon.")
                t.contains("mute") || t.contains("silent") -> UltronAction(intent = "volume", volumeAction = "set", volumeLevel = 0, reply = "Mute kar raha hoon.")
                t.contains("max") || t.contains("full") -> UltronAction(intent = "volume", volumeAction = "set", volumeLevel = 15, reply = "Volume full kar raha hoon.")
                else -> UltronAction(intent = "volume", volumeAction = "get")
            }
        }
        if (t.contains("battery") || t.contains("charge")) return UltronAction(intent = "chat", reply = getBatteryStatusText())
        if (t.contains("lock screen") || t.contains("phone lock") || t == "lock") return UltronAction(intent = "lock_screen", reply = "Screen lock kar raha hoon.")
        if (t.startsWith("scroll ")) {
            val dir = when { t.contains("up") -> "up"; t.contains("left") -> "left"; t.contains("right") -> "right"; else -> "down" }
            return UltronAction(intent = "scroll", direction = dir, reply = "Scroll $dir kar raha hoon.")
        }
        Regex("(?:open|kholo|launch|chalao)\\s+(.+)").find(t)?.let {
            val app = it.groupValues[1].trim()
            if (app.isNotBlank()) return UltronAction(intent = "open_app", app = app, reply = "$app khol raha hoon.")
        }
        Regex("youtube\\s+(?:pe|par)?\\s*(?:search|play|chalao)?\\s*(.+)").find(t)?.let {
            val q = it.groupValues[1].trim(); if (q.isNotBlank()) return UltronAction(intent = "youtube_search", query = q)
        }
        Regex("spotify\\s+(?:pe|par)?\\s*(?:search|play|chalao)?\\s*(.+)").find(t)?.let {
            val q = it.groupValues[1].trim(); if (q.isNotBlank()) return UltronAction(intent = "spotify_search", query = q)
        }
        if (t.contains("play store") || t.contains("playstore")) {
            val q = t.replace(Regex(".*(play\\s*store|playstore)\\s*(pe|par|se|me|mein)?\\s*(search|khojo|dhundo)?"), "").replace(Regex("(install|download|karo|kar do)$"), "").trim()
            if (t.contains("install") || t.contains("download")) return UltronAction(intent = "playstore_install", query = q.ifBlank { text }, reply = "Play Store install flow chalu kar raha hoon.")
            return UltronAction(intent = "playstore_search", query = q.ifBlank { text }, reply = "Play Store search kar raha hoon.")
        }
        if (t.contains("research") || t.contains("news") || t.contains("khabar") || t.contains("aaj ki") || t.contains("internet par")) {
            return UltronAction(intent = "web_research", query = text)
        }
        if (t.contains("whatsapp")) {
            val phone = Regex("(\\+?\\d[\\d\\s-]{8,}\\d)").find(text)?.groupValues?.get(1).orEmpty()
            val msg = Regex("(?:message|msg)\\s*[:\\-]\\s*(.+)$", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.trim().orEmpty()
            return UltronAction(intent = "whatsapp_msg", phone = phone, message = msg)
        }
        return null
    }

    // ---------- Actions ----------
    private fun refreshInstalledApps() {
        thread {
            val pm = packageManager
            val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(intent, 0)
            val apps = resolved.mapNotNull { ri ->
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                val pkg = ri.activityInfo?.packageName?.trim().orEmpty()
                if (label.isBlank() || pkg.isBlank()) null else AppInfo(label, pkg)
            }.distinctBy { it.packageName }.sortedBy { it.label.lowercase(Locale.getDefault()) }
            installedApps = apps
            runOnUiThread { appendLog("System: ${apps.size} installed apps indexed.") }
        }
    }

    private fun normalize(s: String): String {
        return s.lowercase(Locale.getDefault())
            .replace(Regex("[^a-z0-9\\u0900-\\u097F\\u0B80-\\u0BFF ]"), " ")
            .replace(Regex("\\s+"), " ").trim()
    }

    private fun fuzzyScore(query: String, candidate: String): Int {
        val q = normalize(query)
        val c = normalize(candidate)
        if (q.isBlank() || c.isBlank()) return 0
        if (q == c) return 100
        if (c.contains(q) || q.contains(c)) return 92
        val qTokens = q.split(" ").filter { it.length > 1 }.toSet()
        val cTokens = c.split(" ").filter { it.length > 1 }.toSet()
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0
        val inter = qTokens.intersect(cTokens).size
        val union = qTokens.union(cTokens).size
        val jaccard = if (union == 0) 0 else (inter * 100 / union)
        val prefix = if (c.startsWith(q) || q.startsWith(c)) 15 else 0
        return min(99, jaccard + prefix)
    }

    private fun findApp(requested: String): AppInfo? {
        val q = requested.replace(Regex("^(open|kholo|launch|chalao)\\s+", RegexOption.IGNORE_CASE), "").trim()
        if (q.isBlank()) return null
        val aliases = mapOf(
            "yt" to "youtube", "you tube" to "youtube", "insta" to "instagram", "ig" to "instagram",
            "wp" to "whatsapp", "wa" to "whatsapp", "tg" to "telegram", "playstore" to "play store",
            "gpay" to "google pay", "maps" to "google maps"
        )
        val qNorm = aliases[normalize(q)] ?: normalize(q)
        if (installedApps.isEmpty()) refreshInstalledApps()
        var best: AppInfo? = null
        var bestScore = -1
        for (app in installedApps) {
            val score = max(fuzzyScore(qNorm, app.label), fuzzyScore(qNorm, app.packageName.substringAfterLast('.')))
            if (score > bestScore) { bestScore = score; best = app }
        }
        if (best == null || bestScore < 45) {
            val pkgMatch = installedApps.firstOrNull { it.packageName.lowercase(Locale.getDefault()).contains(qNorm.replace(" ", "")) }
            if (pkgMatch != null) { best = pkgMatch; bestScore = 80 }
        }
        return if (best != null && bestScore >= 40) best else null
    }

    private fun openAnyApp(requested: String): String {
        val q = requested.replace(Regex("^(open|kholo|launch|chalao)\\s+", RegexOption.IGNORE_CASE), "").trim()
        if (q.isBlank()) return "Kaunsa app kholna hai?"
        val chosen = findApp(q) ?: return "Mujhe '$q' app nahi mila. Installed apps list refresh karke try karo."
        val launch = packageManager.getLaunchIntentForPackage(chosen.packageName) ?: return "${chosen.label} launch intent nahi mila."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return "${chosen.label} khol raha hoon."
    }

    private fun extractYoutubeQuery(text: String): String {
        val t = text.trim()
        val patterns = listOf(
            Regex("""(?i)(?:youtube\s+(?:pe|par|me|mein)?\s*)(.+?)(?:\s+(?:search|karo|kar do|dikhao|play|chalao|bajao|chala do|baja do))?$"""),
            Regex("""(?i)(?:search|play|chalao|bajao)\s+(.+?)\s+(?:on\s+youtube|youtube\s+par)$""")
        )
        for (p in patterns) {
            val m = p.find(t)
            if (m != null) {
                val q = m.groupValues[1]
                    .replace(Regex("(?i)\\b(search|karo|kar do|dikhao|play|chalao|bajao|chala do|baja do|video|song|gaana)\\b"), " ")
                    .replace(Regex("\\s+"), " ").trim()
                if (q.isNotBlank() && !q.equals("youtube", true)) return q
            }
        }
        return t.replace(Regex("(?i)youtube|search|karo|kar do|dikhao|play|chalao|bajao|pe|par|video"), " ")
            .replace(Regex("\\s+"), " ").trim()
    }

    private fun openYouTubeSearch(query: String): String {
        val q = extractYoutubeQuery(query).ifBlank { query.trim() }
        if (q.isBlank()) return "YouTube par kya search karna hai?"
        val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            "YouTube par '$q' search kar raha hoon."
        } catch (_: Exception) {
            try {
                val web = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(web)
                "YouTube browser me '$q' search kar raha hoon."
            } catch (e: Exception) {
                "YouTube open nahi ho paya: ${e.message}"
            }
        }
    }

    private fun openYouTubeAndPlay(query: String): String {
        val q = extractYoutubeQuery(query).ifBlank { query.trim() }
        if (q.isBlank()) return "YouTube par kya chalana hai?"
        val openMsg = openYouTubeSearch(q)
        appendLog("System: $openMsg")
        val svc = UltronAccessibilityService.instance ?: return "$openMsg (Accessibility ON karo to main first video auto-play kar dunga.)"
        thread {
            // wait for results to render, then tap first video via accessibility
            sleepQuiet(2200)
            var tapped = svc.clickNodeByText("first video", 0)
            if (!tapped) {
                // common YouTube UI fallbacks
                tapped = svc.clickNodeByText(q, 0)
            }
            if (!tapped) {
                // try finding a playable result by scanning elements and tapping first likely video card
                val elements = svc.snapshotElementsList(40)
                val candidate = elements.firstOrNull { e ->
                    e.clickable && e.centerY > 250 && e.label.isNotBlank() &&
                        !e.label.equals("search", true) && !e.label.equals("home", true) &&
                        !e.label.equals("shorts", true) && !e.label.equals("subscriptions", true)
                }
                if (candidate != null) {
                    val res = svc.tapNormalized(candidate.centerX, candidate.centerY)
                    tapped = res.ok
                }
            }
            runOnUiThread {
                val msg = if (tapped) "'$q' ka first video play kar raha hoon." else "Search results khul gaye, but first video auto-tap nahi hua. Screen par tap karo."
                appendLog("Ultron: $msg")
                speak(msg)
            }
        }
        return "$openMsg First video dhundh raha hoon."
    }

    private fun openSpotifySearch(query: String): String {
        val q = query.trim().ifBlank { return "Spotify par kya play karna hai?" }
        val uri = Uri.parse("spotify:search:" + Uri.encode(q))
        val intent = Intent(Intent.ACTION_VIEW, uri)
        return try { startActivity(intent); "Spotify par '$q' search kar raha hoon." } catch (_: Exception) {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/" + Uri.encode(q)))
            return try { startActivity(web); "Spotify web me khol raha hoon." } catch (e: Exception) { "Spotify open nahi ho paya: ${e.message}" }
        }
    }

    private fun openWhatsApp(phone: String, message: String): String {
        val clean = phone.filter { it.isDigit() || it == '+' }.replace("+", "")
        return try {
            val uri = if (clean.isNotBlank()) {
                Uri.parse("https://api.whatsapp.com/send?phone=$clean&text=" + Uri.encode(message))
            } else {
                packageManager.getLaunchIntentForPackage("com.whatsapp")?.let { startActivity(it); return "WhatsApp khol raha hoon." }
                Uri.parse("https://api.whatsapp.com/send?text=" + Uri.encode(message))
            }
            val intent = Intent(Intent.ACTION_VIEW, uri)
            intent.setPackage("com.whatsapp")
            startActivity(intent)
            if (clean.isNotBlank()) "WhatsApp chat khol raha hoon." else "WhatsApp khol raha hoon."
        } catch (e: Exception) { "WhatsApp open nahi ho paya: ${e.message}" }
    }

    private fun openPlayStoreSearch(query: String): String {
        val q = query.trim().ifBlank { return "Play Store par kya search karna hai?" }
        val uri = Uri.parse("market://search?q=" + Uri.encode(q) + "&c=apps")
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending")
        return try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Play Store me '$q' search kar raha hoon." } catch (_: Exception) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=" + Uri.encode(q) + "&c=apps"))); "Play Store web me khol raha hoon." }
            catch (e: Exception) { "Play Store open nahi ho paya: ${e.message}" }
        }
    }

    private fun openPlayStoreInstall(query: String): String {
        val q = query.trim().ifBlank { return "Kaunsa app install karna hai?" }
        val searchMsg = openPlayStoreSearch(q)
        appendLog("System: $searchMsg")
        val svc = UltronAccessibilityService.instance
        if (svc == null) return "$searchMsg Install button dabane ke liye Accessibility ON karo."
        // Best-effort install tap (VoxPilot-style step)
        thread {
            sleepQuiet(1800)
            val ok = svc.clickNodeByText("Install", 0) || svc.clickNodeByText("इंस्टॉल करें", 0)
            runOnUiThread {
                if (ok) { appendLog("Ultron: Install button tap kar diya."); speak("Install button daba diya.") }
                else { appendLog("Ultron: Install button nahi mila. Screen par manually confirm kar lo."); speak("Install button nahi mila. Confirm kar lo.") }
            }
        }
        return "$searchMsg Install button dhoondh raha hoon."
    }

    private fun webResearch(query: String): String {
        val q = query.trim().ifBlank { return "Kya research karna hai?" }
        val uri = Uri.parse("https://duckduckgo.com/?q=" + Uri.encode(q))
        return try { startActivity(Intent(Intent.ACTION_VIEW, uri)); "Web research ke liye results khol raha hoon: $q" }
        catch (e: Exception) { "Browser open nahi ho paya: ${e.message}" }
    }

    // ---------- Accessibility / screen control ----------
    private fun ensureAccessibility(): UltronAccessibilityService? {
        val svc = UltronAccessibilityService.instance
        if (svc == null) {
            appendLog("System: Accessibility OFF. Settings > Accessibility > Ultron Android Automation ON karo.")
            speak("Accessibility service on karo.")
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        return svc
    }

    private fun doAccessibilityAction(name: String): String {
        val svc = ensureAccessibility() ?: return "Accessibility service on nahi hai."
        val result = when (name) {
            "back" -> svc.performAndSnapshot("back") { svc.doBack() }
            "home" -> svc.performAndSnapshot("home") { svc.doHome() }
            "recents" -> svc.performAndSnapshot("recents") { svc.doRecents() }
            "lock" -> svc.performAndSnapshot("lock") { svc.doLockScreen() }
            "notifications" -> svc.performAndSnapshot("notifications") { svc.doNotifications() }
            "screenshot" -> svc.performAndSnapshot("screenshot") { svc.doScreenshot() }
            else -> UltronAccessibilityService.ActionResult(false, "Unknown action: $name")
        }
        appendLog(result.snapshot)
        return result.message
    }

    private fun doScroll(direction: String): String {
        val svc = ensureAccessibility() ?: return "Accessibility service on nahi hai."
        val r = svc.performAndSnapshot("scroll:$direction") { svc.doScroll(direction) }
        appendLog(r.snapshot)
        return r.message
    }

    private fun doTap(x: Int?, y: Int?, label: String): String {
        val svc = ensureAccessibility() ?: return "Accessibility service on nahi hai."
        if (x == null || y == null) return "Tap ke liye x,y chahiye."
        // If coords look like normalized 0-1000 (and caller likely meant grid), support via heuristic: values <=1000 and no huge pixels context is ambiguous.
        // We treat as pixels unless explicitly normalized by agent loop.
        val r = svc.performAndSnapshot("tap:$x,$y") { svc.doTapOrClick(x, y, label) }
        appendLog(r.snapshot)
        return r.message
    }

    private fun doTapNode(query: String): String {
        val svc = ensureAccessibility() ?: return "Accessibility service on nahi hai."
        val ok = svc.clickNodeByText(query, 0)
        val snap = svc.snapshotElements()
        appendLog(snap)
        return if (ok) "'$query' par tap kar diya." else "'$query' screen par nahi mila."
    }

    private fun doTypeTextValue(text: String): String {
        val svc = ensureAccessibility() ?: return "Accessibility service on nahi hai."
        val ok = svc.doTypeText(text)
        val snap = svc.snapshotElements()
        appendLog(snap)
        return if (ok) "Text type kar diya." else "Focused input field nahi mila."
    }

    private fun doReadScreen(): String {
        val svc = UltronAccessibilityService.instance
        val dump = svc?.snapshotElements(40) ?: "Accessibility service OFF. Enable Ultron Android Automation."
        binding.logText.text = dump
        appendLog(dump)
        speak(if (svc == null) "Accessibility service on nahi hai." else "Screen elements read kar liye.")
        return if (svc == null) "Accessibility service on nahi hai." else "Screen read ho gaya."
    }

    private fun extractTypeText(original: String): String {
        return original.replace(Regex("^(type|likho)\\s+", RegexOption.IGNORE_CASE), "").trim()
    }

    // ---------- VoxPilot-style step-by-step agent loop ----------
    private fun runMultiStep(stepsJson: String, originalText: String) {
        thread {
            val steps = parseSteps(stepsJson, originalText)
            if (steps.isEmpty()) {
                runOnUiThread { appendLog("Agent: no steps to run."); speak("Koi step samajh nahi aaya.") }
                return@thread
            }
            runOnUiThread { appendLog("Agent: ${steps.size} steps planned.") }
            for ((i, step) in steps.withIndex()) {
                val idx = i + 1
                val intent = step.optString("intent", "chat").lowercase(Locale.getDefault())
                runOnUiThread { binding.statusText.text = "Agent step $idx/${steps.size}: $intent"; appendLog("Agent[$idx]: $intent ${step.optString("app")}${step.optString("query")}${step.optString("text")}") }
                val ok = executeAgentStep(step, originalText)
                // After every UI action, report compact element list (VoxPilot-style feedback)
                val svc = UltronAccessibilityService.instance
                if (svc != null && intent in setOf("open_app","youtube_search","spotify_search","playstore_search","playstore_install","tap","tap_node","tap_xy","type_text","scroll","back","home","recents")) {
                    sleepQuiet(900)
                    val snap = svc.snapshotElements(25)
                    runOnUiThread { appendLog("Agent[$idx] screen:\n$snap") }
                }
                if (!ok) {
                    runOnUiThread { appendLog("Agent[$idx]: failed, stopping."); speak("Step $idx fail ho gaya.") }
                    return@thread
                }
                sleepQuiet(700)
            }
            runOnUiThread { appendLog("Agent: completed."); speak("Kaam ho gaya.") ; binding.statusText.text = "Ready" }
        }
    }

    private fun parseSteps(stepsJson: String, originalText: String): List<JSONObject> {
        // 1) explicit JSON array from Gemini
        if (stepsJson.trim().startsWith("[")) {
            try {
                val arr = JSONArray(stepsJson)
                val out = ArrayList<JSONObject>()
                for (i in 0 until arr.length()) { arr.optJSONObject(i)?.let { out.add(it) } }
                if (out.isNotEmpty()) return out
            } catch (_: Exception) {}
        }
        // 2) build a safe local plan from the command
        return buildLocalPlan(originalText)
    }

    private fun buildLocalPlan(text: String): List<JSONObject> {
        val t = text.lowercase(Locale.getDefault())
        val steps = ArrayList<JSONObject>()
        // Spotify: "spotify par X bajao/play"
        Regex("spotify\\s+(?:pe|par)?\\s*(.+)").find(t)?.let { m ->
            val q = cleanQuery(m.groupValues[1])
            if (q.isNotBlank()) {
                steps.add(JSONObject().put("intent", "spotify_search").put("query", q))
                steps.add(JSONObject().put("intent", "wait").put("ms", 2000))
                steps.add(JSONObject().put("intent", "tap_node").put("query", q))
                return steps
            }
        }
        // YouTube: "youtube pe/par X search/play" (full flow)
        if (t.contains("youtube")) {
            val q = extractYoutubeQuery(text).ifBlank { cleanQuery(t.replace("youtube", "")) }
            if (q.isNotBlank()) {
                steps.add(JSONObject().put("intent", "youtube_search").put("query", q))
                steps.add(JSONObject().put("intent", "wait").put("ms", 2200))
                val wantsPlay = t.contains("play") || t.contains("bajao") || t.contains("chalao") || t.contains("first video") || t.contains("pehla video") || t.contains("video")
                if (wantsPlay) {
                    steps.add(JSONObject().put("intent", "tap_node").put("query", "first video"))
                }
                return steps
            }
        }
        // Play Store install
        if (t.contains("play store") || t.contains("playstore")) {
            val q = t.replace(Regex(".*(play\\s*store|playstore)\\s*(pe|par|se|me|mein)?\\s*(search|khojo|dhundo)?"), "").replace(Regex("(install|download|karo|kar do)$"), "").trim()
            if (q.isNotBlank()) {
                steps.add(JSONObject().put("intent", "playstore_search").put("query", q))
                steps.add(JSONObject().put("intent", "wait").put("ms", 2500))
                if (t.contains("install") || t.contains("download")) steps.add(JSONObject().put("intent", "tap_node").put("query", "Install"))
                return steps
            }
        }
        // Generic: open app then find/tap
        Regex("(?:open|kholo)\\s+([a-z0-9 ._-]+?)(?:\\s+and\\s+|\\s+phir\\s+|\\s+then\\s+|$)(.*)").find(t)?.let { m ->
            val app = m.groupValues[1].trim()
            val rest = m.groupValues[2].trim()
            if (app.isNotBlank()) {
                steps.add(JSONObject().put("intent", "open_app").put("app", app))
                if (rest.isNotBlank()) {
                    steps.add(JSONObject().put("intent", "wait").put("ms", 1500))
                    val tap = Regex("(?:tap|click|dabao)\\s+(.+)").find(rest)?.groupValues?.get(1)?.trim()
                    val type = Regex("(?:type|likho)\\s+(.+)").find(rest)?.groupValues?.get(1)?.trim()
                    if (type != null) steps.add(JSONObject().put("intent", "type_text").put("message", type))
                    if (tap != null) steps.add(JSONObject().put("intent", "tap_node").put("query", tap))
                }
                return steps
            }
        }
        return steps
    }

    private fun cleanQuery(q: String): String {
        return q.replace(Regex("\\b(play|bajao|chalao|search|karo|kar do|par|pe)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ").trim()
    }

    private fun executeAgentStep(step: JSONObject, originalText: String): Boolean {
        val intent = step.optString("intent", "").lowercase(Locale.getDefault())
        return when (intent) {
            "wait" -> { sleepQuiet(step.optLong("ms", 1000)); true }
            "open_app" -> { val r = openAnyApp(step.optString("app", step.optString("query", ""))); runOnUiThread { appendLog("Agent: $r") }; !r.contains("nahi mila") }
            "youtube_search" -> {
                val q = step.optString("query", originalText)
                val t = originalText.lowercase(Locale.getDefault())
                val wantsPlay = t.contains("play") || t.contains("bajao") || t.contains("chalao") || t.contains("first video") || t.contains("pehla video")
                val r = if (wantsPlay && !step.optBoolean("search_only", false)) openYouTubeAndPlay(q) else openYouTubeSearch(q)
                runOnUiThread { appendLog("Agent: $r") }
                true
            }
            "spotify_search" -> { val r = openSpotifySearch(step.optString("query", originalText)); runOnUiThread { appendLog("Agent: $r") }; true }
            "playstore_search" -> { val r = openPlayStoreSearch(step.optString("query", originalText)); runOnUiThread { appendLog("Agent: $r") }; true }
            "playstore_install" -> { val r = openPlayStoreInstall(step.optString("query", originalText)); runOnUiThread { appendLog("Agent: $r") }; true }
            "tap_node", "find_and_tap", "click_text" -> { val r = doTapNode(step.optString("query", step.optString("text", ""))); runOnUiThread { appendLog("Agent: $r") }; r.contains("tap kar diya") || r.contains("Tapped") }
            "tap", "tap_xy" -> {
                val svc = ensureAccessibility() ?: return false
                val x = if (step.has("x")) step.optInt("x") else null
                val y = if (step.has("y")) step.optInt("y") else null
                val norm = step.optBoolean("normalized", false)
                val res = if (norm && x != null && y != null) svc.tapNormalized(x, y) else svc.performAndSnapshot("tap") { svc.doTapOrClick(x ?: 500, y ?: 500, step.optString("query","")) }
                runOnUiThread { appendLog("Agent: ${res.message}") }
                res.ok
            }
            "type_text", "type" -> { val r = doTypeTextValue(step.optString("message", step.optString("text", ""))); runOnUiThread { appendLog("Agent: $r") }; r.contains("type kar diya") }
            "scroll" -> { val r = doScroll(step.optString("direction", "down")); runOnUiThread { appendLog("Agent: $r") }; r.contains("ok") || r.contains("Scroll") }
            "back" -> { val r = doAccessibilityAction("back"); runOnUiThread { appendLog("Agent: $r") }; true }
            "home" -> { val r = doAccessibilityAction("home"); runOnUiThread { appendLog("Agent: $r") }; true }
            "read_screen" -> { val r = doReadScreen(); runOnUiThread { appendLog("Agent: $r") }; true }
            "open_url" -> { val u = step.optString("url", ""); try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))); true } catch (_: Exception) { false } }
            else -> { runOnUiThread { appendLog("Agent: unknown step $intent (skipped)") }; true }
        }
    }

    private fun sleepQuiet(ms: Long) { try { Thread.sleep(ms) } catch (_: Exception) {} }

    // ---------- Memory / mode / system panels ----------
    private fun rememberValue(value: String, original: String): String {
        val v = (value.ifBlank { original }).trim().take(300)
        if (v.isBlank()) return "Kya yaad rakhna hai, bolo."
        val cur = Prefs.getMemory(this)
        val next = if (cur.isBlank()) v else (cur + " | " + v).take(2000)
        Prefs.setMemory(this, next)
        return "Yaad rakh liya."
    }

    private fun setModeFromAction(modeRaw: String, original: String): String {
        var mode = modeRaw.lowercase(Locale.getDefault()).trim()
        if (mode.isBlank()) {
            val t = original.lowercase(Locale.getDefault())
            mode = when {
                t.contains("serious") -> "serious"
                t.contains("friendly") || t.contains("dost") -> "friendly"
                else -> "normal"
            }
        }
        Prefs.setMode(this, mode)
        return when (mode) {
            "serious" -> "Theek hai. Ab main serious mode me rahunga."
            "friendly" -> "Done! Ab main friendly mode me rahunga."
            else -> "Normal mode set."
        }
    }

    private fun openSettingsPanel(panelRaw: String): String {
        val panel = panelRaw.lowercase(Locale.getDefault()).trim()
        val action = when (panel) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "location", "gps" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "hotspot", "tether" -> "android.settings.TETHER_SETTINGS"
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "display", "brightness" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound", "volume" -> Settings.ACTION_SOUND_SETTINGS
            "accessibility", "a11y" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            "apps", "app" -> Settings.ACTION_APPLICATION_SETTINGS
            "data", "mobile_data" -> Settings.ACTION_DATA_ROAMING_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return try {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            "Settings panel khol raha hoon: ${panel.ifBlank { "main" }}."
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Settings khol raha hoon." }
            catch (_: Exception) { "Settings open nahi ho paya: ${e.message}" }
        }
    }

    private fun toggleTorch(on: Boolean): String {
        return try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull() ?: return "Camera/torch available nahi hai."
            cm.setTorchMode(cameraId, on)
            if (on) "Torch on kar diya." else "Torch off kar diya."
        } catch (e: Exception) {
            "Torch control failed: ${e.message?.take(80)}"
        }
    }

    private fun handleVolume(action: UltronAction): String {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val maxVol = am.getStreamMaxVolume(stream)
        val current = am.getStreamVolume(stream)
        val mode = action.volumeAction.lowercase(Locale.getDefault())
        return when (mode) {
            "up" -> { val next = min(current + 1, maxVol); am.setStreamVolume(stream, next, 0); "Volume badha diya: $next/$maxVol." }
            "down" -> { val next = max(current - 1, 0); am.setStreamVolume(stream, next, 0); "Volume kam kar diya: $next/$maxVol." }
            "set" -> {
                val level = (action.volumeLevel ?: 7).coerceIn(0, maxVol)
                am.setStreamVolume(stream, level, 0)
                "Volume set: $level/$maxVol."
            }
            "get", "" -> "Current volume $current/$maxVol."
            else -> "Current volume $current/$maxVol."
        }
    }

    private fun getBatteryStatusText(): String {
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (pct >= 0) "Battery $pct% hai." else "Battery status unavailable."
    }

    // ---------- TTS ----------
    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            tts?.language = Locale("hi", "IN")
            applyTtsVoice()
        }
    }

    private fun applyTtsVoice() {
        val engine = tts ?: return
        val wantFemale = Prefs.isFemaleVoice(this)
        try {
            // More natural, less robotic defaults.
            engine.setSpeechRate(0.98f)
            engine.setPitch(if (wantFemale) 1.02f else 0.98f)
            val voices = engine.voices
            if (voices != null) {
                val chosen = pickBestNaturalVoice(voices.toList(), wantFemale)
                if (chosen != null) {
                    engine.voice = chosen
                    try { engine.language = chosen.locale } catch (_: Exception) {}
                } else {
                    engine.language = Locale("hi", "IN")
                }
            } else {
                engine.language = Locale("hi", "IN")
            }
        } catch (_: Exception) {}
    }

    private fun pickBestNaturalVoice(voices: List<Voice>, wantFemale: Boolean): Voice? {
        if (voices.isEmpty()) return null
        val genderToken = if (wantFemale) "female" else "male"
        val oppToken = if (wantFemale) "male" else "female"
        fun score(v: Voice): Int {
            val name = (v.name ?: "").lowercase(Locale.getDefault())
            val loc = v.locale
            val lang = (loc.language ?: "").lowercase(Locale.getDefault())
            val country = (loc.country ?: "").lowercase(Locale.getDefault())
            var s = 0
            // Prefer Indian English/Hindi/Marathi for this assistant.
            if (lang == "en" && country == "in") s += 120
            if (lang == "hi") s += 110
            if (lang == "mr") s += 80
            if (lang == "en") s += 40
            // Prefer high quality / network (neural) voices when available.
            if (v.quality >= Voice.QUALITY_VERY_HIGH) s += 80
            else if (v.quality >= Voice.QUALITY_HIGH) s += 50
            if (!v.isNetworkConnectionRequired) s += 5 else s += 35 // network voices are often more natural
            if (v.latency <= Voice.LATENCY_LOW) s += 10
            // Gender hint from name/features.
            val feats = (v.features?.joinToString(" ") ?: "").lowercase(Locale.getDefault())
            if (name.contains(genderToken) || feats.contains(genderToken) || name.contains(if (wantFemale) "#female" else "#male")) s += 70
            if (name.contains(oppToken) || feats.contains(oppToken)) s -= 40
            // Prefer Google/neural sounding names.
            if (name.contains("google")) s += 20
            if (name.contains("neural") || name.contains("wavenet") || name.contains("natural")) s += 35
            if (name.contains("legacy") || name.contains("espeak")) s -= 30
            return s
        }
        return voices.maxByOrNull { score(it) }
    }

    private fun speak(text: String) {
        if (!ttsReady || text.isBlank()) return
        val clean = text.trim().take(500)
        // Optional hook: if user configured a cloud TTS key later, route here.
        val provider = Prefs.getTtsCloudProvider(this)
        val cloudKey = Prefs.getTtsCloudKey(this)
        if (provider != "none" && cloudKey.isNotBlank()) {
            // Cloud TTS hook placeholder: currently falls back to local high-quality device TTS.
            // (Keeps build safe/offline; provider can be wired when key is supplied.)
            appendLog("TTS: cloud provider '$provider' configured (hook). Using best local neural voice for now.")
        }
        try {
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "ultron-utt")
        } catch (_: Exception) {}
    }

    // ---------- UI/log ----------
    private fun appendLog(line: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(java.util.Date())
        val prev = binding.logText.text?.toString().orEmpty()
        val next = if (prev.isBlank() || prev == "Ultron ready.") "[$ts] $line" else "$prev\n[$ts] $line"
        binding.logText.text = next.takeLast(12000)
        binding.logScroll.post { binding.logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }

    private fun updateAccessibilityStatus() {
        val on = UltronAccessibilityService.isEnabled()
        binding.accessibilityStatusText.text = if (on) "Accessibility: ON (screen control ready)" else "Accessibility: OFF (tap to open settings)"
        binding.accessibilityStatusText.setTextColor(if (on) Color.parseColor("#7CFFB2") else Color.parseColor("#FFB86B"))
        binding.accessibilityStatusText.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }
}
