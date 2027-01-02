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
import androidx.core.content.ContextCompat
import okhttp3.Call
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Permanent foreground microphone service for Ultron.
 *
 * Owns the single silent continuous SpeechRecognizer (no RecognizerIntent popup),
 * the Gemini conversation/brain, and ElevenLabs/Android TTS so voice works while
 * the activity is minimized, the screen is off, or the app is swiped away.
 *
 * Strict wake-word standby:
 * - Ambient speech is never sent to Gemini. Only "ultron", "loki" or "aether"
 *   (case-insensitive word match) activates Ultron.
 * - "Ultron, [command]" strips the wake word and runs the command immediately.
 * - "Ultron" alone speaks "Ji Lokesh, boliye" and opens a 6-second command
 *   window before returning to quiet standby.
 *
 * Silent recovery guarantees:
 * - No RecognizerIntent popup, EXTRA_PREFER_OFFLINE=true, and brief muting of
 *   notification/system streams around startListening() suppress restart beeps.
 * - ERROR_NO_MATCH / ERROR_SPEECH_TIMEOUT / ERROR_CLIENT (and other benign
 *   errors) are ignored with no toast/UI change and restart after 500ms.
 * - The recognizer is muted only while TTS is speaking or Gemini is thinking,
 *   and is resumed inside the TTS completion callback + safety watchdogs.
 * - A repeating liveness check guarantees listening is never left stuck silent.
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
    private var isSpeaking = false
    private var isThinking = false
    private var isMuting = false
    private var oneShotDirect = false
    private var isCommandWindow = false
    private var pendingCommandWindow = false
    private var recreateRecognizerOnRestart = false

    private var commandWindowRunnable: Runnable? = null
    private var audioRestoreRunnable: Runnable? = null
    private var savedPromptVolumes: Pair<Int, Int>? = null

    private var visionMode = false
    private var pilotMode = false

    private var currentState = STATE_ONLINE
    private var currentCaption = ""
    private var lastAmplitudeBroadcast = 0L

    private val conversationHistory = mutableListOf<ConversationTurn>()
    private val chatEntries = mutableListOf<ChatEntry>()

    private val restartRunnable = Runnable {
        isRestartScheduled = false
        startListeningCycle()
    }

    private val healthCheckRunnable = object : Runnable {
        override fun run() {
            if (isDestroying) return
            acquireWakeLock()
            if (!isSpeaking && !isThinking && !isRestartScheduled && !isListening) {
                // Safety net: recover from any lost recognizer callback.
                scheduleRestart(0L)
            }
            mainHandler.postDelayed(this, HEALTH_CHECK_INTERVAL_MS)
        }
    }

    private var ttsWatchdog: Runnable? = null
    private var thinkingWatchdog: Runnable? = null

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
        scheduleRestart(0L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        acquireWakeLock()

        when (intent?.action) {
            ACTION_MIC_TAP -> onMicTapped()
            ACTION_PROMPT -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                intent.takeIf { it.hasExtra(EXTRA_VISION) }?.let {
                    visionMode = it.getBooleanExtra(EXTRA_VISION, visionMode)
                }
                intent.takeIf { it.hasExtra(EXTRA_PILOT) }?.let {
                    pilotMode = it.getBooleanExtra(EXTRA_PILOT, pilotMode)
                }
                if (text.isNotEmpty()) {
                    clearCommandWindow()
                    pendingCommandWindow = false
                    handleCommand(text)
                }
            }
            ACTION_SET_MODES -> {
                visionMode = intent.getBooleanExtra(EXTRA_VISION, visionMode)
                pilotMode = intent.getBooleanExtra(EXTRA_PILOT, pilotMode)
                emit { it.putExtra(EXTRA_VISION, visionMode).putExtra(EXTRA_PILOT, pilotMode) }
            }
            ACTION_CLEAR_HISTORY -> {
                clearCommandWindow()
                pendingCommandWindow = false
                cancelActiveWork()
                conversationHistory.clear()
                chatEntries.clear()
                emitChatSnapshot()
                setState(STATE_ONLINE, getString(R.string.core_hint_idle))
                scheduleRestart(RESTART_DELAY_MS)
            }
            ACTION_SYNC -> {
                emitChatSnapshot()
                emit {
                    it.putExtra(EXTRA_STATE, currentState)
                        .putExtra(EXTRA_CAPTION, currentCaption)
                        .putExtra(EXTRA_VISION, visionMode)
                        .putExtra(EXTRA_PILOT, pilotMode)
                }
            }
            else -> {
                // START_STICKY restart with null intent: ensure continuous listening.
                if (!isSpeaking && !isThinking && !isRestartScheduled && !isListening) {
                    scheduleRestart(RESTART_DELAY_MS)
                }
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
        restorePromptSounds()
        try {
            activeCall?.cancel()
        } catch (_: Exception) {
        }
        activeCall = null
        destroyRecognizer()
        ttsManager.release()
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_DETACH)
        super.onDestroy()
    }

    private fun startAsForeground() {
        if (isForegroundStarted) return
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForegroundStarted = true
        } catch (e: SecurityException) {
            // If microphone permission was revoked mid-session, start as a plain
            // foreground service until the user re-grants it (never crash-loop).
            try {
                startForeground(NOTIFICATION_ID, notification)
                isForegroundStarted = true
            } catch (_: Exception) {
            }
        }
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.voice_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.voice_channel_desc)
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }

        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openApp,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(getString(R.string.voice_notification_title))
            .setContentText(getString(R.string.voice_notification_text))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setPriority(Notification.PRIORITY_LOW)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setSound(null)
            .build()
    }

    private fun acquireWakeLock() {
        if (isDestroying) return
        try {
            if (!wakeLock.isHeld) {
                wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock.isHeld) wakeLock.release()
        } catch (_: Exception) {
        }
    }

    /**
     * Briefly mute notification/system streams around startListening() so the
     * recognizer's restart chime never beeps while Ultron loops silently.
     * The original mute state is always restored, including on destroy.
     */
    private fun mutePromptSoundsTemporarily() {
        val am = getSystemService(AUDIO_SERVICE) as? AudioManager ?: return
        if (savedPromptVolumes == null) {
            savedPromptVolumes = Pair(
                am.getStreamVolume(AudioManager.STREAM_NOTIFICATION),
                am.getStreamVolume(AudioManager.STREAM_SYSTEM)
            )
        }
        try {
            am.setStreamVolume(
                AudioManager.STREAM_NOTIFICATION,
                0,
                AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
            )
            am.setStreamVolume(
                AudioManager.STREAM_SYSTEM,
                0,
                AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
            )
        } catch (_: Exception) {
        }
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
            am.setStreamVolume(
                AudioManager.STREAM_NOTIFICATION,
                saved.first,
                AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
            )
            am.setStreamVolume(
                AudioManager.STREAM_SYSTEM,
                saved.second,
                AudioManager.FLAG_REMOVE_SOUND_AND_VIBRATE
            )
        } catch (_: Exception) {
        }
    }

    private fun openCommandWindow() {
        clearCommandWindow()
        isCommandWindow = true
        val expiry = Runnable {
            if (!isCommandWindow || isDestroying) return@Runnable
            clearCommandWindow()
            // Quiet standby: no Gemini call, no toast, no popup.
            setState(STATE_ONLINE, getString(R.string.core_hint_idle))
        }
        commandWindowRunnable = expiry
        mainHandler.postDelayed(expiry, COMMAND_WINDOW_MS)
    }

    private fun clearCommandWindow() {
        commandWindowRunnable?.let { mainHandler.removeCallbacks(it) }
        commandWindowRunnable = null
        isCommandWindow = false
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun ensureRecognizer() {
        if (speechRecognizer != null || isDestroying) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        try {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(recognitionListener)
            }
        } catch (_: Exception) {
            speechRecognizer = null
        }
    }

    private fun destroyRecognizer() {
        restartHandler.removeCallbacks(restartRunnable)
        isRestartScheduled = false
        isListening = false
        val recognizer = speechRecognizer ?: return
        speechRecognizer = null
        try {
            recognizer.stopListening()
        } catch (_: Exception) {
        }
        try {
            recognizer.cancel()
        } catch (_: Exception) {
        }
        try {
            recognizer.destroy()
        } catch (_: Exception) {
        }
    }

    /** Mute listening while Ultron itself is speaking or thinking. */
    private fun muteRecognizer() {
        restartHandler.removeCallbacks(restartRunnable)
        isRestartScheduled = false
        isListening = false
        isMuting = true
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        } finally {
            isMuting = false
        }
    }

    /** Quietly (re)start silent recognition without ever showing a Google dialog. */
    private fun scheduleRestart(delayMs: Long) {
        if (isDestroying || isSpeaking || isThinking) return
        restartHandler.removeCallbacks(restartRunnable)
        isRestartScheduled = true
        restartHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun startListeningCycle() {
        if (isDestroying || isSpeaking || isThinking) return
        if (!hasMicPermission()) {
            // Still retry periodically so granting permission instantly activates listening.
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
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            // RecognizerIntent.EXTRA_PREFER_OFFLINE (hidden constant in public SDK).
            putExtra("android.speech.extra.PREFER_OFFLINE", true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

        // Suppress Android's start-listening chime without touching volume levels.
        mutePromptSoundsTemporarily()

        try {
            recognizer.startListening(intent)
        } catch (_: Exception) {
            // Recognizer busy or internal state error -> recreate cleanly and retry.
            recreateRecognizerOnRestart = true
            scheduleRestart(RESTART_DELAY_MS)
        }
    }

    private val recognitionListener = object : RecognitionListener {

        override fun onReadyForSpeech(params: Bundle?) {
            isListening = true
            isRestartScheduled = false
            acquireWakeLock()
            if (!isSpeaking && !isThinking && currentState != STATE_LISTENING) {
                setState(STATE_LISTENING, getString(R.string.core_hint_listening))
            }
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastAmplitudeBroadcast < 90L) return
            lastAmplitudeBroadcast = now
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            emit { it.putExtra(EXTRA_AMPLITUDE, normalized) }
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

            // ERROR_NO_MATCH, ERROR_SPEECH_TIMEOUT, ERROR_CLIENT and all other
            // recognizer errors are ignored quietly: no toast, no popup, no
            // loud UI change, and no dead silence (smooth 500ms restart).
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                error == SpeechRecognizer.ERROR_CLIENT ||
                error == SpeechRecognizer.ERROR_SERVER ||
                error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED
            ) {
                // Recreate on the delayed restart so we never spin on a stale instance.
                recreateRecognizerOnRestart = true
            }
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                currentCaption = "Microphone permission chahiye continuous listening ke liye."
                emit { it.putExtra(EXTRA_CAPTION, currentCaption) }
                scheduleRestart(2_000L)
                return
            }
            scheduleRestart(RESTART_DELAY_MS)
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
                scheduleRestart(RESTART_DELAY_MS)
                return
            }
            processHeardSpeech(spoken)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!isCommandWindow && !oneShotDirect) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotBlank()) {
                emit { it.putExtra(EXTRA_PARTIAL, partial) }
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun onMicTapped() {
        clearCommandWindow()
        pendingCommandWindow = false
        cancelActiveWork()
        ttsManager.stop()
        clearTtsWatchdog()
        isSpeaking = false
        isThinking = false
        oneShotDirect = true
        currentCaption = getString(R.string.core_hint_listening)
        setState(STATE_LISTENING, currentCaption)
        muteRecognizer()
        scheduleRestart(120L)
    }

    private fun processHeardSpeech(spoken: String) {
        val parsed = parseWakeWord(spoken)
        val direct = oneShotDirect
        oneShotDirect = false

        // Strict wake-word standby: ignore all ambient speech/conversations.
        if (!parsed.hasWakeWord && !isCommandWindow && !direct) {
            scheduleRestart(RESTART_DELAY_MS)
            return
        }

        emit { it.putExtra(EXTRA_TRANSCRIPT, spoken) }
        if (parsed.hasWakeWord) {
            // A fresh wake word restarts the command window clock.
            clearCommandWindow()
        }

        val command = parsed.command
        if (command.isBlank()) {
            if (parsed.hasWakeWord) {
                // Wake word alone: short confirmation + 6-second command window.
                pendingCommandWindow = true
                speakReply("Ji Lokesh, boliye", recordInChat = false)
            } else {
                // Command window / mic tap heard no command -> quiet standby.
                clearCommandWindow()
                setState(STATE_ONLINE, getString(R.string.core_hint_idle))
                scheduleRestart(RESTART_DELAY_MS)
            }
            return
        }

        clearCommandWindow()
        val lower = normalize(command)
        when {
            lower.contains("chat box open") || lower.contains("chat kholo") ||
                lower.contains("open chat") || lower.contains("chat box kholo") -> {
                emit { it.putExtra(EXTRA_UI_COMMAND, UI_OPEN_CHAT) }
                setState(STATE_ONLINE, "Chat box open kar diya.")
                scheduleRestart(RESTART_DELAY_MS)
                return
            }
            lower.contains("chat band karo") || lower.contains("close chat") ||
                lower.contains("chat close karo") -> {
                emit { it.putExtra(EXTRA_UI_COMMAND, UI_CLOSE_CHAT) }
                setState(STATE_ONLINE, "Chat box band kar diya.")
                scheduleRestart(RESTART_DELAY_MS)
                return
            }
        }
        handleCommand(command)
    }

    private data class WakeParse(val hasWakeWord: Boolean, val command: String)

    /** Strict case-insensitive whole-word match on the three allowed wake words. */
    private fun parseWakeWord(spoken: String): WakeParse {
        val match = WAKE_WORD_REGEX.find(spoken) ?: return WakeParse(false, spoken.trim())
        val tail = spoken.substring(minOf(spoken.length, match.range.last + 1))
        var command = tail.trimStart(' ', ',', '.', '!', '?', ':', ';', '-', '"', '\'')
        val filler = Regex(
            "^(?:hey|hello|ok|okay|sun|suno)\\b[\\s,:.-]*",
            RegexOption.IGNORE_CASE
        )
        command = command.replace(filler, "").trim()
        return WakeParse(true, command)
    }

    private fun normalize(raw: String): String =
        raw.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun handleCommand(prompt: String) {
        cancelActiveWork()
        isThinking = true
        isSpeaking = false
        muteRecognizer()

        recordChatEntry(ChatEntry(SENDER_USER, prompt))
        emit { it.putExtra(EXTRA_USER_MESSAGE, prompt) }
        setState(STATE_THINKING, getString(R.string.thinking_text))
        emit { it.putExtra(EXTRA_CAPTION, prompt) }

        val watchdog = Runnable {
            if (!isThinking) return@Runnable
            try {
                activeCall?.cancel()
            } catch (_: Exception) {
            }
            activeCall = null
            isThinking = false
            val timeoutMessage = "Ultron ka response timeout ho gaya. Dobara bolo."
            recordChatEntry(ChatEntry(SENDER_ERROR, timeoutMessage))
            emit {
                it.putExtra(EXTRA_ERROR, timeoutMessage)
                    .putExtra(EXTRA_OPEN_SETTINGS, false)
            }
            setState(STATE_ONLINE, getString(R.string.core_hint_idle))
            scheduleRestart(RESTART_DELAY_MS)
        }
        thinkingWatchdog = watchdog
        mainHandler.postDelayed(watchdog, GEMINI_TIMEOUT_MS)

        val geminiKey = AetherPrefs.getGeminiKey(this)
        if (geminiKey.isBlank()) {
            mainHandler.removeCallbacks(watchdog)
            thinkingWatchdog = null
            isThinking = false
            val message = getString(R.string.missing_gemini_key)
            recordChatEntry(ChatEntry(SENDER_ERROR, message, true))
            emit {
                it.putExtra(EXTRA_ERROR, message)
                    .putExtra(EXTRA_OPEN_SETTINGS, true)
            }
            setState(STATE_ONLINE, getString(R.string.core_hint_idle))
            scheduleRestart(RESTART_DELAY_MS)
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
                mainHandler.removeCallbacks(watchdog)
                thinkingWatchdog = null
                activeCall = null
                isThinking = false

                conversationHistory.add(ConversationTurn("user", prompt))
                conversationHistory.add(ConversationTurn("model", reply))
                trimHistory()

                recordChatEntry(ChatEntry(SENDER_BOT, reply))
                emit { it.putExtra(EXTRA_BOT_REPLY, reply) }
                speakReply(reply, recordInChat = false)
            },
            onError = { errorText, isMissingKey ->
                if (isDestroying) return@sendMessage
                mainHandler.removeCallbacks(watchdog)
                thinkingWatchdog = null
                activeCall = null
                isThinking = false

                recordChatEntry(ChatEntry(SENDER_ERROR, errorText, isMissingKey))
                emit {
                    it.putExtra(EXTRA_ERROR, errorText)
                        .putExtra(EXTRA_OPEN_SETTINGS, isMissingKey)
                }
                setState(STATE_ONLINE, getString(R.string.core_hint_idle))
                scheduleRestart(RESTART_DELAY_MS)
            }
        )
    }

    private fun speakReply(text: String, recordInChat: Boolean) {
        if (isDestroying || text.isBlank()) {
            pendingCommandWindow = false
            setState(STATE_ONLINE, getString(R.string.core_hint_idle))
            scheduleRestart(RESTART_DELAY_MS)
            return
        }
        if (recordInChat) {
            recordChatEntry(ChatEntry(SENDER_BOT, text))
            emit { it.putExtra(EXTRA_BOT_REPLY, text) }
        }

        isThinking = false
        isSpeaking = true
        muteRecognizer()
        setState(STATE_SPEAKING, text)

        // Safety fallback: if ElevenLabs/Android TTS never fires onFinished,
        // release the speaking lock and resume listening anyway.
        armTtsWatchdog(text)

        ttsManager.speak(
            text = text,
            elevenLabsApiKey = AetherPrefs.getElevenLabsKey(this),
            voiceId = AetherPrefs.getVoiceId(this),
            onStart = {
                if (!isDestroying && isSpeaking) {
                    setState(STATE_SPEAKING, text)
                    // Speech actually started (possibly after a slow network call):
                    // re-arm from now so we never unmute mid-sentence.
                    armTtsWatchdog(text)
                }
            },
            onFinished = {
                if (!isDestroying) finishSpeaking()
            }
        )
    }

    /** Called from TTS onDone/onError OR the watchdog: always resumes listening. */
    private fun finishSpeaking() {
        clearTtsWatchdog()
        if (!isSpeaking) return
        isSpeaking = false
        val shouldOpenWindow = pendingCommandWindow
        pendingCommandWindow = false
        if (shouldOpenWindow) {
            openCommandWindow()
        }
        setState(STATE_ONLINE, getString(R.string.core_hint_idle))
        // Immediately resume silent standby after TTS (500ms avoids self-listening tail).
        scheduleRestart(RESTART_DELAY_MS)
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
        try {
            activeCall?.cancel()
        } catch (_: Exception) {
        }
        activeCall = null
        isThinking = false
    }

    private fun setState(state: String, caption: String) {
        currentState = state
        currentCaption = caption
        emit {
            it.putExtra(EXTRA_STATE, state)
                .putExtra(EXTRA_CAPTION, caption)
        }
    }

    private fun recordChatEntry(entry: ChatEntry) {
        chatEntries.add(entry)
        while (chatEntries.size > MAX_CHAT_ENTRIES) {
            chatEntries.removeAt(0)
        }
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

    private data class ChatEntry(
        val sender: String,
        val text: String,
        val actionOpenSettings: Boolean = false
    )

    companion object {
        const val ACTION_START = "com.aether.app.voice.START"
        const val ACTION_MIC_TAP = "com.aether.app.voice.MIC_TAP"
        const val ACTION_PROMPT = "com.aether.app.voice.PROMPT"
        const val ACTION_SET_MODES = "com.aether.app.voice.SET_MODES"
        const val ACTION_CLEAR_HISTORY = "com.aether.app.voice.CLEAR_HISTORY"
        const val ACTION_SYNC = "com.aether.app.voice.SYNC"
        const val ACTION_STATE = "com.aether.app.voice.STATE"

        const val EXTRA_STATE = "state"
        const val EXTRA_CAPTION = "caption"
        const val EXTRA_PARTIAL = "partial"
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
        private const val HEALTH_CHECK_INTERVAL_MS = 4_000L
        private const val RESTART_DELAY_MS = 500L
        private const val COMMAND_WINDOW_MS = 6_000L
        private const val PROMPT_MUTE_DURATION_MS = 450L
        private const val GEMINI_TIMEOUT_MS = 60_000L
        private const val MAX_HISTORY_TURNS = 20
        private const val MAX_CHAT_ENTRIES = 40

        private val WAKE_WORD_REGEX = Regex(
            "\\b(?:ultron|loki|aether)\\b",
            RegexOption.IGNORE_CASE
        )

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, UltronVoiceService::class.java).apply { action = ACTION_START }
            )
        }

        fun sendAction(context: Context, action: String, builder: (Intent) -> Unit = {}) {
            val intent = Intent(context, UltronVoiceService::class.java).apply {
                this.action = action
                builder(this)
            }
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: Exception) {
                context.startService(intent)
            }
        }
    }
}
