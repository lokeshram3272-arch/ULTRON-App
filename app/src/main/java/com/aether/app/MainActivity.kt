package com.aether.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import okhttp3.Call
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

// Pre-fill these placeholders once before building to auto-save permanently into SharedPreferences.
private const val DEFAULT_GEMINI_API_KEY = "PASTE_GEMINI_API_KEY_HERE"
private const val DEFAULT_ELEVENLABS_API_KEY = "PASTE_ELEVENLABS_API_KEY_HERE"
private const val DEFAULT_VOICE_ID = "PASTE_ELEVENLABS_VOICE_ID_HERE"

/**
 * Red Cybernetic HUD for Ultron featuring the high-res animated ultron.png portrait,
 * soft dark radial vignette, crimson aura glow, live ECG waveform, Vision/Pilot mode pills,
 * voice recognition, ElevenLabs/Android TTS, permanent SharedPreferences API storage,
 * and an on-demand slide-up chat sheet.
 */
class MainActivity : AppCompatActivity() {

    private enum class HudState {
        ONLINE,
        LISTENING,
        THINKING,
        SPEAKING
    }

    private lateinit var rootLayout: View
    private lateinit var hudBackdrop: AetherHudBackdropView
    private lateinit var tvHudTag: TextView
    private lateinit var tvHudTelemetry: TextView
    private lateinit var ultronAuraGlow: UltronAuraGlowView
    private lateinit var ivUltronFace: ImageView
    private lateinit var waveformView: AetherWaveformView
    private lateinit var statusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var tvCoreCaption: TextView

    private lateinit var pillVisionMode: View
    private lateinit var visionDot: View
    private lateinit var tvVisionMode: TextView
    private lateinit var pillPilotMode: View
    private lateinit var pilotDot: View
    private lateinit var tvPilotMode: TextView

    private lateinit var micGlowRing: View
    private lateinit var btnMic: ImageButton
    private lateinit var btnChatToggle: ImageButton
    private lateinit var btnSettings: ImageButton
    private lateinit var settingsAlertDot: View

    private lateinit var chatScrim: View
    private lateinit var chatSheetContainer: View
    private lateinit var chatSheetDragArea: View
    private lateinit var btnClearChat: ImageButton
    private lateinit var btnCloseChat: ImageButton
    private lateinit var recyclerChat: RecyclerView
    private lateinit var tvSheetEmptyHint: TextView
    private lateinit var inputContainer: View
    private lateinit var etMessage: EditText
    private lateinit var btnSend: ImageButton

    private val chatAdapter = ChatAdapter { showSettingsDialog() }
    private val messages = mutableListOf<ChatMessage>()
    private val conversationHistory = mutableListOf<ConversationTurn>()

    private lateinit var ttsManager: AetherTtsManager
    private var speechRecognizer: SpeechRecognizer? = null

    private var activeCall: Call? = null
    private var loadingMessageId: Long? = null
    private var isRequestInFlight = false
    private var isListening = false
    private var isChatSheetOpen = false
    private var isVisionMode = false
    private var isPilotMode = false
    private var currentHudState = HudState.ONLINE
    private var requestGeneration = 0L

    private var faceBreathingAnimator: ValueAnimator? = null
    private var micPulseAnimator: ObjectAnimator? = null
    private val faceColorMatrix = ColorMatrix()
    private var liveVoiceBoost = 0f

    private val telemetryHandler = Handler(Looper.getMainLooper())
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val telemetryRunnable = object : Runnable {
        override fun run() {
            updateEdgeTelemetry()
            telemetryHandler.postDelayed(this, TELEMETRY_INTERVAL_MS)
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startVoiceListening()
        } else {
            tvCoreCaption.text = "Microphone permission chahiye voice mode ke liye."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContentView(R.layout.activity_main)

        AetherPrefs.seedDefaultsIfProvided(
            context = this,
            defaultGeminiKey = DEFAULT_GEMINI_API_KEY,
            defaultElevenLabsKey = DEFAULT_ELEVENLABS_API_KEY,
            defaultVoiceId = DEFAULT_VOICE_ID
        )

        ttsManager = AetherTtsManager(this)

        bindViews()
        applyWindowInsets()
        setupRecyclerView()
        setupListeners()
        setupSheetSwipeDismiss()
        setupBackNavigation()
        updateModePillsUi()
        refreshSettingsAlertDot()
        applyCyberUiState(HudState.ONLINE)
    }

    override fun onResume() {
        super.onResume()
        telemetryHandler.removeCallbacks(telemetryRunnable)
        telemetryHandler.post(telemetryRunnable)
        startFaceAnimationForState(currentHudState)
    }

    override fun onPause() {
        telemetryHandler.removeCallbacks(telemetryRunnable)
        faceBreathingAnimator?.pause()
        super.onPause()
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
        hudBackdrop = findViewById(R.id.hudBackdrop)
        tvHudTag = findViewById(R.id.tvHudTag)
        tvHudTelemetry = findViewById(R.id.tvHudTelemetry)
        ultronAuraGlow = findViewById(R.id.ultronAuraGlow)
        ivUltronFace = findViewById(R.id.ivUltronFace)
        waveformView = findViewById(R.id.waveformView)
        statusDot = findViewById(R.id.statusDot)
        tvStatus = findViewById(R.id.tvStatus)
        tvCoreCaption = findViewById(R.id.tvCoreCaption)

        pillVisionMode = findViewById(R.id.pillVisionMode)
        visionDot = findViewById(R.id.visionDot)
        tvVisionMode = findViewById(R.id.tvVisionMode)
        pillPilotMode = findViewById(R.id.pillPilotMode)
        pilotDot = findViewById(R.id.pilotDot)
        tvPilotMode = findViewById(R.id.tvPilotMode)

        micGlowRing = findViewById(R.id.micGlowRing)
        btnMic = findViewById(R.id.btnMic)
        btnChatToggle = findViewById(R.id.btnChatToggle)
        btnSettings = findViewById(R.id.btnSettings)
        settingsAlertDot = findViewById(R.id.settingsAlertDot)

        chatScrim = findViewById(R.id.chatScrim)
        chatSheetContainer = findViewById(R.id.chatSheetContainer)
        chatSheetDragArea = findViewById(R.id.chatSheetDragArea)
        btnClearChat = findViewById(R.id.btnClearChat)
        btnCloseChat = findViewById(R.id.btnCloseChat)
        recyclerChat = findViewById(R.id.recyclerChat)
        tvSheetEmptyHint = findViewById(R.id.tvSheetEmptyHint)
        inputContainer = findViewById(R.id.inputContainer)
        etMessage = findViewById(R.id.etMessage)
        btnSend = findViewById(R.id.btnSend)
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { view, insets ->
            val barsAndKeyboard = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(
                barsAndKeyboard.left,
                barsAndKeyboard.top,
                barsAndKeyboard.right,
                barsAndKeyboard.bottom
            )
            if (isChatSheetOpen && insets.isVisible(WindowInsetsCompat.Type.ime()) && messages.isNotEmpty()) {
                recyclerChat.post { scrollToLatest() }
            }
            insets
        }
    }

    private fun setupRecyclerView() {
        recyclerChat.apply {
            layoutManager = LinearLayoutManager(this@MainActivity).apply {
                stackFromEnd = false
            }
            adapter = chatAdapter
            itemAnimator?.apply {
                changeDuration = 160L
                addDuration = 220L
                removeDuration = 150L
            }
        }
        updateEmptyHintVisibility()
    }

    private fun setupListeners() {
        ivUltronFace.setOnClickListener {
            if (isListening) {
                stopVoiceListening()
            } else if (!isRequestInFlight) {
                ttsManager.stop()
                applyCyberUiState(HudState.ONLINE)
            }
        }

        pillVisionMode.setOnClickListener {
            isVisionMode = !isVisionMode
            updateModePillsUi()
            tvCoreCaption.text = if (isVisionMode) {
                "VISION MODE: Active"
            } else {
                "VISION MODE: Standby"
            }
        }

        pillPilotMode.setOnClickListener {
            isPilotMode = !isPilotMode
            updateModePillsUi()
            tvCoreCaption.text = if (isPilotMode) {
                "PILOT MODE: Co-Pilot Ready"
            } else {
                "PILOT MODE: Standby"
            }
        }

        btnMic.setOnClickListener { onMicButtonClicked() }
        btnChatToggle.setOnClickListener { openChatSheet(focusInput = false) }
        btnCloseChat.setOnClickListener { closeChatSheet() }
        chatScrim.setOnClickListener { closeChatSheet() }
        btnSettings.setOnClickListener { showSettingsDialog() }
        btnClearChat.setOnClickListener { resetConversation() }

        etMessage.setOnFocusChangeListener { _, hasFocus ->
            inputContainer.setBackgroundResource(
                if (hasFocus) R.drawable.bg_input_dock_focused else R.drawable.bg_input_dock_idle
            )
        }

        btnSend.setOnClickListener {
            sendPrompt(etMessage.text?.toString().orEmpty(), clearInput = true, speakReply = true)
        }

        etMessage.setOnEditorActionListener { _, actionId, event ->
            val isSendAction = actionId == EditorInfo.IME_ACTION_SEND
            val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN &&
                !event.isShiftPressed
            if (isSendAction || isEnterKey) {
                sendPrompt(etMessage.text?.toString().orEmpty(), clearInput = true, speakReply = true)
                true
            } else {
                false
            }
        }
    }

    private fun startFaceAnimationForState(state: HudState) {
        faceBreathingAnimator?.cancel()
        val isActive = state != HudState.ONLINE
        val cycleDuration = when (state) {
            HudState.ONLINE -> 2800L
            HudState.LISTENING -> 1050L
            HudState.THINKING -> 820L
            HudState.SPEAKING -> 920L
        }

        faceBreathingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = cycleDuration
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val wave = (sin(anim.animatedFraction * 2.0 * PI) + 1.0).toFloat() * 0.5f
                val maxScaleExtra = if (isActive) 0.042f + liveVoiceBoost * 0.02f else 0.030f
                val scale = 1.0f + wave * maxScaleExtra
                ivUltronFace.scaleX = scale
                ivUltronFace.scaleY = scale

                if (isActive) {
                    val brightBoost = 0.06f + wave * 0.14f + liveVoiceBoost * 0.10f
                    faceColorMatrix.setScale(
                        1f + brightBoost,
                        1f + brightBoost * 0.25f,
                        1f + brightBoost * 0.18f,
                        1f
                    )
                    ivUltronFace.colorFilter = ColorMatrixColorFilter(faceColorMatrix)
                } else {
                    ivUltronFace.clearColorFilter()
                }
            }
            start()
        }
    }

    private fun updateModePillsUi() {
        applySingleModePill(
            pill = pillVisionMode,
            dot = visionDot,
            label = tvVisionMode,
            active = isVisionMode
        )
        applySingleModePill(
            pill = pillPilotMode,
            dot = pilotDot,
            label = tvPilotMode,
            active = isPilotMode
        )
    }

    private fun applySingleModePill(pill: View, dot: View, label: TextView, active: Boolean) {
        pill.setBackgroundResource(
            if (active) R.drawable.bg_mode_pill_active else R.drawable.bg_mode_pill_idle
        )
        dot.setBackgroundResource(
            if (active) R.drawable.bg_amber_dot else R.drawable.bg_status_dot
        )
        dot.alpha = if (active) 1f else 0.50f
        label.setTextColor(
            ContextCompat.getColor(
                this,
                if (active) R.color.aether_text_primary else R.color.aether_text_secondary
            )
        )
    }

    private fun updateEdgeTelemetry() {
        val timeText = clockFormat.format(Date())
        val batteryPct = readBatteryPercentage()
        val batText = if (batteryPct >= 0) "BAT $batteryPct%" else "BAT --%"
        tvHudTelemetry.text = "$timeText  •  $batText"
    }

    private fun readBatteryPercentage(): Int {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) {
            return (level * 100) / scale
        }
        val bm = getSystemService(BATTERY_SERVICE) as? BatteryManager
        return bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupSheetSwipeDismiss() {
        var downRawY = 0f
        var currentDeltaY = 0f

        chatSheetDragArea.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    currentDeltaY = 0f
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    currentDeltaY = (event.rawY - downRawY).coerceAtLeast(0f)
                    chatSheetContainer.translationY = currentDeltaY
                    val sheetHeight = chatSheetContainer.height.coerceAtLeast(1).toFloat()
                    chatScrim.alpha = (1f - (currentDeltaY / sheetHeight)).coerceIn(0f, 1f)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val threshold = chatSheetContainer.height * 0.22f
                    if (currentDeltaY > threshold) {
                        closeChatSheet()
                    } else {
                        chatSheetContainer.animate()
                            .translationY(0f)
                            .setDuration(200L)
                            .setInterpolator(DecelerateInterpolator())
                            .start()
                        chatScrim.animate().alpha(1f).setDuration(200L).start()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isChatSheetOpen) {
                    closeChatSheet()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun openChatSheet(focusInput: Boolean) {
        if (isChatSheetOpen) {
            if (focusInput) etMessage.requestFocus()
            return
        }
        isChatSheetOpen = true
        chatScrim.visibility = View.VISIBLE
        chatScrim.alpha = 0f
        chatScrim.animate().alpha(1f).setDuration(240L).start()

        chatSheetContainer.visibility = View.VISIBLE
        chatSheetContainer.post {
            val startOffset = chatSheetContainer.height.coerceAtLeast(resources.displayMetrics.heightPixels)
                .toFloat()
            chatSheetContainer.translationY = startOffset
            chatSheetContainer.animate()
                .translationY(0f)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    if (messages.isNotEmpty()) scrollToLatest()
                    if (focusInput) etMessage.requestFocus()
                }
                .start()
        }
    }

    private fun closeChatSheet() {
        if (!isChatSheetOpen) return
        isChatSheetOpen = false
        hideKeyboard()

        val targetOffset = chatSheetContainer.height.coerceAtLeast(resources.displayMetrics.heightPixels)
            .toFloat()
        chatScrim.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction { chatScrim.visibility = View.GONE }
            .start()

        chatSheetContainer.animate()
            .translationY(targetOffset)
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                chatSheetContainer.visibility = View.GONE
                chatSheetContainer.translationY = 0f
            }
            .start()
    }

    private fun hideKeyboard() {
        etMessage.clearFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(etMessage.windowToken, 0)
    }

    private fun onMicButtonClicked() {
        if (isListening) {
            stopVoiceListening()
            return
        }
        if (isRequestInFlight) {
            Toast.makeText(this, "Ultron soch raha hai...", Toast.LENGTH_SHORT).show()
            return
        }

        ttsManager.stop()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startVoiceListening()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun startVoiceListening() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            tvCoreCaption.text = "Is device par Speech Recognition service available nahi hai."
            openChatSheet(focusInput = true)
            return
        }

        ensureSpeechRecognizer()
        val recognizer = speechRecognizer ?: return

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        isListening = true
        applyCyberUiState(HudState.LISTENING)
        tvCoreCaption.text = getString(R.string.core_hint_listening)

        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            isListening = false
            applyCyberUiState(HudState.ONLINE)
            tvCoreCaption.text = "Mic start nahi ho saka: ${e.localizedMessage ?: "Error"}"
        }
    }

    private fun stopVoiceListening() {
        isListening = false
        liveVoiceBoost = 0f
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        if (!isRequestInFlight) {
            applyCyberUiState(HudState.ONLINE)
            tvCoreCaption.text = getString(R.string.core_hint_idle)
        }
    }

    private fun ensureSpeechRecognizer() {
        if (speechRecognizer != null) return
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (isListening) {
                        applyCyberUiState(HudState.LISTENING)
                    }
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    if (isListening) {
                        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        liveVoiceBoost = normalized
                        ultronAuraGlow.setVoiceAmplitude(normalized)
                        waveformView.setAudioAmplitude(normalized)
                    }
                }

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    liveVoiceBoost = 0f
                    ultronAuraGlow.setVoiceAmplitude(0f)
                    waveformView.setAudioAmplitude(0f)
                }

                override fun onError(error: Int) {
                    isListening = false
                    liveVoiceBoost = 0f
                    ultronAuraGlow.setVoiceAmplitude(0f)
                    waveformView.setAudioAmplitude(0f)
                    if (!isRequestInFlight) {
                        applyCyberUiState(HudState.ONLINE)
                        tvCoreCaption.text = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                "Kuch sunai nahi diya — dubara Mic tap karo."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                "Microphone permission required hai."
                            SpeechRecognizer.ERROR_NETWORK,
                            SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                "Speech recognition network error. Phir try karo."
                            else -> getString(R.string.core_hint_idle)
                        }
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    liveVoiceBoost = 0f
                    ultronAuraGlow.setVoiceAmplitude(0f)
                    waveformView.setAudioAmplitude(0f)
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val spoken = matches?.firstOrNull()?.trim().orEmpty()
                    if (spoken.isBlank()) {
                        applyCyberUiState(HudState.ONLINE)
                        tvCoreCaption.text = getString(R.string.core_hint_idle)
                        return
                    }
                    handleVoiceTranscript(spoken)
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        ?.trim()
                        .orEmpty()
                    if (partial.isNotBlank() && isListening) {
                        tvCoreCaption.text = "\"$partial\""
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }
    }

    private fun handleVoiceTranscript(spokenText: String) {
        val normalized = spokenText.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()

        if (isOpenChatVoiceCommand(normalized)) {
            openChatSheet(focusInput = false)
            applyCyberUiState(HudState.ONLINE)
            tvCoreCaption.text = "Chat box open kar diya."
            return
        }

        if (isCloseChatVoiceCommand(normalized)) {
            closeChatSheet()
            applyCyberUiState(HudState.ONLINE)
            tvCoreCaption.text = "Chat box band kar diya."
            return
        }

        tvCoreCaption.text = "\"$spokenText\""
        sendPrompt(spokenText, clearInput = false, speakReply = true)
    }

    private fun isOpenChatVoiceCommand(normalized: String): Boolean {
        return normalized.contains("chat box open karo") ||
            normalized.contains("chat kholo") ||
            normalized.contains("open chat") ||
            normalized.contains("chat box kholo")
    }

    private fun isCloseChatVoiceCommand(normalized: String): Boolean {
        return normalized.contains("chat band karo") ||
            normalized.contains("close chat") ||
            normalized.contains("chat close karo")
    }

    private fun resetConversation() {
        requestGeneration++
        activeCall?.cancel()
        activeCall = null
        loadingMessageId = null
        ttsManager.stop()
        messages.clear()
        conversationHistory.clear()
        chatAdapter.resetAnimations()
        chatAdapter.submitList(emptyList())
        updateEmptyHintVisibility()
        setThinkingState(false)
        tvCoreCaption.text = getString(R.string.core_hint_idle)
    }

    private fun sendPrompt(rawPrompt: String, clearInput: Boolean, speakReply: Boolean) {
        if (isRequestInFlight) return

        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return

        if (clearInput) {
            etMessage.setText("")
        }

        ttsManager.stop()
        messages.add(
            ChatMessage(
                id = ChatMessage.nextId(),
                sender = ChatMessage.Sender.USER,
                text = prompt
            )
        )
        updateEmptyHintVisibility()

        val geminiKey = AetherPrefs.getGeminiKey(this)
        if (geminiKey.isBlank()) {
            val missingMsg =
                "Gemini API key abhi saved nahi hai.\nSettings icon par tap karke apni API key save karo."
            messages.add(
                ChatMessage(
                    id = ChatMessage.nextId(),
                    sender = ChatMessage.Sender.ERROR,
                    text = missingMsg,
                    actionOpenSettings = true
                )
            )
            submitChatList(scrollToBottom = isChatSheetOpen)
            tvCoreCaption.text = "Settings me Gemini API key add karo."
            if (!isChatSheetOpen) {
                showSettingsDialog()
            }
            return
        }

        val thinkingId = ChatMessage.nextId()
        loadingMessageId = thinkingId
        messages.add(
            ChatMessage(
                id = thinkingId,
                sender = ChatMessage.Sender.LOADING,
                text = getString(R.string.thinking_text)
            )
        )

        val currentGeneration = ++requestGeneration
        setThinkingState(true)
        submitChatList(scrollToBottom = isChatSheetOpen)

        GeminiClient.sendMessage(
            context = applicationContext,
            apiKey = geminiKey,
            history = conversationHistory,
            userMessage = prompt,
            visionModeActive = isVisionMode,
            pilotModeActive = isPilotMode,
            onCallCreated = { call ->
                if (currentGeneration == requestGeneration && !isFinishing && !isDestroyed) {
                    activeCall = call
                } else {
                    call.cancel()
                }
            },
            onSuccess = { reply ->
                if (currentGeneration != requestGeneration || isFinishing || isDestroyed) return@sendMessage
                activeCall = null
                removeLoadingIndicator()
                setThinkingState(false)

                conversationHistory.add(ConversationTurn(role = "user", text = prompt))
                conversationHistory.add(ConversationTurn(role = "model", text = reply))
                trimHistoryIfNeeded()

                messages.add(
                    ChatMessage(
                        id = ChatMessage.nextId(),
                        sender = ChatMessage.Sender.BOT,
                        text = reply
                    )
                )
                submitChatList(scrollToBottom = isChatSheetOpen)
                tvCoreCaption.text = reply

                if (speakReply) {
                    speakReplyOutLoud(reply)
                }
            },
            onError = { errorText, isMissingKey ->
                if (currentGeneration != requestGeneration || isFinishing || isDestroyed) return@sendMessage
                activeCall = null
                removeLoadingIndicator()
                setThinkingState(false)

                messages.add(
                    ChatMessage(
                        id = ChatMessage.nextId(),
                        sender = ChatMessage.Sender.ERROR,
                        text = errorText,
                        actionOpenSettings = isMissingKey
                    )
                )
                submitChatList(scrollToBottom = isChatSheetOpen)
                tvCoreCaption.text = errorText.lineSequence().firstOrNull().orEmpty()
            }
        )
    }

    private fun speakReplyOutLoud(reply: String) {
        val elevenKey = AetherPrefs.getElevenLabsKey(this)
        val voiceId = AetherPrefs.getVoiceId(this)
        ttsManager.speak(
            text = reply,
            elevenLabsApiKey = elevenKey,
            voiceId = voiceId,
            onStart = {
                if (!isFinishing && !isDestroyed && !isListening && !isRequestInFlight) {
                    applyCyberUiState(HudState.SPEAKING)
                }
            },
            onFinished = {
                if (!isFinishing && !isDestroyed && !isListening && !isRequestInFlight) {
                    applyCyberUiState(HudState.ONLINE)
                }
            }
        )
    }

    private fun showSettingsDialog() {
        val dialog = Dialog(this, R.style.Theme_Aether_Dialog)
        dialog.setContentView(R.layout.dialog_settings)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                (resources.displayMetrics.widthPixels * 0.90f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val tvKeyStatus = dialog.findViewById<TextView>(R.id.tvKeyStatus)
        val etGeminiKey = dialog.findViewById<EditText>(R.id.etGeminiKey)
        val etElevenLabsKey = dialog.findViewById<EditText>(R.id.etElevenLabsKey)
        val etVoiceId = dialog.findViewById<EditText>(R.id.etVoiceId)
        val btnClearKeys = dialog.findViewById<TextView>(R.id.btnClearKeys)
        val btnCancel = dialog.findViewById<TextView>(R.id.btnCancelSettings)
        val btnSave = dialog.findViewById<TextView>(R.id.btnSaveKeys)

        val savedGemini = AetherPrefs.getGeminiKey(this)
        val savedEleven = AetherPrefs.getElevenLabsKey(this)
        val savedVoice = AetherPrefs.getVoiceId(this)

        etGeminiKey.setText(savedGemini)
        etElevenLabsKey.setText(savedEleven)
        etVoiceId.setText(savedVoice)

        tvKeyStatus.text = getString(
            R.string.settings_status_line,
            AetherPrefs.maskValue(savedGemini),
            if (AetherPrefs.hasElevenLabsConfig(this)) "Active" else "Android TTS fallback"
        )

        btnClearKeys.setOnClickListener {
            AetherPrefs.clearAll(this)
            refreshSettingsAlertDot()
            Toast.makeText(this, "Saved keys cleared.", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnSave.setOnClickListener {
            val gemini = etGeminiKey.text?.toString()?.trim().orEmpty()
            val eleven = etElevenLabsKey.text?.toString()?.trim().orEmpty()
            val voice = etVoiceId.text?.toString()?.trim().orEmpty()

            if (gemini.isBlank()) {
                Toast.makeText(this, "Gemini API key paste karo.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            AetherPrefs.saveAll(this, gemini, eleven, voice)
            refreshSettingsAlertDot()
            tvCoreCaption.text = getString(R.string.core_hint_idle)
            Toast.makeText(this, "Settings permanently saved!", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun refreshSettingsAlertDot() {
        settingsAlertDot.visibility = if (AetherPrefs.hasGeminiKey(this)) View.GONE else View.VISIBLE
    }

    private fun removeLoadingIndicator() {
        val targetId = loadingMessageId ?: return
        messages.removeAll { it.id == targetId }
        loadingMessageId = null
    }

    private fun setThinkingState(thinking: Boolean) {
        isRequestInFlight = thinking
        btnSend.isEnabled = !thinking
        btnSend.alpha = if (thinking) 0.45f else 1f
        if (thinking) {
            applyCyberUiState(HudState.THINKING)
        } else if (!isListening) {
            applyCyberUiState(HudState.ONLINE)
        }
    }

    private fun applyCyberUiState(state: HudState) {
        currentHudState = state
        val isActive = state != HudState.ONLINE
        val isSpeaking = state == HudState.SPEAKING

        ultronAuraGlow.setActive(isActive)
        hudBackdrop.setActiveIntensity(isActive)
        waveformView.setMode(active = isActive, speaking = isSpeaking)
        startFaceAnimationForState(state)

        statusDot.setBackgroundResource(
            if (isActive) R.drawable.bg_amber_dot else R.drawable.bg_status_dot
        )
        tvStatus.setTextColor(
            ContextCompat.getColor(
                this,
                if (isActive) R.color.aether_amber else R.color.aether_scarlet
            )
        )
        tvStatus.setText(
            when (state) {
                HudState.ONLINE -> R.string.status_online
                HudState.LISTENING -> R.string.status_listening
                HudState.THINKING -> R.string.status_thinking
                HudState.SPEAKING -> R.string.status_speaking
            }
        )
        tvHudTag.setText(
            when (state) {
                HudState.ONLINE -> R.string.hud_tag_online
                HudState.LISTENING -> R.string.hud_tag_listening
                HudState.THINKING -> R.string.hud_tag_thinking
                HudState.SPEAKING -> R.string.hud_tag_speaking
            }
        )

        btnMic.setBackgroundResource(if (isActive) R.drawable.bg_mic_active else R.drawable.bg_mic_red)
        micGlowRing.setBackgroundResource(
            if (isActive) R.drawable.bg_mic_glow_active else R.drawable.bg_mic_glow_red
        )
        startMicPulseAnimation(fast = isActive)
    }

    private fun startMicPulseAnimation(fast: Boolean) {
        micPulseAnimator?.cancel()
        micPulseAnimator = ObjectAnimator.ofFloat(micGlowRing, View.ALPHA, 0.36f, 0.96f).apply {
            duration = if (fast) 620L else 1700L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun trimHistoryIfNeeded() {
        while (conversationHistory.size > MAX_HISTORY_TURNS && conversationHistory.size >= 2) {
            conversationHistory.removeAt(0)
            conversationHistory.removeAt(0)
        }
    }

    private fun updateEmptyHintVisibility() {
        tvSheetEmptyHint.visibility = if (messages.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun submitChatList(scrollToBottom: Boolean) {
        updateEmptyHintVisibility()
        chatAdapter.submitList(messages.toList()) {
            if (scrollToBottom) {
                scrollToLatest()
            }
        }
    }

    private fun scrollToLatest() {
        val lastIndex = messages.lastIndex
        if (lastIndex >= 0) {
            recyclerChat.smoothScrollToPosition(lastIndex)
        }
    }

    override fun onDestroy() {
        telemetryHandler.removeCallbacks(telemetryRunnable)
        activeCall?.cancel()
        activeCall = null
        faceBreathingAnimator?.cancel()
        micPulseAnimator?.cancel()
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        ttsManager.release()
        super.onDestroy()
    }

    private companion object {
        const val MAX_HISTORY_TURNS = 20
        const val TELEMETRY_INTERVAL_MS = 15_000L
    }
}
