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
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import okhttp3.Call
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Foreground voice service for Ultron.
 *
 * - Single continuous listening session via AudioRecord (mic opened once) with a
 *   simple energy VoiceActivityDetector. No SpeechRecognizer restart loop, no
 *   RecognizerIntent popup, no vibration/haptic calls.
 * - STRICT wake-word gating: captured utterances are sent to Gemini with an
 *   instruction to IGNORE audio that does not contain "ultron/loki/aether".
 *   "Ultron, <command>" is executed; "Ultron" alone opens a 6s command window
 *   with "Ji Lokesh, boliye".
 * - While TTS is speaking or Gemini is thinking, captured audio is discarded
 *   (no self-listening). After TTS finishes, listening resumes immediately.
 */
class UltronVoiceService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var ttsManager: AetherTtsManager

    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    private val running = AtomicBoolean(false)

    private var activeCall: Call? = null
    private var isForegroundStarted = false
    private var isDestroying = false
    private var isSpeaking = false
    private var isThinking = false
    private var sessionActive = false
    private var muted = false

    private var isCommandWindow = false
    private var commandWindowRunnable: Runnable? = null
    private var pendingCommandWindow = false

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
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
            setReferenceCounted(false)
        }
        ttsManager = AetherTtsManager(this)
        startAsForeground()
        acquireWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        acquireWakeLock()
        when (intent?.action) {
            ACTION_START_SESSION -> startSession()
            ACTION_END_SESSION -> endSession()
            ACTION_MUTE -> setMuted(true)
            ACTION_UNMUTE -> setMuted(false)
            ACTION_TOGGLE_MUTE -> setMuted(!muted)
            ACTION_MIC_TAP -> onMicTapped()
            ACTION_MINIMIZE -> { /* activity handles moveTaskToBack; service stays alive */ }
            ACTION_PROMPT -> {
                val text = intent.getStringExtra(EXTRA_TEXT).orEmpty().trim()
                if (text.isNotEmpty()) {
                    clearCommandWindow(); pendingCommandWindow = false; handleCommand(text)
                }
            }
            ACTION_SET_MODES -> {
                visionMode = intent.getBooleanExtra(EXTRA_VISION, visionMode)
                pilotMode = intent.getBooleanExtra(EXTRA_PILOT, pilotMode)
                emit { it.putExtra(EXTRA_VISION, visionMode).putExtra(EXTRA_PILOT, pilotMode) }
            }
            ACTION_CLEAR_HISTORY -> {
                clearCommandWindow(); pendingCommandWindow = false; cancelActiveWork()
                conversationHistory.clear(); chatEntries.clear(); emitChatSnapshot()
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
            else -> { /* keep alive */ }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onDestroy() {
        isDestroying = true
        clearCommandWindow()
        ttsWatchdog?.let { mainHandler.removeCallbacks(it) }
        thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }
        cancelActiveWork()
        stopAudioLoop()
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
        return builder
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(0, "Stop", stopIntent).build())
            .build()
    }

    private fun refreshNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        try { nm.notify(NOTIFICATION_ID, buildNotification()) } catch (_: Exception) {}
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun acquireWakeLock() {
        try { if (!wakeLock.isHeld) wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS) } catch (_: Exception) {}
    }
    private fun releaseWakeLock() { try { if (wakeLock.isHeld) wakeLock.release() } catch (_: Exception) {} }

    // ---------------- Session control ----------------

    private fun startSession() {
        if (!hasMicPermission()) {
            emit { it.putExtra(EXTRA_ERROR, "Microphone permission required.").putExtra(EXTRA_OPEN_SETTINGS, false) }
            return
        }
        if (sessionActive && audioThread?.isAlive == true) {
            if (muted) setMuted(false)
            emitSessionState()
            return
        }
        sessionActive = true
        muted = false
        emitSessionState()
        refreshNotification()
        startAudioLoop()
        setState(STATE_LISTENING, "Listening... say \"Ultron\"")
    }

    private fun endSession() {
        sessionActive = false
        muted = false
        clearCommandWindow(); pendingCommandWindow = false
        cancelActiveWork()
        ttsManager.stop(); clearTtsWatchdog(); isSpeaking = false
        stopAudioLoop()
        emitSessionState()
        refreshNotification()
        setState(STATE_ONLINE, getString(R.string.core_hint_idle))
    }

    private fun setMuted(value: Boolean) {
        muted = value
        if (muted) {
            // Stop mic capture while muted (no rapid restart loop; user action resumes).
            stopAudioLoop()
            setState(STATE_ONLINE, "Muted")
        } else {
            if (sessionActive && !isSpeaking && !isThinking) {
                startAudioLoop()
                setState(STATE_LISTENING, "Listening... say \"Ultron\"")
            }
        }
        emitSessionState()
        refreshNotification()
    }

    private fun onMicTapped() {
        if (!sessionActive) { startSession(); return }
        if (muted) { setMuted(false); return }
        // active unmuted session: treat as interrupt + open command window listen
        ttsManager.stop(); clearTtsWatchdog(); isSpeaking = false; isThinking = false
        cancelActiveWork(); clearCommandWindow()
        isCommandWindow = true
        scheduleCommandWindowExpiry()
        setState(STATE_LISTENING, "Listening...")
    }

    private fun emitSessionState() {
        emit { it.putExtra(EXTRA_SESSION_ACTIVE, sessionActive).putExtra(EXTRA_MUTED, muted)
            .putExtra(EXTRA_STATE, currentState).putExtra(EXTRA_CAPTION, currentCaption) }
    }

    // ---------------- AudioRecord continuous loop (single mic open) ----------------

    private fun startAudioLoop() {
        stopAudioLoop()
        if (!hasMicPermission()) return
        running.set(true)
        audioThread = Thread({ audioLoop() }, "ultron-audio-vad").also { it.start() }
    }

    private fun stopAudioLoop() {
        running.set(false)
        try { audioThread?.join(600) } catch (_: Exception) {}
        audioThread = null
        try { audioRecord?.stop() } catch (_: Exception) {}
        try { audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
    }

    private fun audioLoop() {
        val sampleRate = 16000
        val channel = AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channel, format)
        val bufSize = maxOf(minBuf, sampleRate) // ~1s
        val recorder = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, channel, format, bufSize)
        } catch (_: Exception) { null } ?: return
        if (recorder.state != AudioRecord.STATE_INITIALIZED) { try { recorder.release() } catch (_: Exception) {}; return }
        audioRecord = recorder
        try { recorder.startRecording() } catch (_: Exception) { try { recorder.release() } catch (_: Exception) {}; audioRecord = null; return }

        val frame = ShortArray(1024)
        val speechBuf = ByteArrayOutputStream()
        var speechMs = 0L
        var silenceMs = 0L
        var inSpeech = false
        val frameMs = (1000L * frame.size) / sampleRate
        var lastAmpEmit = 0L

        while (running.get() && !isDestroying) {
            val n = try { recorder.read(frame, 0, frame.size) } catch (_: Exception) { -1 }
            if (n <= 0) continue
            val rms = rms(frame, n)
            val now = System.currentTimeMillis()
            if (now - lastAmpEmit > 120L) {
                lastAmpEmit = now
                val amp = ((rms / 1800.0).coerceIn(0.0, 1.0)).toFloat()
                mainHandler.post { emit { it.putExtra(EXTRA_AMPLITUDE, amp) } }
            }

            val activeListen = sessionActive && !muted && !isSpeaking && !isThinking
            if (!activeListen) {
                // discard audio while muted/speaking/thinking; keep mic open
                if (inSpeech) { inSpeech = false; speechBuf.reset(); speechMs = 0L; silenceMs = 0L }
                continue
            }

            val isVoice = rms > VAD_THRESHOLD
            if (isVoice) {
                inSpeech = true
                silenceMs = 0L
                speechMs += frameMs
                appendPcm(speechBuf, frame, n)
                // cap utterance length
                if (speechMs >= MAX_UTTERANCE_MS) {
                    val bytes = speechBuf.toByteArray(); speechBuf.reset(); inSpeech = false; speechMs = 0; silenceMs = 0
                    dispatchUtterance(bytes, sampleRate)
                }
            } else if (inSpeech) {
                silenceMs += frameMs
                appendPcm(speechBuf, frame, n)
                if (silenceMs >= END_SILENCE_MS) {
                    val bytes = speechBuf.toByteArray(); speechBuf.reset(); inSpeech = false
                    val dur = speechMs; speechMs = 0; silenceMs = 0
                    if (dur >= MIN_SPEECH_MS) dispatchUtterance(bytes, sampleRate)
                }
            } else {
                // idle silence: keep buffer empty
                if (speechBuf.size() > 0) speechBuf.reset()
            }
        }

        try { recorder.stop() } catch (_: Exception) {}
        try { recorder.release() } catch (_: Exception) {}
        if (audioRecord === recorder) audioRecord = null
    }

    private fun rms(frame: ShortArray, n: Int): Double {
        var sum = 0.0
        for (i in 0 until n) { val v = frame[i].toDouble(); sum += v * v }
        return sqrt(sum / n)
    }

    private fun appendPcm(out: ByteArrayOutputStream, frame: ShortArray, n: Int) {
        for (i in 0 until n) {
            val s = frame[i].toInt()
            out.write(s and 0xFF)
            out.write((s shr 8) and 0xFF)
        }
        // safety cap ~30s
        if (out.size() > 16000 * 2 * 30) {
            val arr = out.toByteArray()
            out.reset()
            out.write(arr, arr.size - 16000 * 2 * 20, 16000 * 2 * 20)
        }
    }

    private fun dispatchUtterance(pcm: ByteArray, sampleRate: Int) {
        if (pcm.isEmpty() || isDestroying) return
        if (!sessionActive || muted || isSpeaking || isThinking) return
        val wav = pcmToWav(pcm, sampleRate)
        val b64 = android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)
        mainHandler.post { handleAudioCommand(b64) }
    }

    private fun pcmToWav(pcm: ByteArray, sampleRate: Int): ByteArray {
        val total = 36 + pcm.size
        val out = ByteArrayOutputStream(total + 8)
        fun w32(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF); out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF) }
        fun w16(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }
        out.write("RIFF".toByteArray()); w32(total); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); w32(16); w16(1); w16(1); w32(sampleRate); w32(sampleRate * 2); w16(2); w16(16)
        out.write("data".toByteArray()); w32(pcm.size); out.write(pcm)
        return out.toByteArray()
    }

    // ---------------- Text command (typed chat) ----------------

    private fun handleCommand(prompt: String) {
        if (isDestroying || prompt.isBlank()) return
        cancelActiveWork()
        isThinking = true
        setState(STATE_THINKING, getString(R.string.thinking_text))
        recordChatEntry(ChatEntry(SENDER_USER, prompt))
        emit { it.putExtra(EXTRA_USER_MESSAGE, prompt) }

        val watchdog = Runnable {
            if (!isThinking) return@Runnable
            try { activeCall?.cancel() } catch (_: Exception) {}
            activeCall = null; isThinking = false
            val msg = "Ultron ka response timeout ho gaya. Dobara bolo."
            recordChatEntry(ChatEntry(SENDER_ERROR, msg)); emit { it.putExtra(EXTRA_ERROR, msg).putExtra(EXTRA_OPEN_SETTINGS, false) }
            setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
        }
        thinkingWatchdog = watchdog
        mainHandler.postDelayed(watchdog, GEMINI_TIMEOUT_MS)

        val geminiKey = AetherPrefs.getGeminiKey(this)
        if (geminiKey.isBlank()) {
            mainHandler.removeCallbacks(watchdog); thinkingWatchdog = null; isThinking = false
            val message = getString(R.string.missing_gemini_key)
            recordChatEntry(ChatEntry(SENDER_ERROR, message, true))
            emit { it.putExtra(EXTRA_ERROR, message).putExtra(EXTRA_OPEN_SETTINGS, true) }
            setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, getString(R.string.core_hint_idle)); return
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
                thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }; thinkingWatchdog = null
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
                thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }; thinkingWatchdog = null
                activeCall = null; isThinking = false
                recordChatEntry(ChatEntry(SENDER_ERROR, errorText, isMissingKey))
                emit { it.putExtra(EXTRA_ERROR, errorText).putExtra(EXTRA_OPEN_SETTINGS, isMissingKey) }
                setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
            }
        )
    }

    // ---------------- Gemini audio command handling (wake-word gated by instruction) ----------------

    private fun handleAudioCommand(audioBase64: String) {
        if (isDestroying || isThinking || isSpeaking) return
        cancelActiveWork()
        isThinking = true
        setState(STATE_THINKING, getString(R.string.thinking_text))

        val watchdog = Runnable {
            if (!isThinking) return@Runnable
            try { activeCall?.cancel() } catch (_: Exception) {}
            activeCall = null; isThinking = false
            val msg = "Ultron ka response timeout ho gaya. Dobara bolo."
            recordChatEntry(ChatEntry(SENDER_ERROR, msg)); emit { it.putExtra(EXTRA_ERROR, msg).putExtra(EXTRA_OPEN_SETTINGS, false) }
            setState(STATE_LISTENING, "Listening... say \"Ultron\"")
        }
        thinkingWatchdog = watchdog
        mainHandler.postDelayed(watchdog, GEMINI_TIMEOUT_MS)

        val geminiKey = AetherPrefs.getGeminiKey(this)
        if (geminiKey.isBlank()) {
            mainHandler.removeCallbacks(watchdog); thinkingWatchdog = null; isThinking = false
            val message = getString(R.string.missing_gemini_key)
            recordChatEntry(ChatEntry(SENDER_ERROR, message, true))
            emit { it.putExtra(EXTRA_ERROR, message).putExtra(EXTRA_OPEN_SETTINGS, true) }
            setState(STATE_ONLINE, "API key missing"); return
        }

        val historySnapshot = conversationHistory.toList()
        val windowHint = if (isCommandWindow) "A wake word was already heard. The next utterance is the user's command." else "Only act if wake word ultron/loki/aether is clearly spoken."
        GeminiClient.sendAudioMessage(
            context = applicationContext,
            apiKey = geminiKey,
            history = historySnapshot,
            audioBase64 = audioBase64,
            mimeType = "audio/wav",
            instruction = windowHint,
            visionModeActive = visionMode,
            pilotModeActive = pilotMode,
            onCallCreated = { call -> activeCall = call },
            onSuccess = { reply ->
                if (isDestroying) return@sendAudioMessage
                thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }; thinkingWatchdog = null
                activeCall = null; isThinking = false
                handleModelReply(reply)
            },
            onError = { errorText, isMissingKey ->
                if (isDestroying) return@sendAudioMessage
                thinkingWatchdog?.let { mainHandler.removeCallbacks(it) }; thinkingWatchdog = null
                activeCall = null; isThinking = false
                recordChatEntry(ChatEntry(SENDER_ERROR, errorText, isMissingKey))
                emit { it.putExtra(EXTRA_ERROR, errorText).putExtra(EXTRA_OPEN_SETTINGS, isMissingKey) }
                setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
            }
        )
    }

    private fun handleModelReply(raw: String) {
        val reply = raw.trim()
        val upper = reply.uppercase(Locale.ROOT)
        if (upper == "IGNORE" || upper == "[[IGNORE]]" || reply.isBlank()) {
            // Ambient/no-wake-word audio: do nothing, keep listening silently.
            if (isCommandWindow) {
                // command window heard nothing useful; keep window until expiry
                setState(STATE_LISTENING, "Listening...")
            } else {
                setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
            }
            return
        }
        if (upper == "WAKE_ONLY" || upper == "[[WAKE_ONLY]]") {
            clearCommandWindow(); pendingCommandWindow = true
            speakReply("Ji Lokesh, boliye", recordInChat = false)
            return
        }
        // Real command reply
        clearCommandWindow(); pendingCommandWindow = false
        // Try to split "TRANSCRIPT: ...\nREPLY: ..." format
        val transcript = Regex("(?im)^TRANSCRIPT:\\s*(.+)$").find(reply)?.groupValues?.get(1)?.trim().orEmpty()
        val answer = Regex("(?is)^REPLY:\\s*(.+)$").find(reply)?.groupValues?.get(1)?.trim()
            ?: reply.replace(Regex("(?im)^TRANSCRIPT:.*$"), "").trim().ifBlank { reply }
        if (transcript.isNotBlank() && !transcript.equals("IGNORE", true)) {
            recordChatEntry(ChatEntry(SENDER_USER, transcript))
            emit { it.putExtra(EXTRA_TRANSCRIPT, transcript); it.putExtra(EXTRA_USER_MESSAGE, transcript) }
        }
        conversationHistory.add(ConversationTurn("user", transcript.ifBlank { "(voice command)" }))
        conversationHistory.add(ConversationTurn("model", answer))
        trimHistory()
        recordChatEntry(ChatEntry(SENDER_BOT, answer))
        emit { it.putExtra(EXTRA_BOT_REPLY, answer) }
        speakReply(answer, recordInChat = false)
    }

    // ---------------- TTS ----------------

    private fun speakReply(text: String, recordInChat: Boolean) {
        if (isDestroying || text.isBlank()) {
            pendingCommandWindow = false
            setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
            return
        }
        if (recordInChat) {
            recordChatEntry(ChatEntry(SENDER_BOT, text)); emit { it.putExtra(EXTRA_BOT_REPLY, text) }
        }
        isThinking = false; isSpeaking = true
        setState(STATE_SPEAKING, text)
        armTtsWatchdog(text)
        ttsManager.speak(
            text = text,
            elevenLabsApiKey = AetherPrefs.getElevenLabsKey(this),
            voiceId = AetherPrefs.getVoiceId(this),
            onStart = { if (!isDestroying && isSpeaking) { setState(STATE_SPEAKING, text); armTtsWatchdog(text) } },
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
            scheduleCommandWindowExpiry()
            setState(STATE_LISTENING, "Listening...")
        } else {
            setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
        }
        // AudioRecord loop is still running (single continuous session) — it will
        // resume processing frames automatically because isSpeaking is now false.
    }

    private fun scheduleCommandWindowExpiry() {
        commandWindowRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!isCommandWindow || isDestroying) return@Runnable
            isCommandWindow = false
            setState(if (sessionActive) STATE_LISTENING else STATE_ONLINE, if (sessionActive) "Listening... say \"Ultron\"" else getString(R.string.core_hint_idle))
        }
        commandWindowRunnable = r
        mainHandler.postDelayed(r, COMMAND_WINDOW_MS)
    }

    private fun clearCommandWindow() {
        commandWindowRunnable?.let { mainHandler.removeCallbacks(it) }; commandWindowRunnable = null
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

    // ---------------- helpers ----------------

    private fun setState(state: String, caption: String) {
        currentState = state; currentCaption = caption
        emit { it.putExtra(EXTRA_STATE, state).putExtra(EXTRA_CAPTION, caption)
            .putExtra(EXTRA_SESSION_ACTIVE, sessionActive).putExtra(EXTRA_MUTED, muted) }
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
        private const val WAKE_LOCK_TAG = "Ultron::ContinuousVoice"
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60 * 1_000L
        private const val GEMINI_TIMEOUT_MS = 60_000L
        private const val MAX_HISTORY_TURNS = 20
        private const val MAX_CHAT_ENTRIES = 40
        private const val COMMAND_WINDOW_MS = 6_000L

        // VAD tuning
        private const val VAD_THRESHOLD = 900.0
        private const val END_SILENCE_MS = 900L
        private const val MIN_SPEECH_MS = 450L
        private const val MAX_UTTERANCE_MS = 12_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, UltronVoiceService::class.java))
        }
        fun sendAction(context: Context, action: String, builder: (Intent) -> Unit = {}) {
            val intent = Intent(context, UltronVoiceService::class.java).apply { this.action = action; builder(this) }
            try { ContextCompat.startForegroundService(context, intent) } catch (_: Exception) { try { context.startService(intent) } catch (_: Exception) {} }
        }
    }
}
