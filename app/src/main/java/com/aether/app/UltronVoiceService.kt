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
 * Strict Push-to-Talk voice service for Ultron.
 *
 * - The microphone is opened ONLY when the user taps the Mic button, via a single
 *   one-shot SpeechRecognizer. There is NO auto-restart loop anywhere: no restart
 *   in onError(), onResults(), onEndOfSpeech(), or on app launch.
 * - As soon as Ultron finishes replying (or the user cancels / an error occurs),
 *   the recognizer is destroyed, the foreground notification is removed, and the
 *   UI returns cleanly to SYSTEM ONLINE.
 * - No Vibrator, VibrationEffect, performHapticFeedback, or volume/haptic hacks.
 * - Every partial/final STT phrase is broadcast to the UI as EXTRA_DEBUG_HEARD.
 */
class UltronVoiceService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var wakeLock: PowerManager.WakeLock? = null
    private lateinit var ttsManager: AetherTtsManager

    private var speechRecognizer: SpeechRecognizer? = null
    private var activeCall: Call? = null

    private var isForegroundStarted = false
    private var isDestroying = false
    private var isListening = false
    private var isSpeaking = false
    private var isThinking = false
    private var sessionActive = false
    private var lastAmplitudeBroadcast = 0L

    private var visionMode = false
    private var pilotMode = false

    private var currentState = STATE_ONLINE
    private var currentCaption = ""

    private val conversationHistory = mutableListOf<ConversationTurn>()
    private val chatEntries = mutableListOf<ChatEntry>()

    private var ttsWatchdog: Runnable? = null
    private var thinkingWatchdog: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
        wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)?.apply {
            setReferenceCounted(false)
        }
        ttsManager = AetherTtsManager(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_SESSION, ACTION_MIC_TAP -> {
                // Satisfy startForegroundService() deadline immediately; removed on session end.
                startAsForeground()
                startPushToTalk()
            }
            ACTION_END_SESSION -> endSession(clearDebug = true)
            ACTION_MUTE, ACTION_UNMUTE, ACTION_TOGGLE_MUTE -> endSession(clearDebug = false, muted = true)
            ACTION_MINIMIZE -> Unit // Activity handles moveTaskToBack; no continuous mic runs.
            ACTION_PROMPT -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                if (text.isNotEmpty()) handleCommand(text, fromVoice = false)
            }
            ACTION_SET_MODES -> {
                visionMode = intent.getBooleanExtra(EXTRA_VISION, visionMode)
                pilotMode = intent.getBooleanExtra(EXTRA_PILOT, pilotMode)
                emit { it.putExtra(EXTRA_VISION, visionMode).putExtra(EXTRA_PILOT, pilotMode) }
            }
            ACTION_CLEAR_HISTORY -> {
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
                        .putExtra(EXTRA_MUTED, false)
                }
            }
            ACTION_STOP_SERVICE -> {
                endSession(clearDebug = true)
                stopSelf()
            }
            else -> Unit // Idle service: never opens the microphone.
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onDestroy() {
        isDestroying = true
        cancelActiveWork()
        clearTtsWatchdog()
        ttsManager.stop()
        destroyRecognizer()
        stopForegroundAndNotification()
        releaseWakeLock()
        ttsManager.release()
        super.onDestroy()
    }

    // ---------------- Foreground notification (only while a turn is active) ----------------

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
        } catch (e: Exception) {
            Log.w(TAG, "startForeground(microphone) failed", e)
            try {
                startForeground(NOTIFICATION_ID, notification)
                isForegroundStarted = true
            } catch (_: Exception) {
                // Service can still handle the active turn in-process.
            }
        }
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.voice_channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.voice_channel_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, UltronVoiceService::class.java).apply { action = ACTION_END_SESSION },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        @Suppress("DEPRECATION")
        return builder
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Ultron is listening...")
            .setContentText("Tap to return / Stop")
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(Notification.PRIORITY_LOW)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setSound(null)
            .addAction(Notification.Action.Builder(0, "Stop", stopIntent).build())
            .build()
    }

    private fun stopForegroundAndNotification() {
        if (!isForegroundStarted) return
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        isForegroundStarted = false
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == false) wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // ---------------- One-shot Push-to-Talk ----------------

    private fun startPushToTalk() {
        if (!hasMicPermission()) {
            debugHeard("Mic permission missing — allow RECORD_AUDIO")
            emit { it.putExtra(EXTRA_ERROR, "Microphone permission chahiye Push-to-Talk ke liye.").putExtra(EXTRA_OPEN_SETTINGS, false) }
            setState(STATE_ONLINE, getString(R.string.core_hint_idle))
            return
        }
        if (isDestroying) return
        if (sessionActive) {
            // A turn is already in progress; ignore duplicate taps (never restart recognizer).
            return
        }

        cancelActiveWork()
        clearTtsWatchdog()
        ttsManager.stop()
        destroyRecognizer()

        sessionActive = true
        isListening = false
        isThinking = false
        isSpeaking = false

        startAsForeground()
        acquireWakeLock()
        emitSessionState()

        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            debugHeard("Speech engine unavailable on this device")
            emit { it.putExtra(EXTRA_ERROR, "Speech-to-text engine available nahi hai is device par.").putExtra(EXTRA_OPEN_SETTINGS, false) }
            endSession(clearDebug = false)
            return
        }

        val recognizer = try {
            SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(recognitionListener)
            }
        } catch (e: Exception) {
            Log.e(TAG, "SpeechRecognizer.createSpeechRecognizer failed", e)
            speechRecognizer = null
            debugHeard("Speech engine init failed: ${e.localizedMessage ?: "unknown"}")
            endSession(clearDebug = false)
            return
        }
        speechRecognizer = recognizer

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            recognizer.startListening(intent)
            isListening = true
            setState(STATE_LISTENING, "Listening... boliye")
            debugHeard("Heard: \"\"")
        } catch (e: Exception) {
            Log.w(TAG, "startListening failed", e)
            debugHeard("Mic start failed: ${e.localizedMessage ?: "unknown"}")
            endSession(clearDebug = false)
        }
    }

    private fun destroyRecognizer() {
        isListening = false
        val recognizer = speechRecognizer ?: return
        speechRecognizer = null
        try { recognizer.stopListening() } catch (_: Exception) {}
        try { recognizer.cancel() } catch (_: Exception) {}
        try { recognizer.destroy() } catch (_: Exception) {}
        emit { it.putExtra(EXTRA_AMPLITUDE, 0f) }
    }

    /** Ends the active turn, releases the mic immediately, returns to SYSTEM ONLINE. */
    private fun endSession(clearDebug: Boolean, muted: Boolean = false) {
        if (isDestroying) return
        sessionActive = false
        cancelActiveWork()
        clearTtsWatchdog()
        ttsManager.stop()
        isSpeaking = false
        destroyRecognizer()
        stopForegroundAndNotification()
        releaseWakeLock()
        if (clearDebug) emit { it.putExtra(EXTRA_DEBUG_HEARD, "") }
        emitSessionState()
        setState(STATE_ONLINE, if (muted) "Muted — Tap Mic to speak" else getString(R.string.core_hint_idle))
    }

    private val recognitionListener = object : RecognitionListener {

        override fun onReadyForSpeech(params: Bundle?) {
            isListening = true
            acquireWakeLock()
            setState(STATE_LISTENING, "Listening... boliye")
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
            // No restart here: push-to-talk listens exactly once per Mic tap.
        }

        override fun onError(error: Int) {
            isListening = false
            emit { it.putExtra(EXTRA_AMPLITUDE, 0f) }
            if (isDestroying) return
            val reason = when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission missing"
                SpeechRecognizer.ERROR_AUDIO -> "Mic / audio capture error"
                SpeechRecognizer.ERROR_NO_MATCH -> "Kuch samajh nahi aaya — Mic tap karke dobara bolo"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Kuch nahi suna — Mic tap karke dobara bolo"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech network error"
                SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "Speech server error"
                SpeechRecognizer.ERROR_CLIENT -> "Speech client error"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech engine busy"
                else -> "Speech engine error $error"
            }
            Log.w(TAG, "SpeechRecognizer error: $error ($reason)")
            debugHeard("Speech error: $reason")
            emit { it.putExtra(EXTRA_ERROR, reason).putExtra(EXTRA_OPEN_SETTINGS, false) }
            // No restart in onError: release mic and return cleanly to ONLINE.
            endSession(clearDebug = false)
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
                debugHeard("Heard: \"\" — Mic tap karke dobara bolo")
                endSession(clearDebug = false)
                return
            }
            debugHeard("Heard: \"$spoken\"")
            // No restart in onResults: process this one utterance.
            val command = stripWakeWord(spoken)
            if (command.isBlank()) {
                debugHeard("Koi command nahi mila — dobara bolo")
                endSession(clearDebug = false)
                return
            }
            handleCommand(command, fromVoice = true)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    /** Optional cosmetic strip when STT includes "Ultron" in a push-to-talk command. */
    private fun stripWakeWord(raw: String): String {
        val lower = normalize(raw)
        val aliases = listOf("hey ultron", "all tron", "electron", "altron", "oltron", "ultron", "alto", "loki", "aether")
        for (alias in aliases) {
            val idx = lower.indexOf(alias)
            if (idx >= 0) {
                var command = lower.substring(minOf(lower.length, idx + alias.length))
                    .trimStart(' ', ',', '.', '!', '?', ':', ';', '-', '"', '\'')
                val filler = Regex("^(?:(?:hey|hello|ok|okay|sun|suno|listen|boliye|bolo)\\b[\\s,:.-]*)+")
                return command.replace(filler, "").trim()
            }
        }
        return raw.trim()
    }

    private fun normalize(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    // ---------------- Gemini brain + ElevenLabs/Android TTS ----------------

    private fun handleCommand(prompt: String, fromVoice: Boolean) {
        if (isDestroying || prompt.isBlank()) {
            if (fromVoice) endSession(clearDebug = false)
            return
        }
        cancelActiveWork()
        isThinking = true
        isSpeaking = false
        // Mic already closed after final STT result; destroy recognizer now for good measure.
        destroyRecognizer()

        recordChatEntry(ChatEntry(SENDER_USER, prompt))
        emit {
            it.putExtra(EXTRA_USER_MESSAGE, prompt)
                .putExtra(EXTRA_TRANSCRIPT, prompt)
        }
        setState(STATE_THINKING, getString(R.string.thinking_text))
        emit { it.putExtra(EXTRA_CAPTION, prompt) }

        val lower = normalize(prompt)
        when {
            lower.contains("chat box open") || lower.contains("chat kholo") ||
                lower.contains("open chat") || lower.contains("chat box kholo") -> {
                emit { it.putExtra(EXTRA_UI_COMMAND, UI_OPEN_CHAT) }
                setState(STATE_ONLINE, "Chat box open kar diya.")
                endSession(clearDebug = false)
                return
            }
            lower.contains("chat band karo") || lower.contains("close chat") ||
                lower.contains("chat close karo") -> {
                emit { it.putExtra(EXTRA_UI_COMMAND, UI_CLOSE_CHAT) }
                setState(STATE_ONLINE, "Chat box band kar diya.")
                endSession(clearDebug = false)
                return
            }
        }

        val watchdog = Runnable {
            if (!isThinking) return@Runnable
            try { activeCall?.cancel() } catch (_: Exception) {}
            activeCall = null
            isThinking = false
            val msg = "Ultron ka response timeout ho gaya. Dobara bolo."
            recordChatEntry(ChatEntry(SENDER_ERROR, msg))
            emit { it.putExtra(EXTRA_ERROR, msg).putExtra(EXTRA_OPEN_SETTINGS, false) }
            debugHeard("Gemini timeout — dobara bolo")
            endSession(clearDebug = false)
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
            endSession(clearDebug = false)
            return
        }

        GeminiClient.sendMessage(
            context = applicationContext,
            apiKey = geminiKey,
            history = conversationHistory.toList(),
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
                speakReply(reply)
            },
            onError = { errorText, isMissingKey ->
                if (isDestroying) return@sendMessage
                mainHandler.removeCallbacks(watchdog); thinkingWatchdog = null
                activeCall = null; isThinking = false
                recordChatEntry(ChatEntry(SENDER_ERROR, errorText, isMissingKey))
                emit { it.putExtra(EXTRA_ERROR, errorText).putExtra(EXTRA_OPEN_SETTINGS, isMissingKey) }
                debugHeard("Gemini error: ${errorText.lineSequence().firstOrNull().orEmpty().take(120)}")
                endSession(clearDebug = false)
            }
        )
    }

    private fun speakReply(text: String) {
        if (isDestroying || text.isBlank()) {
            endSession(clearDebug = false)
            return
        }
        isThinking = false
        isSpeaking = true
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

    /** Closes the mic and returns cleanly to SYSTEM ONLINE immediately after TTS finishes. */
    private fun finishSpeaking() {
        clearTtsWatchdog()
        if (!isSpeaking) return
        isSpeaking = false
        endSession(clearDebug = false)
    }

    private fun armTtsWatchdog(text: String) {
        clearTtsWatchdog()
        val watchdog = Runnable { finishSpeaking() }
        ttsWatchdog = watchdog
        val estimatedMs = (18_000L + text.length * 90L).coerceIn(18_000L, 90_000L)
        mainHandler.postDelayed(watchdog, estimatedMs)
    }

    private fun clearTtsWatchdog() {
        ttsWatchdog?.let { mainHandler.removeCallbacks(it) }
        ttsWatchdog = null
    }

    private fun cancelActiveWork() {
        thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }
        thinkingWatchdog = null
        try { activeCall?.cancel() } catch (_: Exception) {}
        activeCall = null
        isThinking = false
    }

    // ---------------- UI broadcasts ----------------

    private fun debugHeard(text: String) {
        emit { it.putExtra(EXTRA_DEBUG_HEARD, text) }
    }

    private fun emitSessionState() {
        emit { it.putExtra(EXTRA_SESSION_ACTIVE, sessionActive).putExtra(EXTRA_MUTED, false) }
    }

    private fun setState(state: String, caption: String) {
        currentState = state
        currentCaption = caption
        emit {
            it.putExtra(EXTRA_STATE, state)
                .putExtra(EXTRA_CAPTION, caption)
                .putExtra(EXTRA_SESSION_ACTIVE, sessionActive)
                .putExtra(EXTRA_MUTED, false)
        }
    }

    private fun recordChatEntry(entry: ChatEntry) {
        chatEntries.add(entry)
        while (chatEntries.size > MAX_CHAT_ENTRIES) chatEntries.removeAt(0)
    }

    private fun emitChatSnapshot() {
        val array = JSONArray()
        for (entry in chatEntries) {
            array.put(JSONObject().apply {
                put("sender", entry.sender)
                put("text", entry.text)
                put("open_settings", entry.actionOpenSettings)
            })
        }
        emit { it.putExtra(EXTRA_CHAT_SNAPSHOT, array.toString()) }
    }

    private fun trimHistory() {
        while (conversationHistory.size > MAX_HISTORY_TURNS && conversationHistory.size >= 2) {
            conversationHistory.removeAt(0)
            conversationHistory.removeAt(0)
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
        private const val WAKE_LOCK_TAG = "Ultron::PushToTalk"
        private const val WAKE_LOCK_TIMEOUT_MS = 90 * 1_000L
        private const val GEMINI_TIMEOUT_MS = 60_000L
        private const val MAX_HISTORY_TURNS = 20
        private const val MAX_CHAT_ENTRIES = 40

        /** Plain service start; never opens the mic or starts foreground. */
        fun start(context: Context) {
            try {
                context.startService(Intent(context, UltronVoiceService::class.java))
            } catch (_: Exception) {
            }
        }

        /** Mic-opening actions go foreground immediately (required for background mic access). */
        fun sendAction(context: Context, action: String, builder: (Intent) -> Unit = {}) {
            val intent = Intent(context, UltronVoiceService::class.java).apply {
                this.action = action
                builder(this)
            }
            try {
                if (action == ACTION_START_SESSION || action == ACTION_MIC_TAP) {
                    ContextCompat.startForegroundService(context, intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
                try { context.startService(intent) } catch (_: Exception) {}
            }
        }
    }
}
