package com.ultron.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.ultron.app.databinding.ActivityMainBinding
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var binding: ActivityMainBinding
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private val history = mutableListOf<Pair<String, String>>()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var orbPulseAnimator: ObjectAnimator? = null
    private var orbRotateAnimator: ObjectAnimator? = null

    // Mic popup state
    private var micDialog: AlertDialog? = null
    private var popupWave: WaveformView? = null
    private var popupStatus: TextView? = null
    private var popupLiveText: TextView? = null
    private var popupProgress: ProgressBar? = null
    private var popupHint: TextView? = null
    private var popupListenDot: View? = null
    private var popupWaitBtn: MaterialButton? = null
    private var isPopupPaused = false
    private var popupFinalText: String = ""
    private var autoSendRunnable: Runnable? = null
    private var autoSendStartMs: Long = 0L
    private val autoSendDelayMs = 1400L

    private data class AppInfo(val label: String, val packageName: String)
    @Volatile private var installedApps: List<AppInfo> = emptyList()

    private val commandReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val i = intent ?: return
            if (i.action != UltronVoiceService.ACTION_COMMAND) return
            val cmd = i.getStringExtra(UltronVoiceService.EXTRA_COMMAND)?.trim().orEmpty()
            if (cmd.isNotEmpty()) {
                appendLog("Voice: $cmd")
                handleCommand(cmd)
            }
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            showMicPopup()
        } else {
            appendLog("System: Microphone permission denied.")
            speak("Microphone permission zaroori hai bhai, tabhi main sun paunga.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        tts = TextToSpeech(this, this)
        setupUi()
        refreshInstalledApps()
        updateAccessibilityBadge()
        handleIncomingIntent(intent)
        appendLog("Ultron ready. Tap mic or orb to start.")
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(UltronVoiceService.ACTION_COMMAND)
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(commandReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") registerReceiver(commandReceiver, filter)
        } catch (_: Exception) {}
    }

    override fun onResume() {
        super.onResume()
        updateAccessibilityBadge()
    }

    override fun onStop() {
        try { unregisterReceiver(commandReceiver) } catch (_: Exception) {}
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        cancelAutoSend()
        try { micDialog?.dismiss() } catch (_: Exception) {}
        micDialog = null
        stopOrbAnimation()
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun handleIncomingIntent(i: Intent?) {
        val intentSafe = i ?: return
        val cmd = intentSafe.getStringExtra(UltronVoiceService.EXTRA_COMMAND)?.trim().orEmpty()
        if (cmd.isNotEmpty()) {
            intentSafe.removeExtra(UltronVoiceService.EXTRA_COMMAND)
            appendLog("Voice: $cmd")
            handleCommand(cmd)
        }
    }

    private fun setupUi() {
        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        // Center glowing orb opens full-screen Call Mode (spec)
        binding.btnListen.setOnClickListener {
            startActivity(Intent(this, VoiceCallActivity::class.java))
        }
        binding.btnSend.setOnClickListener { submitTyped() }
        binding.inputCommand.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { submitTyped(); true } else false
        }
        // Mic FAB opens Jarvis-style compact popup card (spec)
        binding.fabCallOrb.setOnClickListener { showMicPopup() }
        binding.accessibilityBadge.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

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
        startOrbAnimation()
    }

    private fun updateAccessibilityBadge() {
        val on = UltronAccessibilityService.isEnabled()
        binding.accessibilityBadge.text = if (on) "Accessibility: ON" else "Accessibility: OFF"
        binding.accessibilityBadge.setTextColor(if (on) Color.parseColor("#7CFFB2") else Color.parseColor("#FFB86B"))
    }

    private fun startOrbAnimation() {
        val target = binding.micContainer
        orbPulseAnimator?.cancel()
        orbRotateAnimator?.cancel()

        orbPulseAnimator = ObjectAnimator.ofFloat(target, "alpha", 0.78f, 1.0f).apply {
            duration = 1400
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        // Smooth rotation gives the "living orb" feel; combined with layered drawable it reads as glowing rotation.
        orbRotateAnimator = ObjectAnimator.ofFloat(binding.btnListen, "rotation", 0f, 360f).apply {
            duration = 9000
            repeatMode = ValueAnimator.RESTART
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        // Subtle scale pulse
        val pulseScaleX = ObjectAnimator.ofFloat(binding.btnListen, "scaleX", 0.96f, 1.04f).apply {
            duration = 1200
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        val pulseScaleY = ObjectAnimator.ofFloat(binding.btnListen, "scaleY", 0.96f, 1.04f).apply {
            duration = 1200
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            start()
        }
        // Color glow pulse (purple <-> blue)
        val c1 = Color.parseColor("#B06CFF")
        val c2 = Color.parseColor("#6F8CFF")
        val c3 = Color.parseColor("#4DD7FF")
        val colorAnim = ValueAnimator.ofObject(android.animation.ArgbEvaluator(), c1, c2, c3, c1).apply {
            duration = 3200
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val c = anim.animatedValue as Int
                try { binding.btnListen.backgroundTintList = android.content.res.ColorStateList.valueOf(c) } catch (_: Exception) {}
            }
            start()
        }
        binding.btnListen.tag = listOf(pulseScaleX, pulseScaleY, colorAnim)
    }

    private fun stopOrbAnimation() {
        orbPulseAnimator?.cancel(); orbPulseAnimator = null
        orbRotateAnimator?.cancel(); orbRotateAnimator = null
        (binding.btnListen.tag as? List<*>)?.forEach { (it as? ObjectAnimator)?.cancel() }
        binding.btnListen.tag = null
    }

    private fun showSettingsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)
        val apiInput = view.findViewById<EditText>(R.id.inputApiKey)
        val maleBtn = view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnVoiceMale)
        val femaleBtn = view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnVoiceFemale)
        apiInput.setText(Prefs.getApiKey(this))
        var female = Prefs.isFemaleVoice(this)
        fun paint() {
            maleBtn.alpha = if (female) 0.45f else 1f
            femaleBtn.alpha = if (female) 1f else 0.45f
        }
        paint()
        maleBtn.setOnClickListener { female = false; paint() }
        femaleBtn.setOnClickListener { female = true; paint() }

        AlertDialog.Builder(this)
            .setTitle("Ultron Settings")
            .setView(view)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setApiKey(this, apiInput.text?.toString().orEmpty())
                Prefs.setFemaleVoice(this, female)
                applyTtsVoice()
                appendLog("System: settings saved.")
                speak(if (female) "Female voice set." else "Male voice set.")
            }
            .setNeutralButton("Accessibility") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showHistoryDialog() {
        val text = if (history.isEmpty()) "No history yet." else history.takeLast(30).joinToString("\n") { (r, m) ->
            (if (r == "user") "You: " else "Ultron: ") + m.take(180)
        }
        AlertDialog.Builder(this).setTitle("History").setMessage(text)
            .setPositiveButton("Close", null)
            .setNeutralButton("Clear") { _, _ -> history.clear(); appendLog("System: history cleared.") }
            .show()
    }

    private fun submitTyped() {
        val text = binding.inputCommand.text?.toString()?.trim().orEmpty()
        if (text.isBlank()) return
        binding.inputCommand.setText("")
        appendLog("You: $text")
        history.add("user" to text)
        if (history.size > 60) {
            val keep = history.takeLast(60).toMutableList()
            history.clear(); history.addAll(keep)
        }
        handleCommand(text)
    }

    private fun ensureMicAndListen() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startListening() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    // ---------------- Mic popup (Jarvis-style) ----------------
    private fun showMicPopup() {
        if (micDialog?.isShowing == true) return
        val view = layoutInflater.inflate(R.layout.dialog_mic_popup, null)
        popupWave = view.findViewById(R.id.waveformView)
        popupStatus = view.findViewById(R.id.popupStatus)
        popupLiveText = view.findViewById(R.id.popupLiveText)
        popupProgress = view.findViewById(R.id.pauseProgress)
        popupHint = view.findViewById(R.id.popupHint)
        popupListenDot = view.findViewById(R.id.listenDot)
        popupWaitBtn = view.findViewById(R.id.btnPopupWait)
        val cancelBtn = view.findViewById<MaterialButton>(R.id.btnPopupCancel)
        val sendBtn = view.findViewById<MaterialButton>(R.id.btnPopupSend)

        popupFinalText = ""
        isPopupPaused = false
        popupStatus?.text = "Listening..."
        popupLiveText?.text = "Bolna shuru karo..."
        popupProgress?.progress = 0
        popupHint?.text = "Pause to send"
        popupWaitBtn?.text = "||  Wait"
        popupWave?.setActive(true)

        val dialog = AlertDialog.Builder(this).setView(view).setCancelable(true).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setGravity(Gravity.BOTTOM)
        dialog.window?.attributes = dialog.window?.attributes?.apply {
            width = (resources.displayMetrics.widthPixels * 0.94f).toInt()
            y = 48
        }
        dialog.setOnDismissListener {
            cancelAutoSend()
            stopPopupListeningInternal()
            micDialog = null
            popupWave = null
            popupStatus = null
            popupLiveText = null
            popupProgress = null
            popupHint = null
            popupListenDot = null
            popupWaitBtn = null
            isPopupPaused = false
        }

        cancelBtn.setOnClickListener {
            cancelAutoSend()
            popupStatus?.text = "Cancelled"
            stopPopupListeningInternal()
            dialog.dismiss()
        }
        popupWaitBtn?.setOnClickListener {
            if (isPopupPaused) {
                // Resume
                isPopupPaused = false
                popupWaitBtn?.text = "||  Wait"
                popupStatus?.text = "Listening..."
                popupHint?.text = "Pause to send"
                popupWave?.setActive(true)
                cancelAutoSend()
                startPopupListening()
            } else {
                // Pause
                isPopupPaused = true
                popupWaitBtn?.text = ">>  Resume"
                popupStatus?.text = "Paused"
                popupHint?.text = "Tap Resume to continue, or Send"
                popupWave?.setActive(false)
                cancelAutoSend()
                stopPopupListeningInternal()
            }
        }
        sendBtn.setOnClickListener {
            val text = popupFinalText.trim()
            cancelAutoSend()
            stopPopupListeningInternal()
            dialog.dismiss()
            if (text.isNotBlank()) {
                submitRecognizedText(text)
            } else {
                speak("Kuch bola nahi gaya.")
            }
        }

        micDialog = dialog
        dialog.show()
        ensurePopupMicAndStart()
    }

    private fun ensurePopupMicAndStart() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startPopupListening() else {
            micDialog?.dismiss()
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startPopupListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            popupStatus?.text = "Speech recognizer unavailable"
            popupLiveText?.text = "Is device par speech recognizer available nahi hai."
            speak("Speech recognizer available nahi hai.")
            return
        }
        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : android.speech.RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        isListening = true
                        runOnUiThread {
                            if (micDialog?.isShowing == true && !isPopupPaused) {
                                popupStatus?.text = "Listening..."
                                popupHint?.text = "Pause to send"
                                popupWave?.setActive(true)
                            }
                            binding.statusText.text = "Listening..."
                        }
                    }
                    override fun onBeginningOfSpeech() { cancelAutoSend(); runOnUiThread { popupProgress?.progress = 0 } }
                    override fun onRmsChanged(rmsdB: Float) {
                        val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        runOnUiThread { popupWave?.pushLevel(level) }
                    }
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {
                        isListening = false
                        runOnUiThread {
                            if (micDialog?.isShowing == true && !isPopupPaused) {
                                popupStatus?.text = "Processing..."
                                popupWave?.setActive(false)
                            }
                        }
                    }
                    override fun onError(error: Int) {
                        isListening = false
                        runOnUiThread {
                            binding.statusText.text = "Ready. Tap to talk."
                            if (micDialog?.isShowing == true && !isPopupPaused) {
                                when (error) {
                                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                                        popupStatus?.text = "Listening..."
                                        popupWave?.setActive(true)
                                        // gentle restart
                                        uiHandler.postDelayed({ if (micDialog?.isShowing == true && !isPopupPaused) startPopupListening() }, 700)
                                    }
                                    SpeechRecognizer.ERROR_CLIENT -> {
                                        // ignore spurious client errors during restart
                                    }
                                    else -> {
                                        popupStatus?.text = "Didn't catch that..."
                                        popupWave?.setActive(true)
                                        uiHandler.postDelayed({ if (micDialog?.isShowing == true && !isPopupPaused) startPopupListening() }, 900)
                                    }
                                }
                            }
                        }
                    }
                    override fun onResults(results: Bundle?) {
                        isListening = false
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        runOnUiThread {
                            binding.statusText.text = "Ready. Tap to talk."
                            if (text.isNotBlank()) {
                                popupFinalText = text
                                popupLiveText?.text = "\"$text\""
                                popupStatus?.text = "Heard you"
                                popupWave?.setActive(false)
                                if (micDialog?.isShowing == true && !isPopupPaused) {
                                    startAutoSendCountdown()
                                }
                            } else {
                                if (micDialog?.isShowing == true && !isPopupPaused) {
                                    popupStatus?.text = "Listening..."
                                    popupWave?.setActive(true)
                                    uiHandler.postDelayed({ if (micDialog?.isShowing == true && !isPopupPaused) startPopupListening() }, 500)
                                }
                            }
                        }
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
                        if (text.isNotBlank()) {
                            runOnUiThread {
                                popupFinalText = text
                                popupLiveText?.text = text
                                popupStatus?.text = "Listening..."
                            }
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("hi-IN", "en-IN", "mr-IN", "en-US"))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            speechRecognizer?.startListening(i)
        } catch (e: Exception) {
            popupStatus?.text = "Mic start nahi ho paya"
            appendLog("STT error: ${e.message}")
        }
    }

    private fun stopPopupListeningInternal() {
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        isListening = false
    }

    private fun startAutoSendCountdown() {
        cancelAutoSend()
        autoSendStartMs = android.os.SystemClock.uptimeMillis()
        popupProgress?.progress = 0
        popupHint?.text = "Pause to send"
        val tick = object : Runnable {
            override fun run() {
                val elapsed = android.os.SystemClock.uptimeMillis() - autoSendStartMs
                val p = ((elapsed.toFloat() / autoSendDelayMs.toFloat()) * 100f).toInt().coerceIn(0, 100)
                popupProgress?.progress = p
                if (elapsed >= autoSendDelayMs) {
                    popupProgress?.progress = 100
                    val text = popupFinalText.trim()
                    val dialog = micDialog
                    cancelAutoSend()
                    stopPopupListeningInternal()
                    dialog?.dismiss()
                    if (text.isNotBlank()) submitRecognizedText(text)
                } else {
                    uiHandler.postDelayed(this, 40L)
                }
            }
        }
        autoSendRunnable = tick
        uiHandler.post(tick)
    }

    private fun cancelAutoSend() {
        autoSendRunnable?.let { uiHandler.removeCallbacks(it) }
        autoSendRunnable = null
        popupProgress?.progress = 0
    }

    private fun submitRecognizedText(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) return
        appendLog("You: $clean")
        history.add("user" to clean)
        if (history.size > 60) {
            val keep = history.takeLast(60).toMutableList()
            history.clear(); history.addAll(keep)
        }
        handleCommand(clean)
    }

    private fun startListening() {
        // Fallback simple listen (used by permission callback); prefer popup flow.
        showMicPopup()
    }

    private fun stopListening() {
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        isListening = false
        binding.btnListen.text = "TAP TO TALK"
        binding.statusText.text = "Ready. Tap to talk."
    }

    // ---------------- Command routing ----------------
    private fun handleCommand(text: String) {
        val raw = text.trim()
        if (raw.isBlank()) return
        val t = raw.lowercase(Locale.getDefault()).trim()
        binding.statusText.text = "Working..."

        // Direct device/navigation controls first (never misroute to app open).
        when {
            isHomeCommand(t) -> { reply(doHome()); return }
            isBackCommand(t) -> { reply(doBack()); return }
            t == "recents" || t.contains("recent apps") || t.contains("recent kholo") -> { reply(doRecents()); return }
            isTorchOn(t) -> { reply(setTorch(true)); return }
            isTorchOff(t) -> { reply(setTorch(false)); return }
        }

        // Direct YouTube search/play.
        if (t.contains("youtube")) {
            val query = extractYoutubeQuery(raw)
            if (query.isNotBlank()) {
                val wantsPlay = t.contains("play") || t.contains("bajao") || t.contains("chalao") || t.contains("chala do") || t.contains("baja do") || t.contains("first video") || t.contains("pehla video")
                if (wantsPlay) {
                    reply(openYouTubeAndPlay(query))
                } else {
                    reply(openYouTubeSearch(query))
                }
                return
            } else {
                reply(openAppByName("YouTube"))
                return
            }
        }

        // Open/launch any app.
        extractOpenAppName(raw)?.let { appName ->
            reply(openAppByName(appName))
            return
        }

        // Simple built-ins
        when {
            t.contains("battery") || t.contains("charge") -> { reply(getBatteryStatusText()); return }
            t.contains("scroll down") || t.contains("neeche scroll") || t.contains("niche scroll") -> { reply(doScroll("down")); return }
            t.contains("scroll up") || t.contains("upar scroll") -> { reply(doScroll("up")); return }
            t.startsWith("type ") || t.startsWith("likho ") -> {
                val toType = raw.replace(Regex("""^(type|likho)\s+""", RegexOption.IGNORE_CASE), "").trim()
                reply(doType(toType)); return
            }
        }

        // Fallback: if it looks like an app name, try launching it; else ask Gemini.
        val launched = openAppByName(raw)
        if (!launched.startsWith("Mujhe")) {
            reply(launched)
        } else {
            askGemini(raw)
        }
    }

    private fun reply(text: String) {
        val clean = text.ifBlank { "Done." }
        binding.statusText.text = "Ready. Tap to talk."
        appendLog("Ultron: $clean")
        history.add("assistant" to clean)
        if (history.size > 60) {
            val keep = history.takeLast(60).toMutableList()
            history.clear(); history.addAll(keep)
        }
        speak(clean)
    }

    private fun askGemini(prompt: String) {
        val key = Prefs.getApiKey(this)
        if (key.isBlank()) {
            reply("Bhai, Gemini API key missing hai. Settings me aistudio.google.com se free key paste kar do, phir main full smart friend mode me baat karunga.")
            showSettingsDialog()
            return
        }
        binding.statusText.text = "Ultron soch raha hai..."
        GeminiClient.generateReply(
            apiKey = key,
            userText = prompt,
            onResult = { text -> reply(text) },
            onError = { err ->
                val msg = when {
                    err == "MISSING_KEY" -> "Bhai, Gemini API key missing hai. Settings me aistudio.google.com se free key paste kar do."
                    err.startsWith("NETWORK:") -> "Network thoda gadbad lag raha hai. Ek baar internet check karke phir se bolna."
                    err.contains("API key", true) || err.contains("PERMISSION", true) || err.contains("UNAUTH", true) ->
                        "API key ka issue lag raha hai. Settings me sahi Gemini key paste karo (aistudio.google.com)."
                    else -> "Abhi thoda issue aa gaya: ${err.take(120)}. Ek minute baad try karte hain."
                }
                reply(msg)
            }
        )
    }

    private fun isHomeCommand(t: String): Boolean {
        return t == "home" || t == "go home" || t == "home jao" || t == "home screen" ||
            t.contains("home screen") || t.contains("main screen") || t.contains("ghar jao") ||
            t.contains("ghar par jao") || t.contains("launcher") ||
            t.contains("होम") || t.contains("मुख्य स्क्रीन")
    }

    private fun isBackCommand(t: String): Boolean {
        return t == "back" || t == "go back" || t == "peeche" || t == "peeche jao" ||
            t == "wapas" || t == "wapas jao" || t.contains("back jao") || t.contains("पीछे") || t.contains("वापस")
    }

    private fun isTorchOn(t: String): Boolean = (t.contains("torch") || t.contains("flash") || t.contains("flashlight")) && (t.contains("on") || t.contains("chalu") || t.contains("jala") || t.contains("start"))
    private fun isTorchOff(t: String): Boolean = (t.contains("torch") || t.contains("flash") || t.contains("flashlight")) && (t.contains("off") || t.contains("band") || t.contains("bujha") || t.contains("stop"))

    private fun doHome(): String {
        val svc = UltronAccessibilityService.instance ?: return "Accessibility OFF hai. Settings me Ultron Android Automation ON karo."
        val r = svc.performAndSnapshot("home") { svc.doHome() }
        appendLog(r.snapshot)
        return if (r.ok) "Home screen par ja raha hoon." else "Home action fail hua."
    }

    private fun doBack(): String {
        val svc = UltronAccessibilityService.instance ?: return "Accessibility OFF hai. Settings me Ultron Android Automation ON karo."
        val r = svc.performAndSnapshot("back") { svc.doBack() }
        appendLog(r.snapshot)
        return if (r.ok) "Back ja raha hoon." else "Back action fail hua."
    }

    private fun doRecents(): String {
        val svc = UltronAccessibilityService.instance ?: return "Accessibility OFF hai. Settings me Ultron Android Automation ON karo."
        val r = svc.performAndSnapshot("recents") { svc.doRecents() }
        appendLog(r.snapshot)
        return if (r.ok) "Recent apps khol raha hoon." else "Recents action fail hua."
    }

    private fun doScroll(direction: String): String {
        val svc = UltronAccessibilityService.instance ?: return "Accessibility OFF hai."
        val r = svc.performAndSnapshot("scroll:$direction") { svc.doScroll(direction) }
        appendLog(r.snapshot)
        return if (r.ok) "Scroll $direction kar diya." else "Scroll fail hua."
    }

    private fun doType(text: String): String {
        val svc = UltronAccessibilityService.instance ?: return "Accessibility OFF hai."
        if (text.isBlank()) return "Kya type karna hai?"
        val ok = svc.doTypeText(text)
        appendLog(svc.snapshotElements())
        return if (ok) "Text type kar diya." else "Focused input field nahi mila."
    }

    private fun setTorch(on: Boolean): String {
        return try {
            val cm = getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull() ?: return "Torch/camera available nahi hai."
            cm.setTorchMode(cameraId, on)
            if (on) "Torch on kar diya." else "Torch off kar diya."
        } catch (e: Exception) {
            "Torch control failed: ${e.message?.take(100)}"
        }
    }

    private fun getBatteryStatusText(): String {
        val bm = getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
        val pct = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (pct >= 0) "Battery $pct% hai." else "Battery status unavailable."
    }

    // ---------------- Apps + YouTube ----------------
    private fun refreshInstalledApps() {
        thread {
            val pm = packageManager
            val i = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = pm.queryIntentActivities(i, 0)
            val apps = resolved.mapNotNull { ri ->
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                val pkg = ri.activityInfo?.packageName?.trim().orEmpty()
                if (label.isBlank() || pkg.isBlank()) null else AppInfo(label, pkg)
            }.distinctBy { it.packageName }.sortedBy { it.label.lowercase(Locale.getDefault()) }
            installedApps = apps
            runOnUiThread { appendLog("System: ${apps.size} apps indexed.") }
        }
    }

    private fun normalize(s: String): String = s.lowercase(Locale.getDefault())
        .replace(Regex("[^a-z0-9\\u0900-\\u097F ]"), " ")
        .replace(Regex("""\s+"""), " ").trim()

    private fun score(query: String, candidate: String): Int {
        val q = normalize(query); val c = normalize(candidate)
        if (q.isBlank() || c.isBlank()) return 0
        if (q == c) return 100
        if (c.contains(q) || q.contains(c)) return 90
        val qt = q.split(" ").filter { it.length > 1 }.toSet()
        val ct = c.split(" ").filter { it.length > 1 }.toSet()
        if (qt.isEmpty() || ct.isEmpty()) return 0
        val inter = qt.intersect(ct).size
        val union = qt.union(ct).size
        return if (union == 0) 0 else (inter * 100 / union)
    }

    private fun extractOpenAppName(raw: String): String? {
        val t = raw.trim()
        val m = Regex("""(?i)^(?:open|launch|kholo|chalao|start)\s+(.+)$""").find(t) ?: return null
        val name = m.groupValues[1].trim().replace(Regex("""(?i)\s+app$"""), "").trim()
        return name.ifBlank { null }
    }

    private fun openAppByName(requested: String): String {
        val aliases = mapOf(
            "yt" to "youtube", "you tube" to "youtube", "insta" to "instagram",
            "wp" to "whatsapp", "wa" to "whatsapp", "tg" to "telegram", "gpay" to "google pay"
        )
        val cleaned = requested.trim().replace(Regex("""(?i)^(open|launch|kholo|chalao|start)\s+"""), "")
        if (cleaned.isBlank()) return "Kaunsa app kholna hai?"
        val q = aliases[normalize(cleaned)] ?: normalize(cleaned)

        if (installedApps.isEmpty()) refreshInstalledApps()
        var best: AppInfo? = null
        var bestScore = -1
        for (app in installedApps) {
            val s = max(score(q, app.label), score(q, app.packageName.substringAfterLast('.')))
            if (s > bestScore) { bestScore = s; best = app }
        }
        val chosen = best
        if (chosen == null || bestScore < 40) return "Mujhe '$cleaned' app nahi mila."
        val launch = packageManager.getLaunchIntentForPackage(chosen.packageName) ?: return "${chosen.label} launch nahi ho paya."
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
            val m = p.find(t) ?: continue
            val q = m.groupValues[1]
                .replace(Regex("(?i)\\b(search|karo|kar do|dikhao|play|chalao|bajao|chala do|baja do|video|song|gaana|on|youtube)\\b"), " ")
                .replace(Regex("""\s+"""), " ").trim()
            if (q.isNotBlank() && !q.equals("youtube", true)) return q
        }
        return t.replace(Regex("(?i)\\b(youtube|search|karo|kar do|dikhao|play|chalao|bajao|pe|par|video|song|gaana)\\b"), " ")
            .replace(Regex("""\s+"""), " ").trim()
    }

    private fun openYouTubeSearch(query: String): String {
        val q = query.trim()
        if (q.isBlank()) return "YouTube par kya search karna hai?"
        val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.youtube").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            startActivity(intent)
            "YouTube par '$q' search kar raha hoon."
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "YouTube browser me '$q' search kar raha hoon."
            } catch (e: Exception) {
                "YouTube open nahi ho paya: ${e.message}"
            }
        }
    }

    private fun openYouTubeAndPlay(query: String): String {
        val q = query.trim()
        if (q.isBlank()) return "YouTube par kya chalana hai?"
        val msg = openYouTubeSearch(q)
        appendLog("System: $msg")
        val svc = UltronAccessibilityService.instance ?: return "$msg (Accessibility ON ho to main first video bhi play kar dunga.)"
        thread {
            try { Thread.sleep(2200) } catch (_: Exception) {}
            var tapped = svc.clickNodeByText("first video", 0)
            if (!tapped) tapped = svc.clickNodeByText(q, 0)
            if (!tapped) {
                val candidate = svc.snapshotElementsList(40).firstOrNull { e ->
                    e.clickable && e.centerY > 220 && e.label.isNotBlank() &&
                        !e.label.equals("search", true) && !e.label.equals("home", true) &&
                        !e.label.equals("shorts", true) && !e.label.equals("subscriptions", true)
                }
                if (candidate != null) tapped = svc.tapNormalized(candidate.centerX, candidate.centerY).ok
            }
            val result = if (tapped) "First video play kar raha hoon." else "Search results aa gaye, par first video auto-tap nahi hua."
            runOnUiThread { appendLog("Ultron: $result"); speak(result) }
        }
        return "$msg First result play karne ki koshish kar raha hoon."
    }

    // ---------------- TTS (natural, non-robotic as possible on device) ----------------
    override fun onInit(status: Int) {
        ttsReady = status == TextToSpeech.SUCCESS
        if (ttsReady) {
            tts?.language = Locale("en", "IN")
            applyTtsVoice()
        }
    }

    private fun applyTtsVoice() {
        val engine = tts ?: return
        val wantFemale = Prefs.isFemaleVoice(this)
        try {
            engine.setSpeechRate(0.98f)
            engine.setPitch(1.0f)
            val voices = engine.voices?.toList().orEmpty()
            val chosen = pickBestNaturalVoice(voices, wantFemale)
            if (chosen != null) {
                engine.voice = chosen
                try { engine.language = chosen.locale } catch (_: Exception) {}
            } else {
                // fallback locale preference: en-IN then hi-IN
                val enIn = Locale("en", "IN")
                val result = engine.setLanguage(enIn)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.language = Locale("hi", "IN")
                }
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
            val feats = (v.features?.joinToString(" ") ?: "").lowercase(Locale.getDefault())
            var s = 0
            if (lang == "en" && country == "in") s += 140
            if (lang == "hi" && (country == "in" || country.isBlank())) s += 120
            if (lang == "en") s += 40
            if (v.quality >= Voice.QUALITY_VERY_HIGH) s += 90 else if (v.quality >= Voice.QUALITY_HIGH) s += 60
            if (v.latency <= Voice.LATENCY_LOW) s += 10
            if (!v.isNetworkConnectionRequired) s += 0 else s += 25 // network voices often sound more natural
            if (name.contains(genderToken) || feats.contains(genderToken) || name.contains(if (wantFemale) "#female" else "#male")) s += 70
            if (name.contains(oppToken) || feats.contains(oppToken)) s -= 50
            if (name.contains("google")) s += 15
            if (name.contains("neural") || name.contains("wavenet") || name.contains("natural") || name.contains("network")) s += 30
            if (name.contains("legacy") || name.contains("espeak")) s -= 40
            if (!v.features.isNullOrEmpty() && !name.contains("legacy")) s += 5
            return s
        }
        return voices.maxByOrNull { score(it) }
    }

    private fun speak(text: String) {
        if (!ttsReady || text.isBlank()) return
        val clean = text.trim().take(450)
        try {
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "ultron-utt")
        } catch (_: Exception) {}
    }

    // ---------------- UI log ----------------
    private fun appendLog(line: String) {
        val ts = java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(java.util.Date())
        val prev = binding.logText.text?.toString().orEmpty()
        val next = if (prev.isBlank() || prev == "Ultron ready.") "[$ts] $line" else "$prev\n[$ts] $line"
        binding.logText.text = next.takeLast(12000)
        binding.logScroll.post { binding.logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }
}
