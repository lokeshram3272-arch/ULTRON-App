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

    private data class AppInfo(val label: String, val packageName: String)

    private var installedApps: List<AppInfo> = emptyList()

    private val overlayReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val action = intent.action ?: return
            if (action == UltronOverlayService.ACTION_LISTEN_REQUEST) {
                ensureMicAndListen()
            } else if (action == UltronOverlayService.ACTION_SCREEN_READ) {
                val text = intent.getStringExtra("text") ?: ""
                if (text.isNotBlank()) {
                    appendLog("Screen: $text")
                    speak(text.take(180))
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
        appendLog("Ultron ready. Hindi/Hinglish/Marathi/English/Tamil supported.")
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityStatus()
        val filter = IntentFilter()
        filter.addAction(UltronOverlayService.ACTION_LISTEN_REQUEST)
        filter.addAction(UltronOverlayService.ACTION_SCREEN_READ)
        try {
            registerReceiver(overlayReceiver, filter)
        } catch (_: Exception) {
        }
    }

    override fun onPause() {
        try {
            unregisterReceiver(overlayReceiver)
        } catch (_: Exception) {
        }
        super.onPause()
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
        binding.btnListen.setOnClickListener {
            if (isListening) stopListening() else ensureMicAndListen()
        }
        binding.btnSend.setOnClickListener { submitTypedCommand() }
        binding.inputCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitTypedCommand(); true
            } else false
        }
    }

    private fun updateVoiceLabel() {
        binding.switchVoiceGender.text = if (binding.switchVoiceGender.isChecked) {
            getString(R.string.voice_female)
        } else {
            getString(R.string.voice_male)
        }
    }

    private fun showSettingsDialog() {
        val input = EditText(this).apply {
            setText(Prefs.getApiKey(this@MainActivity))
            hint = "Enter GEMINI_API_KEY"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }
        AlertDialog.Builder(this)
            .setTitle("Ultron Settings")
            .setMessage("Gemini API key locally save hogi (SharedPreferences).")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setApiKey(this, input.text?.toString().orEmpty())
                appendLog("System: API key saved locally.")
                speak("API key save ho gayi.")
            }
            .setNeutralButton("Accessibility") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNegativeButton("Overlay") { _, _ ->
                toggleOverlay()
            }
            .show()
    }

    private fun toggleOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            appendLog("System: Overlay permission chahiye. Settings open kar raha hoon.")
            speak("Overlay permission chahiye.")
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        try {
            startService(Intent(this, UltronOverlayService::class.java))
            appendLog("System: Floating Ultron overlay started.")
            speak("Floating overlay chal gaya.")
        } catch (e: Exception) {
            appendLog("System: Overlay start failed: ${e.message}")
        }
    }

    private fun ensureMicAndListen() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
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
                        binding.statusText.text = "Listening... (Hindi/Marathi/English/Tamil)"
                        binding.btnListen.text = "STOP"
                    }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        isListening = false
                        binding.btnListen.text = getString(R.string.btn_listen)
                    }
                    override fun onError(error: Int) {
                        isListening = false
                        binding.btnListen.text = getString(R.string.btn_listen)
                        binding.statusText.text = "Ready. Tap LISTEN or type a command."
                        val msg = speechErrorMessage(error)
                        appendLog("STT: $msg")
                    }
                    override fun onResults(results: Bundle?) {
                        isListening = false
                        binding.btnListen.text = getString(R.string.btn_listen)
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
            putExtra(
                RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES,
                arrayListOf("hi-IN", "mr-IN", "en-IN", "ta-IN", "en-US")
            )
        }
        try {
            speechRecognizer?.startListening(intent)
        } catch (e: Exception) {
            appendLog("STT error: ${e.message}")
            speak("Mic start nahi ho paya.")
        }
    }

    private fun stopListening() {
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        isListening = false
        binding.btnListen.text = getString(R.string.btn_listen)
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

        // Handle voice switch immediately on UI thread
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
                    GeminiClient.ask(
                        apiKey = apiKey,
                        userText = text,
                        history = historySnapshot,
                        onLog = logCallback
                    )
                }
            } catch (e: Exception) {
                UltronAction(intent = "chat", reply = "Error aaya: ${e.message?.take(80)}")
            }
            runOnUiThread {
                executeAction(action, text)
            }
        }
    }

    private fun executeAction(action: UltronAction, originalText: String) {
        val replyText = when (action.intent.lowercase()) {
            "open_app" -> openAnyApp(action.app.ifBlank { originalText })
            "youtube_search" -> openYouTubeSearch(action.query.ifBlank { originalText })
            "spotify_search" -> openSpotifySearch(action.query.ifBlank { originalText })
            "whatsapp_msg" -> openWhatsApp(action.phone, action.message)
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
            "chat" -> action.reply.ifBlank { "Haan, main sun raha hoon." }
            else -> action.reply.ifBlank { "Command samajh nahi aaya." }
        }

        val finalReply = if (replyText.isNotBlank()) replyText else (action.reply.ifBlank { "Done." })
        binding.statusText.text = "Ready"
        appendLog("Ultron: $finalReply")
        history.add("user" to originalText)
        history.add("model" to finalReply)
        if (history.size > 20) {
            val keep = history.takeLast(20)
            history.clear(); history.addAll(keep)
        }
        speak(finalReply)
        binding.inputCommand.setText("")
    }

    // ---------- Local quick intents (works even without Gemini) ----------
    private fun localIntent(text: String): UltronAction? {
        val t = text.lowercase().trim()
        if (t.isBlank()) return null

        if (t.contains("read screen") || t.contains("screen read") ||
            t.contains("kya dikh raha") || t.contains("screen par kya")
        ) {
            return UltronAction(intent = "read_screen", reply = "Screen read kar raha hoon.")
        }
        if (t.contains("first video") || t.contains("pehla video") ||
            t.contains("first reel") || t.contains("pehla reel")
        ) {
            return UltronAction(intent = "tap_node", query = "first video", reply = "Pehla video play kar raha hoon.")
        }
        if (t.startsWith("type ") || t.startsWith("likho ")) {
            val value = t.replace(Regex("""^(type|likho)\s+""", RegexOption.IGNORE_CASE), "").trim()
            if (value.isNotEmpty()) {
                return UltronAction(intent = "type_text", message = value, reply = "Text type kar raha hoon.")
            }
        }
        if (t == "back" || t == "peeche" || t == "wapas") {
            return UltronAction(intent = "back", reply = "Back ja raha hoon.")
        }
        if (t == "home" || t == "home karo") {
            return UltronAction(intent = "home", reply = "Home screen par ja raha hoon.")
        }
        if (t == "recents" || t == "recent apps") {
            return UltronAction(intent = "recents", reply = "Recent apps khol raha hoon.")
        }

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
        if (t.contains("battery") || t.contains("charge")) {
            return UltronAction(intent = "chat", reply = getBatteryStatusText())
        }
        if (t.contains("lock screen") || t.contains("phone lock") || t == "lock") {
            return UltronAction(intent = "lock_screen", reply = "Screen lock kar raha hoon.")
        }
        if (t.startsWith("scroll ")) {
            val dir = when {
                t.contains("up") -> "up"; t.contains("left") -> "left"; t.contains("right") -> "right"; else -> "down"
            }
            return UltronAction(intent = "scroll", direction = dir, reply = "Scroll $dir kar raha hoon.")
        }
        Regex("""(?:open|kholo|launch|chalao)\s+(.+)""").find(t)?.let {
            val app = it.groupValues[1].trim()
            if (app.isNotBlank()) return UltronAction(intent = "open_app", app = app, reply = "$app khol raha hoon.")
        }
        Regex("""youtube\s+(?:pe|par)?\s*(?:search|play|chalao)?\s*(.+)""").find(t)?.let {
            val q = it.groupValues[1].trim(); if (q.isNotBlank()) return UltronAction(intent = "youtube_search", query = q)
        }
        Regex("""spotify\s+(?:pe|par)?\s*(?:search|play|chalao)?\s*(.+)""").find(t)?.let {
            val q = it.groupValues[1].trim(); if (q.isNotBlank()) return UltronAction(intent = "spotify_search", query = q)
        }
        if (t.contains("whatsapp")) {
            val phone = Regex("""(\+?\d[\d\s-]{8,}\d)""").find(text)?.groupValues?.get(1).orEmpty()
            val msg = Regex("""(?:message|msg)\s*[:\-]\s*(.+)$""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.trim().orEmpty()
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
            }.distinctBy { it.packageName }
                .sortedBy { it.label.lowercase(Locale.getDefault()) }
            installedApps = apps
            runOnUiThread {
                appendLog("System: ${apps.size} installed apps indexed.")
            }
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

    private fun openAnyApp(requested: String): String {
        val q = requested.replace(Regex("^(open|kholo|launch|chalao)\\s+", RegexOption.IGNORE_CASE), "").trim()
        if (q.isBlank()) return "Kaunsa app kholna hai?"

        val aliases = mapOf(
            "yt" to "youtube", "you tube" to "youtube", "insta" to "instagram", "ig" to "instagram",
            "wp" to "whatsapp", "wa" to "whatsapp", "tg" to "telegram", "playstore" to "play store",
            "gpay" to "google pay", "maps" to "google maps"
        )
        val qNorm = aliases[normalize(q)] ?: normalize(q)

        // Refresh if empty (first run race)
        if (installedApps.isEmpty()) refreshInstalledApps()

        var best: AppInfo? = null
        var bestScore = -1
        for (app in installedApps) {
            val score = max(fuzzyScore(qNorm, app.label), fuzzyScore(qNorm, app.packageName.substringAfterLast('.')))
            if (score > bestScore) {
                bestScore = score
                best = app
            }
        }

        // package contains fallback
        if (best == null || bestScore < 45) {
            val pkgMatch = installedApps.firstOrNull { it.packageName.lowercase(Locale.getDefault()).contains(qNorm.replace(" ", "")) }
            if (pkgMatch != null) { best = pkgMatch; bestScore = 80 }
        }

        val chosen = best ?: return "Mujhe '$q' app nahi mila. Installed apps list refresh karke try karo."
        val launch = packageManager.getLaunchIntentForPackage(chosen.packageName)
            ?: return "${chosen.label} launch intent nahi mila."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(launch)
        return "${chosen.label} khol raha hoon."
    }

    private fun openYouTubeSearch(query: String): String {
        val q = query.replace(Regex("^(youtube\\s+(pe|par)?\\s*)", RegexOption.IGNORE_CASE), "").trim()
        if (q.isBlank()) return openAnyApp("youtube")
        val url = "https://www.youtube.com/results?search_query=" + Uri.encode(q)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply { setPackage("com.google.android.youtube") }
        return try {
            startActivity(intent)
            "YouTube par $q search kar raha hoon."
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            "YouTube search open kar raha hoon."
        }
    }

    private fun openSpotifySearch(query: String): String {
        val q = query.replace(Regex("^(spotify\\s+(pe|par)?\\s*)", RegexOption.IGNORE_CASE), "").trim()
        if (q.isBlank()) return openAnyApp("spotify")
        val encoded = Uri.encode(q)
        val uriIntent = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded"))
        return try {
            startActivity(uriIntent)
            "Spotify par $q search kar raha hoon."
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/$encoded")))
                "Spotify web search open kar raha hoon."
            } catch (e: Exception) {
                "Spotify open nahi ho paya: ${e.message}"
            }
        }
    }

    private fun openWhatsApp(phone: String, message: String): String {
        val digits = phone.filter { it.isDigit() }
        val normalized = when {
            digits.length == 10 -> "91$digits"
            digits.length > 10 -> digits
            else -> ""
        }
        val msg = Uri.encode(message)
        val url = if (normalized.isNotBlank()) {
            "https://api.whatsapp.com/send?phone=$normalized&text=$msg"
        } else {
            "https://api.whatsapp.com/send?text=$msg"
        }
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            when {
                normalized.isNotBlank() && message.isNotBlank() -> "WhatsApp chat draft open kar raha hoon."
                normalized.isNotBlank() -> "WhatsApp chat open kar raha hoon."
                message.isNotBlank() -> "WhatsApp message draft open kar raha hoon."
                else -> "WhatsApp open kar raha hoon."
            }
        } catch (e: Exception) {
            "WhatsApp open nahi ho paya: ${e.message}"
        }
    }

    private fun toggleTorch(on: Boolean): String {
        return try {
            val cam = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cam.cameraIdList.firstOrNull() ?: return "Camera not found."
            cam.setTorchMode(cameraId, on)
            if (on) "Torch on kar diya." else "Torch off kar diya."
        } catch (e: Exception) {
            "Torch control failed: ${e.message}"
        }
    }

    private fun handleVolume(action: UltronAction): String {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream)
        val current = am.getStreamVolume(stream)
        val newVol = when (action.volumeAction.lowercase()) {
            "up", "increase", "raise" -> min(max, current + 1)
            "down", "decrease", "lower" -> max(0, current - 1)
            "set" -> min(max, max(0, action.volumeLevel ?: current))
            "get" -> current
            else -> current
        }
        if (action.volumeAction.lowercase() != "get") {
            am.setStreamVolume(stream, newVol, 0)
        }
        return "Music volume $newVol/$max."
    }

    private fun getBatteryStatusText(): String {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val temp = (intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        return if (pct >= 0) "Battery $pct% ${if (charging) "charging" else "not charging"}, temperature ${temp}°C." else "Battery status unavailable."
    }

    private fun doAccessibilityAction(name: String): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service enabled nahi hai. Settings > Accessibility me Ultron Android Automation ON karo."
        val ok = when (name) {
            "back" -> svc.doBack()
            "home" -> svc.doHome()
            "recents" -> svc.doRecents()
            "lock" -> svc.doLockScreen()
            else -> false
        }
        return if (ok) "$name action done." else "$name action failed (Accessibility permission/check)."
    }

    private fun doTap(x: Int?, y: Int?, label: String = ""): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service enabled nahi hai."
        if (x == null || y == null) {
            if (label.isNotBlank()) return doTapNode(label)
            return "Tap ke liye x,y coordinates chahiye."
        }
        return if (svc.doTapOrClick(x, y, label)) "Tap done." else "Tap failed."
    }

    private fun doTapNode(query: String): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service enabled nahi hai."
        return if (svc.clickNodeByText(query, 0)) {
            "'$query' item click kar diya."
        } else {
            "'$query' item screen par nahi mila."
        }
    }

    private fun doReadScreen(): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service enabled nahi hai."
        val tree = svc.dumpActiveWindow()
        appendLog("Screen tree:\n$tree")
        return "Screen tree read ho gaya (${tree.length} chars). Log dekho."
    }

    private fun doTypeTextValue(value: String): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service enabled nahi hai."
        return if (svc.doTypeText(value)) {
            "Text '$value' focused field me type kar diya."
        } else {
            "Focused editable field nahi mila."
        }
    }

    private fun extractTypeText(original: String): String {
        val match = Regex("""(?:type|likho)\s+(.+)""", RegexOption.IGNORE_CASE).find(original)
        return match?.groupValues?.get(1)?.trim() ?: original.trim()
    }

    private fun doScroll(direction: String): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service enabled nahi hai."
        return if (svc.doScroll(direction)) "Scroll $direction done." else "Scroll failed."
    }

    private fun updateAccessibilityStatus() {
        val enabled = UltronAccessibilityService.isEnabled()
        binding.accessibilityStatusText.text = if (enabled) {
            "Accessibility: ON (screen actions ready)"
        } else {
            "Accessibility: OFF (tap/scroll/lock need Accessibility ON)"
        }
        binding.accessibilityStatusText.setTextColor(
            ContextCompat.getColor(this, if (enabled) android.R.color.holo_green_light else R.color.ultron_danger)
        )
    }

    // ---------- TTS ----------
    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            tts?.language = Locale("hi", "IN")
            applyTtsVoice()
        } else {
            appendLog("TTS init failed.")
        }
    }

    private fun applyTtsVoice() {
        val engine = tts ?: return
        val female = Prefs.isFemaleVoice(this)
        engine.setPitch(if (female) 1.05f else 0.86f)
        engine.setSpeechRate(0.95f)
        val voices = try { engine.voices } catch (_: Exception) { null }
        val chosen = pickVoice(voices, female)
        if (chosen != null) {
            try { engine.voice = chosen } catch (_: Exception) {}
        } else {
            engine.language = if (female) Locale("en", "IN") else Locale("hi", "IN")
        }
    }

    private fun pickVoice(voices: Set<Voice>?, female: Boolean): Voice? {
        if (voices.isNullOrEmpty()) return null
        val preferredLocales = listOf(Locale("hi", "IN"), Locale("mr", "IN"), Locale("en", "IN"), Locale("ta", "IN"), Locale.ENGLISH)
        val genderHints = if (female) listOf("female", "fema", "woman", "girl") else listOf("male", "man", "boy")
        val scored = voices.map { v ->
            var score = 0
            val name = v.name.lowercase(Locale.getDefault())
            val loc = v.locale
            if (preferredLocales.any { loc.language == it.language && (it.country.isBlank() || loc.country == it.country) }) score += 30
            if (preferredLocales.any { loc.language == it.language }) score += 10
            if (genderHints.any { name.contains(it) }) score += 20
            if (!female && name.contains("hi")) score += 5
            if (female && name.contains("en-in")) score += 3
            if (v.isNetworkConnectionRequired) score -= 2
            score to v
        }.sortedByDescending { it.first }
        return scored.firstOrNull()?.second
    }

    private fun speak(text: String) {
        if (!ttsReady || text.isBlank()) return
        val utteranceId = "ultron_${System.currentTimeMillis()}"
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    private fun appendLog(line: String) {
        val current = binding.logText.text?.toString().orEmpty()
        val newText = if (current.isBlank() || current == "Ultron ready.") line else "$current\n\n$line"
        binding.logText.text = newText
        binding.logScroll.post { binding.logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }
}
