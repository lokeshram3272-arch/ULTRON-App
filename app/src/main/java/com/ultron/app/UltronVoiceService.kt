package com.ultron.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Foreground voice service using Android native SpeechRecognizer (fast, no mic popup loop).
 * VOICE ON = continuous listen -> Gemini-first CommandRouter -> TTS -> relisten.
 */
class UltronVoiceService : Service() {

    companion object {
        private const val TAG = "UltronVoice"
        private const val CHANNEL_ID = "ultron_voice_channel"
        private const val NOTIF_ID = 1001
        // SpeechRecognizer.ERROR_SERVER_DISCONNECTED (API 31+ constant; literal keeps minSdk 26 safe).
        private const val ERROR_SERVER_DISCONNECTED = 11

        // Existing actions (used by MainActivity / other callers)
        const val ACTION_START = "com.ultron.app.action.START_LISTEN"
        const val ACTION_STOP = "com.ultron.app.action.STOP_LISTEN"
        const val ACTION_COMMAND_RESULT = "com.ultron.app.action.COMMAND_RESULT"
        const val EXTRA_COMMAND = "extra_command"
        const val EXTRA_RESULT = "extra_result"
        const val EXTRA_SPOKEN = "extra_spoken"

        // Actions/extras used by VoiceCallActivity / overlay
        const val ACTION_START_LISTEN = "com.ultron.app.action.START_LISTEN" // alias of ACTION_START
        const val ACTION_MUTE = "com.ultron.app.action.MUTE"
        const val ACTION_UNMUTE = "com.ultron.app.action.UNMUTE"
        const val ACTION_END = "com.ultron.app.action.END"
        const val ACTION_STATE = "com.ultron.app.action.STATE"
        const val ACTION_HEARD = "com.ultron.app.action.HEARD"
        const val ACTION_LISTEN_ONCE = "com.ultron.app.action.LISTEN_ONCE"
        const val ACTION_SCREEN_CALL = "com.ultron.app.action.SCREEN_CALL"

        const val EXTRA_LISTENING = "extra_listening"
        const val EXTRA_MUTED = "extra_muted"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_HEARD = "extra_heard"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_CALLER_NAME = "extra_caller_name"
        const val EXTRA_CALL_GREETING = "extra_call_greeting"

        @Volatile var isRunning: Boolean = false
        @Volatile var isMuted: Boolean = false
        @Volatile var isManuallyStopped: Boolean = false
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var restartRunnable: Runnable? = null
    private var screeningRecognizer: SpeechRecognizer? = null
    private var screeningTimeout: Runnable? = null
    private var screeningCaptured: String = ""
    private var screeningActive: Boolean = false

    @Volatile private var isBackgroundMode = false
    @Volatile private var manualOnceMode = false
    @Volatile private var resumeBackgroundAfterManual = false
    @Volatile private var shouldListen = false
    @Volatile private var isHandlingCommand = false
    @Volatile private var lastPartial: String = ""

    private lateinit var router: CommandRouter

    override fun onCreate() {
        super.onCreate()
        router = CommandRouter(applicationContext)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_END -> {
                isManuallyStopped = true
                isBackgroundMode = false
                manualOnceMode = false
                resumeBackgroundAfterManual = false
                stopListeningInternal()
                broadcastState(listening = false, status = "Stopped", heard = "")
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE -> {
                isMuted = true
                isBackgroundMode = false
                resumeBackgroundAfterManual = false
                manualOnceMode = false
                stopListeningInternal(keepService = true)
                updateNotification("Muted")
                broadcastState(listening = false, status = "Muted", heard = "")
                return START_STICKY
            }
            ACTION_SCREEN_CALL -> {
                val caller = intent?.getStringExtra(EXTRA_CALLER_NAME)?.trim().orEmpty().ifBlank { "Caller" }
                val greeting = intent?.getStringExtra(EXTRA_CALL_GREETING)?.trim().orEmpty()
                    .ifBlank { CallHandler.DEFAULT_SCREENING_GREETING }
                startCallScreening(caller, greeting)
                return START_NOT_STICKY
            }
            ACTION_LISTEN_ONCE -> {
                isManuallyStopped = false
                isMuted = false
                if (isBackgroundMode && shouldListen) {
                    resumeBackgroundAfterManual = true
                }
                isBackgroundMode = false
                manualOnceMode = true
                startAsForeground("Ultron sun raha hai...")
                startListening()
                return START_NOT_STICKY
            }
            ACTION_UNMUTE, ACTION_START, ACTION_START_LISTEN -> {
                isManuallyStopped = false
                isMuted = false
                isBackgroundMode = true
                manualOnceMode = false
                resumeBackgroundAfterManual = false
                startAsForeground("Ultron sun raha hai...")
                startListening()
                return START_STICKY
            }
            else -> {
                isManuallyStopped = false
                isMuted = false
                isBackgroundMode = true
                manualOnceMode = false
                resumeBackgroundAfterManual = false
                startAsForeground("Ultron sun raha hai...")
                startListening()
                return START_STICKY
            }
        }
    }

    private fun startAsForeground(text: String) {
        val notification = buildNotification(text)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            // Fallback for OEM quirks: never crash the service.
            Log.e(TAG, "startForeground failed: ${e.message}", e)
            try { startForeground(NOTIF_ID, notification) } catch (_: Exception) {}
        }
        isRunning = true
    }

    private fun stopForegroundSafely() {
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
    }

    private fun startListening() {
        if (isManuallyStopped || isMuted) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            val msg = "SpeechRecognizer unavailable on this device."
            Log.e(TAG, msg)
            broadcastHeard(msg)
            broadcastState(listening = false, status = msg, heard = "")
            stopListeningInternal(keepService = false)
            return
        }
        shouldListen = true
        isRunning = true
        lastPartial = ""
        scheduleRecognizerStart(120L)
    }

    private fun scheduleRecognizerStart(delayMs: Long) {
        cancelScheduledRestart()
        val r = Runnable {
            restartRunnable = null
            startRecognizerNow()
        }
        restartRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun cancelScheduledRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    private fun startRecognizerNow() {
        if (!shouldListen || isMuted || isManuallyStopped || isHandlingCommand) return
        if (UltronTts.isSpeaking()) {
            scheduleRecognizerStart(350L)
            return
        }
        destroyRecognizer()
        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(applicationContext)
        } catch (e: Exception) {
            val msg = "SpeechRecognizer create failed: ${e.message}"
            Log.e(TAG, msg, e)
            broadcastHeard(msg)
            broadcastState(listening = false, status = msg, heard = "")
            stopListeningInternal(keepService = false)
            return
        }
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (!shouldListen || isMuted || isManuallyStopped) return
                val status = if (manualOnceMode) "Listening..." else "Listening..."
                broadcastState(listening = true, status = status, heard = "")
                updateNotification("Sun raha hoon...")
            }

            override fun onBeginningOfSpeech() {
                broadcastState(listening = true, status = "Hearing...", heard = lastPartial)
            }

            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                broadcastState(listening = true, status = "Processing...", heard = lastPartial)
            }

            override fun onError(error: Int) {
                if (isMuted || isManuallyStopped || !shouldListen) return
                val code = speechErrorName(error)
                Log.w(TAG, "SpeechRecognizer error: $code ($error)")
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        // Silence/no clear words: restart quietly (no chat spam).
                        broadcastState(listening = shouldListen, status = "Listening...", heard = "")
                        scheduleRecognizerStart(250L)
                    }
                    ERROR_SERVER_DISCONNECTED -> {
                        // Error 11 (ERROR_SERVER_DISCONNECTED): transient STT server drop.
                        // Never spam chat bubbles — destroy and recreate the recognizer silently.
                        destroyRecognizer()
                        broadcastState(listening = shouldListen, status = "Listening...", heard = "")
                        scheduleRecognizerStart(600L)
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_CLIENT -> {
                        broadcastState(listening = shouldListen, status = "Listening...", heard = "")
                        scheduleRecognizerStart(700L)
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        val msg = "Mic permission missing (SpeechRecognizer)."
                        broadcastHeard(msg)
                        broadcastState(listening = false, status = msg, heard = "")
                        stopListeningInternal(keepService = false)
                    }
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> {
                        broadcastHeard("SpeechRecognizer: $code")
                        broadcastState(listening = shouldListen, status = "Listening...", heard = "")
                        scheduleRecognizerStart(1200L)
                    }
                    else -> {
                        broadcastHeard("SpeechRecognizer: $code")
                        broadcastState(listening = shouldListen, status = "Listening...", heard = "")
                        scheduleRecognizerStart(700L)
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                val text = extractResultText(results)
                handleFinalResult(text)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = extractResultText(partialResults)
                if (partial.isNotBlank()) {
                    lastPartial = partial
                    broadcastState(listening = true, status = "Heard: ${partial.take(60)}", heard = partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            // Keep dictation responsive; do not wait forever.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        }
        try {
            sr.startListening(intent)
        } catch (e: Exception) {
            val msg = "SpeechRecognizer start failed: ${e.message}"
            Log.e(TAG, msg, e)
            broadcastHeard(msg)
            broadcastState(listening = false, status = msg, heard = "")
            stopListeningInternal(keepService = false)
        }
    }

    private fun handleFinalResult(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) {
            if (shouldListen && !isMuted && !isManuallyStopped) scheduleRecognizerStart(250L)
            return
        }
        Log.i(TAG, "Heard: $clean")
        broadcastHeard("Heard: $clean")
        handleCommand(clean)
    }

    private fun extractResultText(bundle: Bundle?): String {
        val matches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        return matches?.firstOrNull()?.trim().orEmpty()
    }

    private fun speechErrorName(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
        ERROR_SERVER_DISCONNECTED -> "ERROR_SERVER_DISCONNECTED"
        else -> "ERROR_UNKNOWN_$error"
    }

    private fun destroyRecognizer() {
        val sr = recognizer ?: return
        recognizer = null
        try { sr.setRecognitionListener(null) } catch (_: Exception) {}
        try { sr.cancel() } catch (_: Exception) {}
        try { sr.destroy() } catch (_: Exception) {}
    }

    private fun stopListeningInternal(keepService: Boolean = false) {
        shouldListen = false
        cancelScheduledRestart()
        destroyRecognizer()
        if (!keepService) {
            isRunning = false
        } else {
            // Service stays foreground for state; no active recognizer.
            isRunning = keepService && !isManuallyStopped
        }
    }

    private fun isWakeToggleTranscript(text: String): Boolean {
        val c = " ${text.trim().lowercase(Locale.ROOT)} "
        return listOf(
            "wake word on", "wake word off", "wake word enable", "wake word disable",
            "sirf ultron par suno", "normal mode", "वेक वर्ड ऑन", "वेक वर्ड ऑफ",
            "सिर्फ अल्ट्रॉन पर सुनो", "सामान्य मोड"
        ).any { c.contains(it) }
    }

    /** Returns null when the wake-word gate is ON but no wake phrase is present. */
    private fun stripWakePhrase(text: String): String? {
        val c = text.trim()
        val hasWake = Regex(
            "(?i)(?:hey\\s+)?(?:ultron|loke|lokesh)|हे\\s*(?:अल्ट्रॉन|लोकेश)|अल्ट्रॉन|अल्ट्रान|लोकेश"
        ).containsMatchIn(c)
        if (!hasWake) return null
        if (isWakeToggleTranscript(c)) return c
        val cleaned = c.replace(Regex("(?i)\\b(?:hey\\s+)?(?:ultron|loke|lokesh)\\b"), " ")
            .replace(Regex("(?:हे\\s*)?(?:अल्ट्रॉन|अल्ट्रान|लोकेश)"), " ")
            .replace(Regex("\\s*[,:.!]+\\s*"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.ifBlank { c }
    }

    private fun handleCommand(command: String) {
        if (isManuallyStopped) return
        val heard = command.trim()
        val wakeEnabled = Prefs.isWakeWordEnabled(applicationContext)
        val forwarded = if (wakeEnabled && !isWakeToggleTranscript(heard)) {
            val stripped = stripWakePhrase(heard)
            if (stripped == null) {
                Log.i(TAG, "Wake word filter: ignored '$heard'")
                broadcastState(listening = shouldListen && !isMuted, status = "Waiting for 'Ultron'...", heard = "")
                if (shouldListen && !isMuted && !isManuallyStopped) scheduleRecognizerStart(250L)
                return
            }
            stripped
        } else heard

        Log.i(TAG, "Command: $forwarded")
        updateNotification("Command: ${forwarded.take(60)}")
        broadcastState(listening = true, status = "Processing...", heard = heard)
        isHandlingCommand = true
        // Pause recognizer while routing/TTS to avoid echo/self-trigger.
        cancelScheduledRestart()
        destroyRecognizer()

        // Smart hybrid brain (action or friendly chat). Async for chat replies.
        router.handleUserMessage(forwarded) { result ->
            val finalText = result.text.ifBlank { "Main yahin hoon, batao na." }
            Log.i(TAG, "Result: $finalText")
            updateNotification(finalText.take(100))

            if (result.speak && !isManuallyStopped) {
                broadcastState(listening = shouldListen && !isMuted, status = "Speaking...", heard = heard)
                UltronTts.speak(applicationContext, finalText) {
                    mainHandler.post {
                        isHandlingCommand = false
                        afterCommandFinished()
                    }
                }
            } else {
                isHandlingCommand = false
                mainHandler.post {
                    broadcastState(listening = shouldListen && !isMuted, status = finalText.take(80), heard = heard)
                    afterCommandFinished()
                }
            }

            // Broadcast result to UI (MainActivity can listen). Mark as spoken so UI won't double-speak.
            val b = Intent(ACTION_COMMAND_RESULT).apply {
                setPackage(packageName)
                putExtra(EXTRA_COMMAND, forwarded)
                putExtra(EXTRA_RESULT, finalText)
                putExtra(EXTRA_SPOKEN, result.speak)
            }
            sendBroadcast(b)
        }
    }

    private fun afterCommandFinished() {
        if (isManuallyStopped || isMuted) {
            broadcastState(listening = false, status = if (isMuted) "Muted" else "Stopped", heard = "")
            return
        }
        if (isBackgroundMode) {
            shouldListen = true
            isRunning = true
            broadcastState(listening = true, status = "Listening...", heard = "")
            updateNotification("Sun raha hoon...")
            scheduleRecognizerStart(450L)
            return
        }
        // Manual-once finished: resume previous continuous mode if requested.
        if (resumeBackgroundAfterManual) {
            resumeBackgroundAfterManual = false
            isBackgroundMode = true
            manualOnceMode = false
            shouldListen = true
            isRunning = true
            broadcastState(listening = true, status = "Listening...", heard = "")
            updateNotification("Sun raha hoon...")
            scheduleRecognizerStart(450L)
            return
        }
        manualOnceMode = false
        shouldListen = false
        isRunning = false
        broadcastState(listening = false, status = "Tap avatar to listen", heard = "")
        stopForegroundSafely()
        // Keep service alive for callbacks; don't force-stop.
    }

    // ---- iPhone-style call screening (only when CALL AUTO is ON) ----

    private fun startCallScreening(caller: String, greeting: String) {
        isHandlingCommand = true
        screeningActive = true
        screeningCaptured = ""
        cancelScheduledRestart()
        destroyRecognizer()
        destroyScreeningRecognizer()
        startAsForeground("Call screening: $caller")
        UltronTts.init(applicationContext)
        UltronTts.speak(applicationContext, greeting) {
            mainHandler.post {
                if (screeningActive) beginScreeningListen(caller)
            }
        }
    }

    private fun destroyScreeningRecognizer() {
        val sr = screeningRecognizer ?: return
        screeningRecognizer = null
        try { sr.setRecognitionListener(null) } catch (_: Exception) {}
        try { sr.cancel() } catch (_: Exception) {}
        try { sr.destroy() } catch (_: Exception) {}
    }

    private fun beginScreeningListen(caller: String) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            finishCallScreening(caller)
            return
        }
        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(applicationContext)
        } catch (e: Exception) {
            Log.w(TAG, "Screening recognizer create failed: ${e.message}")
            finishCallScreening(caller)
            return
        }
        screeningRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                broadcastState(listening = false, status = "Call screening: sun raha hoon...", heard = "")
            }

            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                Log.w(TAG, "Call screening STT error: ${speechErrorName(error)} ($error)")
                if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) finishCallScreening(caller)
            }

            override fun onResults(results: Bundle?) {
                val text = extractResultText(results)
                if (text.isNotBlank()) screeningCaptured = text
                finishCallScreening(caller)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = extractResultText(partialResults)
                if (partial.isNotBlank()) screeningCaptured = partial
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        }
        try {
            sr.startListening(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Screening startListening failed: ${e.message}")
            finishCallScreening(caller)
            return
        }
        val timeout = Runnable {
            if (screeningActive) finishCallScreening(caller)
        }
        screeningTimeout = timeout
        mainHandler.postDelayed(timeout, 9500L)
    }

    private fun finishCallScreening(caller: String) {
        if (!screeningActive) return
        screeningActive = false
        screeningTimeout?.let { mainHandler.removeCallbacks(it) }
        screeningTimeout = null
        destroyScreeningRecognizer()
        try {
            val tm = getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            tm?.endCall()
        } catch (e: Exception) {
            Log.w(TAG, "Call screening endCall failed: ${e.message}")
        }
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            @Suppress("DEPRECATION")
            if (am != null) am.isSpeakerphoneOn = false
        } catch (_: Exception) {}

        val summary = screeningCaptured.trim().ifBlank { "koi response nahi mila" }
        val report = "$caller ka call aaya tha — unka message: $summary."
        Log.i(TAG, "Call screening summary: $report")
        broadcastHeard(report)
        UltronTts.speak(applicationContext, report) {
            mainHandler.post {
                isHandlingCommand = false
                afterCommandFinished()
            }
        }
    }

    override fun onDestroy() {
        isManuallyStopped = true
        screeningActive = false
        screeningTimeout?.let { mainHandler.removeCallbacks(it) }
        screeningTimeout = null
        destroyScreeningRecognizer()
        stopListeningInternal(keepService = false)
        broadcastState(listening = false, status = "Stopped", heard = "")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun broadcastState(listening: Boolean, status: String, heard: String) {
        val i = Intent(ACTION_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_LISTENING, listening)
            putExtra(EXTRA_MUTED, isMuted)
            putExtra(EXTRA_STATUS, status)
            putExtra(EXTRA_HEARD, heard)
        }
        sendBroadcast(i)
    }

    /** Pushes heard/final text or real errors into the chat log. */
    private fun broadcastHeard(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val i = Intent(ACTION_HEARD).apply {
            setPackage(packageName)
            putExtra(EXTRA_TEXT, t)
        }
        sendBroadcast(i)
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        try {
            nm.notify(NOTIF_ID, buildNotification(text))
        } catch (_: Exception) {}
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ultron Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ultron continuous voice listening (native SpeechRecognizer)"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Ultron Voice")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_ultron)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }
}
