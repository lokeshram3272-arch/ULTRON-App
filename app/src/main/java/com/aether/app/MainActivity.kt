package com.aether.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.telephony.TelephonyManager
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
import org.json.JSONArray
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
 * soft dark radial vignette, crimson aura glow, live ECG waveform, Vision/Pilot/Data pills,
 * strict one-shot Push-to-Talk voice recognition, ElevenLabs/Android TTS, permanent
 * SharedPreferences API storage, an on-demand slide-up chat sheet, and a full-screen
 * real-time Telemetry / Analytics Canvas dashboard.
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
    private lateinit var tvHeardDebug: TextView

    private lateinit var pillVisionMode: View
    private lateinit var visionDot: View
    private lateinit var tvVisionMode: TextView
    private lateinit var pillPilotMode: View
    private lateinit var pilotDot: View
    private lateinit var tvPilotMode: TextView
    private lateinit var pillDataMode: View
    private lateinit var dataDot: View
    private lateinit var tvDataMode: TextView
    private lateinit var telemetryOverlay: View
    private lateinit var telemetryHudView: TelemetryHudView
    private lateinit var btnCloseTelemetry: ImageButton

    private lateinit var micGlowRing: View
    private lateinit var btnMic: ImageButton
    private lateinit var sessionControls: View
    private lateinit var btnMute: ImageButton
    private lateinit var btnEndSession: ImageButton
    private lateinit var btnMinimize: ImageButton
    private lateinit var tvMuteLabel: TextView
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

    private var loadingMessageId: Long? = null
    private var isRequestInFlight = false
    private var isListening = false
    private var isChatSheetOpen = false
    private var isVisionMode = false
    private var isPilotMode = false
    private var currentHudState = HudState.ONLINE
    private var serviceReceiverRegistered = false
    private var isActivityVisible = false
    private var isSessionActive = false
    private var isMuted = false
    private var isTelemetryOpen = false
    private var lastCpuStat: LongArray? = null

    private var faceBreathingAnimator: ValueAnimator? = null
    private var micPulseAnimator: ObjectAnimator? = null
    private val faceColorMatrix = ColorMatrix()
    private var liveVoiceBoost = 0f

    private val telemetryHandler = Handler(Looper.getMainLooper())
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val clockSecondsFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val telemetryRunnable = object : Runnable {
        override fun run() {
            updateEdgeTelemetry()
            telemetryHandler.postDelayed(this, TELEMETRY_INTERVAL_MS)
        }
    }
    private val hudMetricsRunnable = object : Runnable {
        override fun run() {
            if (!isTelemetryOpen || isFinishing || isDestroyed) return
            refreshTelemetryMetrics()
            telemetryHandler.postDelayed(this, HUD_METRICS_INTERVAL_MS)
        }
    }

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != UltronVoiceService.ACTION_STATE || isFinishing || isDestroyed) return
            handleServiceBroadcast(intent)
        }
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            ensureVoiceService()
            sendToService(UltronVoiceService.ACTION_START_SESSION)
            showSessionControls(true)
        } else {
            tvCoreCaption.text = "Microphone permission chahiye voice session ke liye."
            showHeardDebug("Mic permission missing — allow RECORD_AUDIO")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Foreground service works either way; user may enable notifications later. */ }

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

        bindViews()
        applyWindowInsets()
        setupRecyclerView()
        setupListeners()
        setupSheetSwipeDismiss()
        setupBackNavigation()
        updateModePillsUi()
        refreshSettingsAlertDot()
        applyCyberUiState(HudState.ONLINE)
        showSessionControls(false)
        showHeardDebug("")
        // Strict Push-to-Talk: mic opens ONLY when user taps the Mic button.
    }

    override fun onStart() {
        super.onStart()
        isActivityVisible = true
        registerServiceReceiver()
        sendToService(UltronVoiceService.ACTION_SYNC)
    }

    override fun onStop() {
        isActivityVisible = false
        unregisterServiceReceiver()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        telemetryHandler.removeCallbacks(telemetryRunnable)
        telemetryHandler.post(telemetryRunnable)
        startFaceAnimationForState(currentHudState)
        if (isTelemetryOpen) startTelemetryUpdates()
        if (hasMicPermission()) {
            // Sync UI state only; never start the service or open the mic on launch.
            sendToService(UltronVoiceService.ACTION_SYNC)
        }
    }

    override fun onPause() {
        telemetryHandler.removeCallbacks(telemetryRunnable)
        stopTelemetryUpdates()
        faceBreathingAnimator?.pause()
        super.onPause()
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun syncModesToService() {
        sendToService(UltronVoiceService.ACTION_SET_MODES) { intent ->
            intent.putExtra(UltronVoiceService.EXTRA_VISION, isVisionMode)
                .putExtra(UltronVoiceService.EXTRA_PILOT, isPilotMode)
        }
    }

    private fun ensureVoiceService() {
        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        UltronVoiceService.start(this)
    }

    private fun sendToService(action: String, builder: (Intent) -> Unit = {}) {
        if (!hasMicPermission()) return
        UltronVoiceService.sendAction(this, action, builder)
    }

    private fun registerServiceReceiver() {
        if (serviceReceiverRegistered) return
        ContextCompat.registerReceiver(
            this,
            serviceReceiver,
            IntentFilter(UltronVoiceService.ACTION_STATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        serviceReceiverRegistered = true
    }

    private fun unregisterServiceReceiver() {
        if (!serviceReceiverRegistered) return
        unregisterReceiver(serviceReceiver)
        serviceReceiverRegistered = false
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
        tvHeardDebug = findViewById(R.id.tvHeardDebug)

        pillVisionMode = findViewById(R.id.pillVisionMode)
        visionDot = findViewById(R.id.visionDot)
        tvVisionMode = findViewById(R.id.tvVisionMode)
        pillPilotMode = findViewById(R.id.pillPilotMode)
        pilotDot = findViewById(R.id.pilotDot)
        tvPilotMode = findViewById(R.id.tvPilotMode)
        pillDataMode = findViewById(R.id.pillDataMode)
        dataDot = findViewById(R.id.dataDot)
        tvDataMode = findViewById(R.id.tvDataMode)
        telemetryOverlay = findViewById(R.id.telemetryOverlay)
        telemetryHudView = findViewById(R.id.telemetryHudView)
        btnCloseTelemetry = findViewById(R.id.btnCloseTelemetry)

        micGlowRing = findViewById(R.id.micGlowRing)
        btnMic = findViewById(R.id.btnMic)
        sessionControls = findViewById(R.id.sessionControls)
        btnMute = findViewById(R.id.btnMute)
        btnEndSession = findViewById(R.id.btnEndSession)
        btnMinimize = findViewById(R.id.btnMinimize)
        tvMuteLabel = findViewById(R.id.tvMuteLabel)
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
        ivUltronFace.setOnClickListener { onMicButtonClicked() }

        pillVisionMode.setOnClickListener {
            isVisionMode = !isVisionMode
            updateModePillsUi()
            syncModesToService()
            tvCoreCaption.text = if (isVisionMode) {
                "VISION MODE: Active"
            } else {
                "VISION MODE: Standby"
            }
        }

        pillPilotMode.setOnClickListener {
            isPilotMode = !isPilotMode
            updateModePillsUi()
            syncModesToService()
            tvCoreCaption.text = if (isPilotMode) {
                "PILOT MODE: Co-Pilot Ready"
            } else {
                "PILOT MODE: Standby"
            }
        }

        pillDataMode.setOnClickListener {
            if (isTelemetryOpen) closeTelemetry() else openTelemetry()
        }
        btnCloseTelemetry.setOnClickListener { closeTelemetry() }

        btnMic.setOnClickListener { onMicButtonClicked() }
        btnChatToggle.setOnClickListener { openChatSheet(focusInput = false) }
        btnCloseChat.setOnClickListener { closeChatSheet() }
        chatScrim.setOnClickListener { closeChatSheet() }
        btnSettings.setOnClickListener { showSettingsDialog() }
        btnClearChat.setOnClickListener { resetConversation() }

        btnMute.setOnClickListener { onMuteClicked() }
        btnEndSession.setOnClickListener { onEndSessionClicked() }
        btnMinimize.setOnClickListener { minimizeSession() }

        etMessage.setOnFocusChangeListener { _, hasFocus ->
            inputContainer.setBackgroundResource(
                if (hasFocus) R.drawable.bg_input_dock_focused else R.drawable.bg_input_dock_idle
            )
        }

        btnSend.setOnClickListener {
            sendPrompt(etMessage.text?.toString().orEmpty(), clearInput = true)
        }

        etMessage.setOnEditorActionListener { _, actionId, event ->
            val isSendAction = actionId == EditorInfo.IME_ACTION_SEND
            val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN &&
                !event.isShiftPressed
            if (isSendAction || isEnterKey) {
                sendPrompt(etMessage.text?.toString().orEmpty(), clearInput = true)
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
        applySingleModePill(
            pill = pillDataMode,
            dot = dataDot,
            label = tvDataMode,
            active = isTelemetryOpen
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

    // ---------------- Telemetry HUD mode ----------------

    private fun openTelemetry() {
        if (isTelemetryOpen) return
        isTelemetryOpen = true
        telemetryOverlay.visibility = View.VISIBLE
        telemetryOverlay.alpha = 0f
        telemetryOverlay.animate().alpha(1f).setDuration(180L).start()
        updateModePillsUi()
        telemetryHudView.setVoiceState(stateLabelFor(currentHudState), liveVoiceBoost)
        startTelemetryUpdates()
    }

    private fun closeTelemetry() {
        if (!isTelemetryOpen) return
        isTelemetryOpen = false
        stopTelemetryUpdates()
        updateModePillsUi()
        telemetryOverlay.animate()
            .alpha(0f)
            .setDuration(160L)
            .withEndAction { if (!isTelemetryOpen) telemetryOverlay.visibility = View.GONE }
            .start()
    }

    private fun startTelemetryUpdates() {
        telemetryHandler.removeCallbacks(hudMetricsRunnable)
        telemetryHudView.setActive(true)
        refreshTelemetryMetrics()
        telemetryHandler.post(hudMetricsRunnable)
    }

    private fun stopTelemetryUpdates() {
        telemetryHandler.removeCallbacks(hudMetricsRunnable)
        telemetryHudView.setActive(false)
    }

    private fun stateLabelFor(state: HudState): String = when (state) {
        HudState.ONLINE -> "SYSTEM ONLINE"
        HudState.LISTENING -> "LISTENING..."
        HudState.THINKING -> "THINKING..."
        HudState.SPEAKING -> "SPEAKING..."
    }

    private fun refreshTelemetryMetrics() {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batteryPct = readBatteryPercentage()
        val charging = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ==
            BatteryManager.BATTERY_STATUS_CHARGING

        val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        try { am?.getMemoryInfo(memInfo) } catch (_: Exception) {}
        val totalMem = memInfo.totalMem.coerceAtLeast(1L)
        val availMem = memInfo.availMem.coerceAtLeast(0L)
        val ramUsedPct = ((totalMem - availMem) * 100 / totalMem).toInt().coerceIn(0, 100)
        val mb = 1024L * 1024L
        val ramText = "${(totalMem - availMem) / mb} / ${totalMem / mb} MB"

        val statFs = try { StatFs(Environment.getDataDirectory().path) } catch (_: Exception) { null }
        val storageTotal = statFs?.let { it.blockCountLong * it.blockSizeLong } ?: 0L
        val storageAvail = statFs?.let { it.availableBlocksLong * it.blockSizeLong } ?: 0L
        val storageUsedPct = if (storageTotal > 0L)
            ((storageTotal - storageAvail) * 100 / storageTotal).toInt().coerceIn(0, 100) else 0
        val gb = 1_000_000_000.0
        val storageText = if (storageTotal > 0L)
            "%.1f / %.1f GB".format(Locale.ROOT, (storageTotal - storageAvail) / gb, storageTotal / gb)
        else "-- / -- GB"

        val network = readNetworkLabel()
        val signalPct = readSignalPercent()
        val cpu = readCpuLoad().let { measured ->
            if (measured >= 0) measured else when (currentHudState) {
                HudState.ONLINE -> 12
                HudState.LISTENING -> 24
                HudState.THINKING -> 38
                HudState.SPEAKING -> 31
            }
        }

        telemetryHudView.setMetrics(
            TelemetryHudView.Metrics(
                clock = clockSecondsFormat.format(Date()),
                batteryPct = batteryPct,
                batteryCharging = charging,
                ramUsedPct = ramUsedPct,
                ramText = ramText,
                storageUsedPct = storageUsedPct,
                storageText = storageText,
                network = network,
                cpuPct = cpu,
                signalPct = signalPct
            )
        )
    }

    private fun readNetworkLabel(): String {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "OFFLINE"
        val nc = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return "OFFLINE"
        return when {
            nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
            nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                val tm = getSystemService(TELEPHONY_SERVICE) as? TelephonyManager
                val type = try { tm?.networkType } catch (_: Exception) { -1 }
                when (type) {
                    TelephonyManager.NETWORK_TYPE_NR -> "5G"
                    TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
                    TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
                    TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
                    TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                    TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                    else -> "MOBILE"
                }
            }
            else -> "ONLINE"
        }
    }

    private fun readSignalPercent(): Int {
        if (Build.VERSION.SDK_INT < 32) return 65
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return 65
        val nc = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return 0
        // getSignalLevel() was added in API 32; access reflectively for SDK compatibility.
        val dbm = try {
            (NetworkCapabilities::class.java.getMethod("getSignalLevel").invoke(nc) as? Int) ?: return 65
        } catch (_: Exception) {
            return 65
        }
        if (dbm !in -130..-30) return 65
        return ((dbm + 120) * 100 / 70).coerceIn(5, 100)
    }

    /** Real CPU load from /proc/stat delta (sampled at 1 Hz only while HUD is visible). */
    private fun readCpuLoad(): Int {
        val line = try {
            java.io.File("/proc/stat").bufferedReader().use { it.readLine() }
        } catch (_: Exception) {
            return -1
        } ?: return -1
        val values = line.split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        if (values.size < 5) return -1
        val total = values.sum()
        val idle = values[3] + values[4]
        val prev = lastCpuStat
        lastCpuStat = longArrayOf(total, idle)
        if (prev == null || total <= prev[0]) return -1
        val totalDelta = total - prev[0]
        val idleDelta = idle - prev[1]
        return (100.0 * (totalDelta - idleDelta) / totalDelta).toInt().coerceIn(0, 100)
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
                } else if (isTelemetryOpen) {
                    closeTelemetry()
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
        if (!hasMicPermission()) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        ensureVoiceService()
        if (isSessionActive) {
            // Push-to-Talk: tapping Mic again stops the active turn cleanly.
            sendToService(UltronVoiceService.ACTION_END_SESSION)
            showSessionControls(false)
        } else {
            // Mic opens ONLY for this one utterance; closes when Ultron finishes replying.
            sendToService(UltronVoiceService.ACTION_START_SESSION)
            showSessionControls(true)
        }
    }

    private fun onMuteClicked() {
        if (!isSessionActive) return
        // Cancel the active turn and release the mic immediately (no auto-restart).
        sendToService(UltronVoiceService.ACTION_MUTE)
        showSessionControls(false)
    }

    private fun onEndSessionClicked() {
        sendToService(UltronVoiceService.ACTION_END_SESSION)
        isSessionActive = false
        isMuted = false
        showSessionControls(false)
        applyCyberUiState(HudState.ONLINE)
        tvCoreCaption.text = getString(R.string.core_hint_idle)
        showHeardDebug("")
    }

    private fun showHeardDebug(text: String) {
        tvHeardDebug.text = text
        tvHeardDebug.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
    }

    private fun minimizeSession() {
        // Keep UltronVoiceService alive (foreground microphone service) and return
        // to the other app. No focus stealing; notification allows return/stop.
        moveTaskToBack(true)
    }

    private fun showSessionControls(show: Boolean) {
        sessionControls.visibility = if (show) View.VISIBLE else View.GONE
        updateMuteUi()
    }

    private fun updateMuteUi() {
        val icon = if (isMuted) R.drawable.ic_mic_off else R.drawable.ic_mic
        btnMute.setImageResource(icon)
        tvMuteLabel.text = if (isMuted) "Unmute" else "Mute"
        btnMute.alpha = if (isMuted) 0.72f else 1f
    }

    private fun handleServiceBroadcast(intent: Intent) {
        intent.getStringExtra(UltronVoiceService.EXTRA_DEBUG_HEARD)?.let { heard ->
            showHeardDebug(heard)
        }
        if (intent.hasExtra(UltronVoiceService.EXTRA_SESSION_ACTIVE)) {
            isSessionActive = intent.getBooleanExtra(UltronVoiceService.EXTRA_SESSION_ACTIVE, isSessionActive)
            showSessionControls(isSessionActive)
        }
        if (intent.hasExtra(UltronVoiceService.EXTRA_MUTED)) {
            isMuted = intent.getBooleanExtra(UltronVoiceService.EXTRA_MUTED, isMuted)
            updateMuteUi()
        }
        intent.getStringExtra(UltronVoiceService.EXTRA_PARTIAL)?.let { partial ->
            if (partial.isNotBlank()) {
                tvCoreCaption.text = "\"$partial\""
            }
        }
        intent.getStringExtra(UltronVoiceService.EXTRA_TRANSCRIPT)?.let { spoken ->
            if (spoken.isNotBlank()) tvCoreCaption.text = "\"$spoken\""
        }
        if (intent.hasExtra(UltronVoiceService.EXTRA_AMPLITUDE)) {
            val amplitude = intent.getFloatExtra(UltronVoiceService.EXTRA_AMPLITUDE, 0f)
            liveVoiceBoost = amplitude
            ultronAuraGlow.setVoiceAmplitude(amplitude)
            waveformView.setAudioAmplitude(amplitude)
            telemetryHudView.setVoiceState(stateLabelFor(currentHudState), amplitude)
        }
        if (isActivityVisible) {
            intent.getStringExtra(UltronVoiceService.EXTRA_UI_COMMAND)?.let { command ->
                when (command) {
                    UltronVoiceService.UI_OPEN_CHAT -> {
                        openChatSheet(focusInput = false)
                        tvCoreCaption.text = "Chat box open kar diya."
                    }
                    UltronVoiceService.UI_CLOSE_CHAT -> {
                        closeChatSheet()
                        tvCoreCaption.text = "Chat box band kar diya."
                    }
                }
            }
        }
        intent.getStringExtra(UltronVoiceService.EXTRA_USER_MESSAGE)?.let { text ->
            appendChatMessage(ChatMessage.Sender.USER, text)
        }
        intent.getStringExtra(UltronVoiceService.EXTRA_BOT_REPLY)?.let { text ->
            removeLoadingIndicator()
            appendChatMessage(ChatMessage.Sender.BOT, text)
            tvCoreCaption.text = text
        }
        intent.getStringExtra(UltronVoiceService.EXTRA_ERROR)?.let { text ->
            removeLoadingIndicator()
            val openSettings = intent.getBooleanExtra(
                UltronVoiceService.EXTRA_OPEN_SETTINGS,
                false
            )
            appendChatMessage(ChatMessage.Sender.ERROR, text, openSettings)
            tvCoreCaption.text = text.lineSequence().firstOrNull().orEmpty()
            if (openSettings && isActivityVisible && !isChatSheetOpen) showSettingsDialog()
        }
        intent.getStringExtra(UltronVoiceService.EXTRA_CHAT_SNAPSHOT)?.let { snapshot ->
            applyChatSnapshot(snapshot)
        }
        if (intent.hasExtra(UltronVoiceService.EXTRA_STATE)) {
            val state = intent.getStringExtra(UltronVoiceService.EXTRA_STATE).orEmpty()
            when (state) {
                UltronVoiceService.STATE_LISTENING -> {
                    isListening = true
                    isRequestInFlight = false
                    removeLoadingIndicator()
                    applyCyberUiState(HudState.LISTENING)
                }
                UltronVoiceService.STATE_THINKING -> {
                    isListening = false
                    setThinkingState(true)
                    showLoadingIndicator()
                }
                UltronVoiceService.STATE_SPEAKING -> {
                    isListening = false
                    setThinkingState(false)
                    removeLoadingIndicator()
                    applyCyberUiState(HudState.SPEAKING)
                }
                UltronVoiceService.STATE_ONLINE -> {
                    isListening = false
                    setThinkingState(false)
                    removeLoadingIndicator()
                    applyCyberUiState(HudState.ONLINE)
                }
            }
        }
        intent.getStringExtra(UltronVoiceService.EXTRA_CAPTION)?.let { caption ->
            if (caption.isNotBlank() && currentHudState != HudState.THINKING) {
                tvCoreCaption.text = caption
            }
        }
        telemetryHudView.setVoiceState(stateLabelFor(currentHudState), liveVoiceBoost)
        if (intent.hasExtra(UltronVoiceService.EXTRA_VISION)) {
            isVisionMode = intent.getBooleanExtra(UltronVoiceService.EXTRA_VISION, isVisionMode)
            updateModePillsUi()
        }
        if (intent.hasExtra(UltronVoiceService.EXTRA_PILOT)) {
            isPilotMode = intent.getBooleanExtra(UltronVoiceService.EXTRA_PILOT, isPilotMode)
            updateModePillsUi()
        }
    }

    private fun appendChatMessage(
        sender: ChatMessage.Sender,
        text: String,
        openSettings: Boolean = false
    ) {
        messages.add(
            ChatMessage(
                id = ChatMessage.nextId(),
                sender = sender,
                text = text,
                actionOpenSettings = openSettings
            )
        )
        submitChatList(scrollToBottom = isChatSheetOpen)
    }

    private fun applyChatSnapshot(snapshot: String) {
        messages.clear()
        loadingMessageId = null
        try {
            val array = JSONArray(snapshot)
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val sender = when (item.optString("sender")) {
                    "USER" -> ChatMessage.Sender.USER
                    "BOT" -> ChatMessage.Sender.BOT
                    "ERROR" -> ChatMessage.Sender.ERROR
                    else -> continue
                }
                messages.add(
                    ChatMessage(
                        id = ChatMessage.nextId(),
                        sender = sender,
                        text = item.optString("text"),
                        actionOpenSettings = item.optBoolean("open_settings", false)
                    )
                )
            }
        } catch (_: Exception) {
        }
        chatAdapter.resetAnimations()
        submitChatList(scrollToBottom = isChatSheetOpen)
    }

    private fun resetConversation() {
        sendToService(UltronVoiceService.ACTION_CLEAR_HISTORY)
        loadingMessageId = null
        messages.clear()
        chatAdapter.resetAnimations()
        chatAdapter.submitList(emptyList())
        updateEmptyHintVisibility()
        setThinkingState(false)
        tvCoreCaption.text = getString(R.string.core_hint_idle)
    }

    private fun sendPrompt(rawPrompt: String, clearInput: Boolean) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || isRequestInFlight) return

        if (clearInput) {
            etMessage.setText("")
            hideKeyboard()
        }

        ensureVoiceService()
        sendToService(UltronVoiceService.ACTION_PROMPT) { intent ->
            intent.putExtra(UltronVoiceService.EXTRA_TEXT, prompt)
                .putExtra(UltronVoiceService.EXTRA_VISION, isVisionMode)
                .putExtra(UltronVoiceService.EXTRA_PILOT, isPilotMode)
        }
    }

    private fun showLoadingIndicator() {
        if (loadingMessageId != null) return
        val loadingId = ChatMessage.nextId()
        loadingMessageId = loadingId
        messages.add(
            ChatMessage(
                id = loadingId,
                sender = ChatMessage.Sender.LOADING,
                text = getString(R.string.thinking_text)
            )
        )
        submitChatList(scrollToBottom = isChatSheetOpen)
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
        // Strict Push-to-Talk: no microphone or foreground service is left running.
        telemetryHandler.removeCallbacks(telemetryRunnable)
        telemetryHandler.removeCallbacks(hudMetricsRunnable)
        telemetryHudView.setActive(false)
        faceBreathingAnimator?.cancel()
        micPulseAnimator?.cancel()
        unregisterServiceReceiver()
        super.onDestroy()
    }

    private companion object {
        const val TELEMETRY_INTERVAL_MS = 15_000L
        const val HUD_METRICS_INTERVAL_MS = 1_000L
    }
}
