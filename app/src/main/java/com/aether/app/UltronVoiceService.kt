package com.aether.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import okhttp3.Call
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Foreground microphone service for Ultron.
 *
 * Uses a single SpeechRecognizer directly (no RecognizerIntent popup, no
 * AudioRecord-to-nowhere pipeline) and emits every partial/final phrase to the
 * UI via EXTRA_DEBUG_HEARD so the user can verify live speech-to-text.
 *
 * - Loose multi-alias wake words: ultron / altron / alto / oltron / all tron /
 *   loki / aether / electron / hey ultron (case-insensitive substring).
 * - Direct Test Mode: tapping the red Mic opens a command window that accepts
 *   speech without requiring any wake word.
 * - No Vibrator / performHapticFeedback; benign recognizer errors are ignored
 *   quietly and restart after 450ms with brief prompt-sound suppression.
 */
class UltronVoiceService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val restartHandler = Handler(Looper.getMainLooper())

    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var ttsManager: AetherTtsManager

    private var speechRecognizer: SpeechRecognizer? = null
    private var activeCall: Call? = null

    private var isForegroundStarted = false
    private var isDestroying = false
    private var isListening = false
    private var isRestartScheduled = false
    private var isMuting = false
    private var recreateRecognizerOnRestart = false

    private var isSpeaking = false
    private var isThinking = false
    private var sessionActive = false
    private var muted = false

    private var oneShotDirect = false
    private var isCommandWindow = false
    private var pendingCommandWindow = false
    private var commandWindowRunnable: Runnable? = null

    private var audioRestoreRunnable: Runnable? = null
    private var savedPromptVolumes: Pair<Int, Int>? = null
    private var lastAmplitudeBroadcast = 0L

    private var visionMode = false
    private var pilotMode = false

    private var currentState = STATE_ONLINE
    private var currentCaption = ""

    private val conversationHistory = mutableListOf<ConversationTurn>()
    private val chatEntries = mutableListOf<ChatEntry>()

    private var ttsWatchdog: Runnable? = null
    private var thinkingWatchdog: Runnable? = null

    private val restartRunnable = Runnable {
        isRestartScheduled = false
        startListeningCycle()
    }

    private val healthCheckRunnable = object : Runnable {
        override fun run() {
            if (isDestroying) return
            acquireWakeLock()
            if (sessionActive && !muted && !isSpeaking && !isThinking &&
                !isRestartScheduled && !isListening
            ) {
                scheduleRestart(0L)
            }
            mainHandler.postDelayed(this, HEALTH_CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
        }
        ttsManager = AetherTtsManager(this)
        startAsForeground()
        acquireWakeLock()
        mainHandler.post(healthCheckRunnable)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        acquireWakeLock()
        when (intent?.action) {
            ACTION_START_SESSION -> startSession(intent.getBooleanExtra(EXTRA_DIRECT, false))
            ACTION_END_SESSION -> endSession()
            ACTION_MUTE -> setMuted(true)
            ACTION_UNMUTE -> setMuted(false)
            ACTION_TOGGLE_MUTE -> setMuted(!muted)
            ACTION_MIC_TAP -> onMicTapped()
            ACTION_MINIMIZE -> Unit // activity calls moveTaskToBack; service stays alive
            ACTION_PROMPT -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                if (text.isNotEmpty()) {
                    clearCommandWindow(); pendingCommandWindow = false; oneShotDirect = false
                    handleCommand(text)
                }
            }
            ACTION_SET_MODES -> {
                visionMode = intent.getBooleanExtra(EXTRA_VISION, visionMode)
                pilotMode = intent.getBooleanExtra(EXTRA_PILOT, pilotMode)
                emit { it.putExtra(EXTRA_VISION, visionMode).putExtra(EXTRA_PILOT, pilotMode) }
            }
            ACTION_CLEAR_HISTORY -> {
                clearCommandWindow(); pendingCommandWindow = false; oneShotDirect = false
                cancelActiveWork()
                conversationHistory.clear(); chatEntries.clear(); emitChatSnapshot()
                emit { it.putExtra(EXTRA_DEBUG_HEARD, "") }
                setState(STATE_ONLINE, getString(R.string.core_hint_idle))
            }
            ACTION_SYNC -> {
                emitChatSnapshot()
                emit {
                    it.putExtra(EXTRA_STATE, currentState)
                        .putExtra(EXTRA_CAPTION, currentCaption)
                        .putExtra(EXTRA_VISION, visionMode)
                        .putExtra(EXTRA_PILOT, pilotMode)
                        .putExtra(EXTRA_SESSION_ACTIVE, sessionActive)
                        .putExtra(EXTRA_MUTED, muted)
                }
            }
            ACTION_STOP_SERVICE -> {
                endSession(); stopSelf()
            }
            else -> {
                if (sessionActive && !muted && !isSpeaking && !isThinking &&
                    !isRestartScheduled && !isListening
                ) scheduleRestart(450L)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onDestroy() {
        isDestroying = true
        clearCommandWindow()
        restartHandler.removeCallbacksAndMessages(null)
        mainHandler.removeCallbacks(healthCheckRunnable)
        ttsWatchdog?.let { mainHandler.removeCallbacks(it) }
        thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }
        cancelActiveWork()
        destroyRecognizer()
        ttsManager.release()
        restorePromptSounds()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_DETACH)
        super.onDestroy()
    }

    // ---------------- Foreground notification & WakeLock ----------------

    private fun startAsForeground() {
        if (isForegroundStarted) return
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        } catch (_: Exception) {
            try { startForeground(NOTIFICATION_ID, notification); isForegroundStarted = true } catch (_: Exception) {}
        }
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.voice_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.voice_channel_desc)
                setShowBadge(false); enableVibration(false); setSound(null, null)
            }
            (getSystemService(NotificationManager::class.java))?.createNotificationChannel(channel)
        }
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, UltronVoiceService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (sessionActive && !muted) "Ultron is listening..." else "Ultron Core Active"
        val text = if (sessionActive && !muted) "Tap to return / Stop" else "Tap to return"
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        @Suppress("DEPRECATION")
        return builder
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(Notification.PRIORITY_LOW)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setSound(null)
            .addAction(Notification.Action.Builder(0, "Stop", stopIntent).build())
            .build()
    }

    private fun refreshNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        try { nm.notify(NOTIFICATION_ID, buildNotification()) } catch (_: Exception) {}
    }

    private fun acquireWakeLock() {
        try { if (!wakeLock.isHeld) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) } catch (_: Exception) {}
    }
    private fun releaseWakeLock() { try { if (wakeLock.isHeld) wakeLock.release() } catch (_: Exception) {} }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ---------------- Brief prompt-sound suppression (no beep on restart) ----------------

    private fun mutePromptSoundsTemporarily() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        if (savedPromptVolumes == null) {
            savedPromptVolumes = Pair(
                am.getStreamVolume(AudioManager.STREAM_NOTIFICATION),
                am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            )
        }
        try {
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE)
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE)
        } catch (_: Exception) {}
        audioRestoreRunnable?.let { restartHandler.removeCallbacks(it) }
        val restore = Runnable { restorePromptSounds() }
        audioRestoreRunnable = restore
        restartHandler.postDelayed(restore, PROMPT_MUTE_DURATION_MS)
    }

    private fun restorePromptSounds() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        val saved = savedPromptVolumes ?: return
        savedPromptVolumes = null
        audioRestoreRunnable = null
        try {
            am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, saved.first, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE)
            am.setStreamVolume(AudioManager.STREAM_SYSTEM, saved.second, AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE)
        } catch (_: Exception) {}
    }

    // ---------------- Session control ----------------

    private fun startSession(direct: Boolean) {
        if (!hasMicPermission()) {
            debugHeard("Mic permission missing — grant RECORD_AUDIO")
            emit { it.putExtra(EXTRA_ERROR, "Microphone permission chahiye voice session ke liye.").putExtra(EXTRA_OPEN_SETTINGS, false) }
            return
        }
        sessionActive = true
        muted = false
        emitSessionState()
        refreshNotification()
        if (direct) openDirectCommandWindow() else setState(STATE_LISTENING, "Listening... say \"Ultron\"")
        scheduleRestart(0L)
    }

    private fun endSession() {
        sessionActive = false
        muted = false
        oneShotDirect = false
        clearCommandWindow(); pendingCommandWindow = false
        cancelActiveWork()
        ttsManager.stop(); clearTtsWatchdog(); isSpeaking = false
        restartHandler.removeCallbacks(restartRunnable); isRestartScheduled = false
        muteRecognizer()
        emitSessionState()
        refreshNotification()
        setState(STATE_ONLINE, getString(R.string.core_hint_idle))
        emit { it.putExtra(EXTRA_DEBUG_HEARD, "") }
    }

    private fun setMuted(value: Boolean) {
        muted = value
        if (muted) {
            restartHandler.removeCallbacks(restartRunnable)
            isRestartScheduled = false
            muteRecognizer()
            setState(STATE_ONLINE, "Muted")
        } else {
            if (sessionActive && !isSpeaking && !isThinking) {
                setState(STATE_LISTENING, "Listening... say \"Ultron\"")
                scheduleRestart(350L)
            }
        }
        emitSessionState()
        refreshNotification()
    }

    private fun onMicTapped() {
        if (!hasMicPermission()) {
            debugHeard("Mic permission missing — grant RECORD_AUDIO")
            return
        }
        if (!sessionActive) {
            startSession(direct = true)
            return
        }
        if (muted) setMuted(false)
        // Direct Test Mode: listen for a command with NO wake word required.
        ttsManager.stop(); clearTtsWatchdog(); isSpeaking = false
        cancelActiveWork()
        openDirectCommandWindow()
        muteRecognizer()
        scheduleRestart(120L)
    }

    private fun openDirectCommandWindow() {
        oneShotDirect = true
        isCommandWindow = true
        scheduleCommandWindowExpiry(8_000L)
        setState(STATE_LISTENING, "Direct mode — boliye, kuch bhi bolo")
        debugHeard("Direct mode: listening without wake word")
    }

    private fun emitSessionState() {
        emit {
            it.putExtra(EXTRA_SESSION_ACTIVE, sessionActive)
                .putExtra(EXTRA_MUTED, muted)
                .putExtra(EXTRA_STATE, currentState)
                .putExtra(EXTRA_CAPTION, currentCaption)
        }
    }

    // ---------------- Real SpeechRecognizer pipeline ----------------

    private fun ensureRecognizer() {
        if (speechRecognizer != null || isDestroying) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            debugHeard("Speech engine unavailable on this device")
            return
        }
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(recognitionListener)
            }
        } catch (e: Exception) {
            Log.e(TAG, "SpeechRecognizer.createSpeechRecognizer failed", e)
            speechRecognizer = null
            debugHeard("Speech engine init failed: ${e.localizedMessage ?: "unknown"}")
        }
    }

    private fun destroyRecognizer() {
        restartHandler.removeCallbacks(restartRunnable)
        isRestartScheduled = false
        isListening = false
        val recognizer = speechRecognizer ?: return
        speechRecognizer = null
        try { recognizer.stopListening() } catch (_: Exception) {}
        try { recognizer.cancel() } catch (_: Exception) {}
        try { recognizer.destroy() } catch (_: Exception) {}
    }

    /** Cancel listening while Ultron itself is speaking or thinking. */
    private fun muteRecognizer() {
        restartHandler.removeCallbacks(restartRunnable)
        isRestartScheduled = false
        isListening = false
        isMuting = true
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        finally { isMuting = false }
    }

    private fun scheduleRestart(delayMs: Long) {
        if (isDestroying || !sessionActive || muted || isSpeaking || isThinking) return
        restartHandler.removeCallbacks(restartRunnable)
        isRestartScheduled = true
        restartHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun startListeningCycle() {
        if (isDestroying || !sessionActive || muted || isSpeaking || isThinking) return
        if (!hasMicPermission()) {
            debugHeard("Mic permission missing — grant RECORD_AUDIO")
            scheduleRestart(2_000L)
            return
        }
        acquireWakeLock()
        if (recreateRecognizerOnRestart) {
            recreateRecognizerOnRestart = false
            destroyRecognizer()
        }
        ensureRecognizer()
        val recognizer = speechRecognizer
        if (recognizer == null) {
            scheduleRestart(1_000L)
            return
        }

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            // Let Android pick the best available STT engine (usually Google online en-IN)
            // instead of forcing a weak on-device model.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        // Suppress Android's start-listening chime around each restart.
        mutePromptSoundsTemporarily()

        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.w(TAG, "startListening failed", e)
            recreateRecognizerOnRestart = true
            scheduleRestart(450L)
        }
    }

    private val recognitionListener = object : RecognitionListener {

        override fun onReadyForSpeech(params: Bundle?) {
            isListening = true
            isRestartScheduled = false
            acquireWakeLock()
            if (!isMuting && currentState != STATE_LISTENING) {
                setState(STATE_LISTENING, if (isCommandWindow || oneShotDirect)
                    "Direct mode — boliye" else "Listening... say \"Ultron\"")
            }
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastAmplitudeBroadcast < 90L) return
            lastAmplitudeBroadcast = now
            val amp = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            emit { it.putExtra(EXTRA_AMPLITUDE, amp) }
        }

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() {
            isListening = false
            emit { it.putExtra(EXTRA_AMPLITUDE, 0f) }
        }

        override fun onError(error: Int) {
            isListening = false
            emit { it.putExtra(EXTRA_AMPLITUDE, 0f) }
            if (isMuting) return

            val benign = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                error == SpeechRecognizer.ERROR_CLIENT ||
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS
            if (!benign) {
                val reason = when (error) {
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission missing"
                    SpeechRecognizer.ERROR_AUDIO -> "Mic/audio capture error"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech network error"
                    SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "Speech server error"
                    else -> "Speech engine error $error"
                }
                Log.w(TAG, "SpeechRecognizer error: $error ($reason)")
                debugHeard("Speech error: $reason")
            }
            if (error == SpeechRecognizer.ERROR_CLIENT ||
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED
            ) {
                recreateRecognizerOnRestart = true
            }
            val delay = if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) 2_000L else 450L
            scheduleRestart(delay)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotBlank()) {
                emit {
                    it.putExtra(EXTRA_PARTIAL, partial)
                        .putExtra(EXTRA_DEBUG_HEARD, "Heard: \"$partial\"")
                }
            }
        }

        override fun onResults(results: Bundle?) {
            isListening = false
            emit { it.putExtra(EXTRA_AMPLITUDE, 0f) }
            val spoken = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isBlank()) {
                scheduleRestart(450L)
                return
            }
            debugHeard("Heard: \"$spoken\"")
            processHeardSpeech(spoken)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    // ---------------- Wake-word parsing (loose multi-alias) ----------------

    private fun processHeardSpeech(spoken: String) {
        val parsed = parseWakeWord(spoken)
        val direct = oneShotDirect || isCommandWindow
        oneShotDirect = false

        if (!parsed.hasWakeWord && !direct) {
            // Ambient speech without wake word: never hit Gemini, keep looping.
            scheduleRestart(450L)
            return
        }
        if (parsed.hasWakeWord) clearCommandWindow()

        val command = parsed.command
        if (command.isBlank()) {
            if (parsed.hasWakeWord) {
                pendingCommandWindow = true
                speakReply("Ji Lokesh, boliye", recordInChat = false)
            } else {
                clearCommandWindow()
                setState(STATE_LISTENING, "Listening... say \"Ultron\"")
                scheduleRestart(450L)
            }
            return
        }

        clearCommandWindow()
        val lower = normalize(command)
        when {
            lower.contains("chat box open") || lower.contains("chat kholo") ||
                lower.contains("open chat") || lower.contains("chat box kholo") -> {
                emit { it.putExtra(EXTRA_UI_COMMAND, UI_OPEN_CHAT) }
                setState(STATE_LISTENING, "Chat box open kar diya.")
                scheduleRestart(450L)
                return
            }
            lower.contains("chat band karo") || lower.contains("close chat") ||
                lower.contains("chat close karo") -> {
                emit { it.putExtra(EXTRA_UI_COMMAND, UI_CLOSE_CHAT) }
                setState(STATE_LISTENING, "Chat box band kar diya.")
                scheduleRestart(450L)
                return
            }
        }
        handleCommand(command)
    }

    private data class WakeParse(val hasWakeWord: Boolean, val command: String)

    /** Case-insensitive loose matching on all common Indian STT variants. */
    private fun parseWakeWord(spoken: String): WakeParse {
        val lower = normalize(spoken)
        var bestAlias: String? = null
        var bestIndex = Int.MAX_VALUE
        for (alias in WAKE_ALIASES) {
            val idx = lower.indexOf(alias)
            if (idx >= 0 && (idx < bestIndex || (idx == bestIndex && alias.length > (bestAlias?.length ?: 0)))) {
                bestIndex = idx
                bestAlias = alias
            }
        }
        val alias = bestAlias ?: return WakeParse(false, spoken.trim())
        // Slice the normalized string (not raw spoken) so collapsed spaces never shift indices.
        var command = lower.substring(minOf(lower.length, bestIndex + alias.length))
            .trimStart(' ', ',', '.', '!', '?', ':', ';', '-', '"', '\'')
        val filler = Regex(
            "^(?:(?:hey|hello|ok|okay|obo|oos|sun|suno|listen|boliye|bolo)\\b[\\s,:.-]*)+"
        )
        command = command.replace(filler, "").trim()
        return WakeParse(true, command)
    }

    private fun normalize(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    // ---------------- Gemini brain + ElevenLabs/Android TTS ----------------

    private fun handleCommand(prompt: String) {
        if (isDestroying || prompt.isBlank()) {
            scheduleRestart(450L)
            return
        }
        cancelActiveWork()
        isThinking = true
        isSpeaking = false
        muteRecognizer()

        recordChatEntry(ChatEntry(SENDER_USER, prompt))
        emit {
            it.putExtra(EXTRA_USER_MESSAGE, prompt)
                .putExtra(EXTRA_TRANSCRIPT, prompt)
        }
        setState(STATE_THINKING, getString(R.string.thinking_text))
        emit { it.putExtra(EXTRA_CAPTION, prompt) }

        val watchdog = Runnable {
            if (!isThinking) return@Runnable
            try { activeCall?.cancel() } catch (_: Exception) {}
            activeCall = null
            isThinking = false
            val msg = "Ultron ka response timeout ho gaya. Dobara bolo."
            recordChatEntry(ChatEntry(SENDER_ERROR, msg))
            emit { it.putExtra(EXTRA_ERROR, msg).putExtra(EXTRA_OPEN_SETTINGS, false) }
            debugHeard("Gemini timeout — dobara bolo")
            setState(STATE_LISTENING, "Listening... say \"Ultron\"")
            scheduleRestart(450L)
        }
        thinkingWatchdog = watchdog
        mainHandler.postDelayed(watchdog, GEMINI_TIMEOUT_MS)

        val geminiKey = AetherPrefs.getGeminiKey(this)
        if (geminiKey.isBlank()) {
            mainHandler.removeCallbacks(watchdog); thinkingWatchdog = null; isThinking = false
            val message = getString(R.string.missing_gemini_key)
            recordChatEntry(ChatEntry(SENDER_ERROR, message, true))
            emit { it.putExtra(EXTRA_ERROR, message).putExtra(EXTRA_OPEN_SETTINGS, true) }
            debugHeard("API key missing — Settings me Gemini key save karo")
            setState(STATE_ONLINE, "API key missing")
            return
        }

        val historySnapshot = conversationHistory.toList()
        GeminiClient.sendMessage(
            context = applicationContext,
            apiKey = geminiKey,
            history = historySnapshot,
            userMessage = prompt,
            visionModeActive = visionMode,
            pilotModeActive = pilotMode,
            onCallCreated = { call -> activeCall = call },
            onSuccess = { reply ->
                if (isDestroying) return@sendMessage
                mainHandler.removeCallbacks(watchdog); thinkingWatchdog = null
                activeCall = null; isThinking = false

                conversationHistory.add(ConversationTurn("user", prompt))
                conversationHistory.add(ConversationTurn("model", reply))
                trimHistory()

                recordChatEntry(ChatEntry(SENDER_BOT, reply))
                emit { it.putExtra(EXTRA_BOT_REPLY, reply) }
                speakReply(reply, recordInChat = false)
            },
            onError = { errorText, isMissingKey ->
                if (isDestroying) return@sendMessage
                mainHandler.removeCallbacks(watchdog); thinkingWatchdog = null
                activeCall = null; isThinking = false

                recordChatEntry(ChatEntry(SENDER_ERROR, errorText, isMissingKey))
                emit { it.putExtra(EXTRA_ERROR, errorText).putExtra(EXTRA_OPEN_SETTINGS, isMissingKey) }
                debugHeard("Gemini error: ${errorText.lineSequence().firstOrNull().orEmpty().take(120)}")
                setState(STATE_LISTENING, "Listening... say \"Ultron\"")
                scheduleRestart(450L)
            }
        )
    }

    private fun speakReply(text: String, recordInChat: Boolean) {
        if (isDestroying || text.isBlank()) {
            pendingCommandWindow = false
            setState(STATE_LISTENING, "Listening... say \"Ultron\"")
            scheduleRestart(450L)
            return
        }
        if (recordInChat) {
            recordChatEntry(ChatEntry(SENDER_BOT, text)); emit { it.putExtra(EXTRA_BOT_REPLY, text) }
        }
        isThinking = false; isSpeaking = true
        muteRecognizer()
        setState(STATE_SPEAKING, text)
        armTtsWatchdog(text)

        ttsManager.speak(
            text = text,
            elevenLabsApiKey = AetherPrefs.getElevenLabsKey(this),
            voiceId = AetherPrefs.getVoiceId(this),
            onStart = {
                if (!isDestroying && isSpeaking) {
                    setState(STATE_SPEAKING, text)
                    armTtsWatchdog(text)
                }
            },
            onFinished = { if (!isDestroying) finishSpeaking() }
        )
    }

    private fun finishSpeaking() {
        clearTtsWatchdog()
        if (!isSpeaking) return
        isSpeaking = false
        val openWindow = pendingCommandWindow
        pendingCommandWindow = false
        if (openWindow) {
            isCommandWindow = true
            scheduleCommandWindowExpiry(COMMAND_WINDOW_MS)
            setState(STATE_LISTENING, "Listening...")
        } else {
            setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE,
                if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
        }
        scheduleRestart(450L)
    }

    private fun scheduleCommandWindowExpiry(durationMs: Long) {
        commandWindowRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!isCommandWindow || isDestroying) return@Runnable
            isCommandWindow = false
            oneShotDirect = false
            setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE,
                if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
        }
        commandWindowRunnable = r
        mainHandler.postDelayed(r, durationMs)
    }

    private fun clearCommandWindow() {
        commandWindowRunnable?.let { mainHandler.removeCallbacks(it) }
        commandWindowRunnable = null
        isCommandWindow = false
    }

    private fun armTtsWatchdog(text: String) {
        clearTtsWatchdog()
        val watchdog = Runnable { finishSpeaking() }
        ttsWatchdog = watchdog
        val estimatedMs = (18_000L + text.length * 90L).coerceIn(18_000L, 90_000L)
        mainHandler.postDelayed(watchdog, estimatedMs)
    }
    private fun clearTtsWatchdog() { ttsWatchdog?.let { mainHandler.removeCallbacks(it) }; ttsWatchdog = null }

    private fun cancelActiveWork() {
        thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }; thinkingWatchdog = null
        try { activeCall?.cancel() } catch (_: Exception) {}; activeCall = null; isThinking = false
    }

    // ---------------- UI broadcasts ----------------

    private fun debugHeard(text: String) {
        emit { it.putExtra(EXTRA_DEBUG_HEARD, text) }
    }

    private fun setState(state: String, caption: String) {
        currentState = state; currentCaption = caption
        emit {
            it.putExtra(EXTRA_STATE, state)
                .putExtra(EXTRA_CAPTION, caption)
                .putExtra(EXTRA_SESSION_ACTIVE, sessionActive)
                .putExtra(EXTRA_MUTED, muted)
        }
    }

    private fun recordChatEntry(entry: ChatEntry) {
        chatEntries.add(entry); while (chatEntries.size > MAX_CHAT_ENTRIES) chatEntries.removeAt(0)
    }

    private fun emitChatSnapshot() {
        val array = JSONArray()
        for (entry in chatEntries) {
            array.put(JSONObject().apply {
                put("sender", entry.sender); put("text", entry.text); put("open_settings", entry.actionOpenSettings)
            })
        }
        emit { it.putExtra(EXTRA_CHAT_SNAPSHOT, array.toString()) }
    }

    private fun trimHistory() {
        while (conversationHistory.size > MAX_HISTORY_TURNS && conversationHistory.size >= 2) {
            conversationHistory.removeAt(0); conversationHistory.removeAt(0)
        }
    }

    private fun emit(builder: (Intent) -> Intent) {
        if (isDestroying) return
        val intent = builder(Intent(ACTION_STATE).setPackage(packageName))
        sendBroadcast(intent)
    }

    private data class ChatEntry(val sender: String, val text: String, val actionOpenSettings: Boolean = false)

    companion object {
        private const val TAG = "UltronVoice"

        const val ACTION_START_SESSION = "com.aether.app.voice.START_SESSION"
        const val ACTION_END_SESSION = "com.aether.app.voice.END_SESSION"
        const val ACTION_MUTE = "com.aether.app.voice.MUTE"
        const val ACTION_UNMUTE = "com.aether.app.voice.UNMUTE"
        const val ACTION_TOGGLE_MUTE = "com.aether.app.voice.TOGGLE_MUTE"
        const val ACTION_MINIMIZE = "com.aether.app.voice.MINIMIZE"
        const val ACTION_MIC_TAP = "com.aether.app.voice.MIC_TAP"
        const val ACTION_PROMPT = "com.aether.app.voice.PROMPT"
        const val ACTION_SET_MODES = "com.aether.app.voice.SET_MODES"
        const val ACTION_CLEAR_HISTORY = "com.aether.app.voice.CLEAR_HISTORY"
        const val ACTION_SYNC = "com.aether.app.voice.SYNC"
        const val ACTION_STOP_SERVICE = "com.aether.app.voice.STOP_SERVICE"
        const val ACTION_STATE = "com.aether.app.voice.STATE"

        const val EXTRA_STATE = "state"
        const val EXTRA_CAPTION = "caption"
        const val EXTRA_PARTIAL = "partial"
        const val EXTRA_DEBUG_HEARD = "debug_heard"
        const val EXTRA_AMPLITUDE = "amplitude"
        const val EXTRA_TRANSCRIPT = "transcript"
        const val EXTRA_USER_MESSAGE = "user_message"
        const val EXTRA_BOT_REPLY = "bot_reply"
        const val EXTRA_ERROR = "error"
        const val EXTRA_OPEN_SETTINGS = "open_settings"
        const val EXTRA_UI_COMMAND = "ui_command"
        const val EXTRA_CHAT_SNAPSHOT = "chat_snapshot"
        const val EXTRA_TEXT = "text"
        const val EXTRA_VISION = "vision"
        const val EXTRA_PILOT = "pilot"
        const val EXTRA_SESSION_ACTIVE = "session_active"
        const val EXTRA_MUTED = "muted"
        const val EXTRA_DIRECT = "direct"

        const val STATE_ONLINE = "ONLINE"
        const val STATE_LISTENING = "LISTENING"
        const val STATE_THINKING = "THINKING"
        const val STATE_SPEAKING = "SPEAKING"

        const val UI_OPEN_CHAT = "open_chat"
        const val UI_CLOSE_CHAT = "close_chat"

        private const val SENDER_USER = "USER"
        private const val SENDER_BOT = "BOT"
        private const val SENDER_ERROR = "ERROR"

        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "ultron_core_voice"
        private const val WAKE_LOCK_TAG = "Ultron::ContinuousVoice"
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1_000L
        private const val HEALTH_CHECK_INTERVAL_MS = 5_000L
        private const val PROMPT_MUTE_DURATION_MS = 450L
        private const val GEMINI_TIMEOUT_MS = 60_000L
        private const val MAX_HISTORY_TURNS = 20
        private const val MAX_CHAT_ENTRIES = 40
        private const val COMMAND_WINDOW_MS = 6_000L

        // Longest-first so "hey ultron" / "all tron" win over shorter substrings.
        private val WAKE_ALIASES = listOf(
            "hey ultron", "all tron", "electron", "altron", "oltron",
            "ultron", "alto", "loki", "aether"
        )

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, UltronVoiceService::class.java))
        }
        fun sendAction(context: Context, action: String, builder: (Intent) -> Unit = {}) {
            val intent = Intent(context, UltronVoiceService::class.java).apply { this.action = action; builder(this) }
            try { ContextCompat.startForegroundService(context, intent) } catch (_: Exception) { try { context.startService(intent) } catch (_: Exception) {} }
        }
    }
}
