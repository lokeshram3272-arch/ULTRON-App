package com.ultron.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * 9. UltronVoiceService - foreground microphone service.
 * Uses direct SpeechRecognizer (no mic popup), continuous restart loop
 * after onResults/onError, wired directly to CommandRouter.
 */
class UltronVoiceService : Service() {

    companion object {
        private const val TAG = "UltronVoice"
        private const val CHANNEL_ID = "ultron_voice_channel"
        private const val NOTIF_ID = 1001

        // Existing actions (used by MainActivity / other callers)
        const val ACTION_START = "com.ultron.app.action.START_LISTEN"
        const val ACTION_STOP = "com.ultron.app.action.STOP_LISTEN"
        const val ACTION_COMMAND_RESULT = "com.ultron.app.action.COMMAND_RESULT"
        const val EXTRA_COMMAND = "extra_command"
        const val EXTRA_RESULT = "extra_result"

        // Actions/extras used by VoiceCallActivity
        const val ACTION_START_LISTEN = "com.ultron.app.action.START_LISTEN" // alias of ACTION_START
        const val ACTION_MUTE = "com.ultron.app.action.MUTE"
        const val ACTION_UNMUTE = "com.ultron.app.action.UNMUTE"
        const val ACTION_END = "com.ultron.app.action.END"
        const val ACTION_STATE = "com.ultron.app.action.STATE"

        const val EXTRA_LISTENING = "extra_listening"
        const val EXTRA_MUTED = "extra_muted"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_HEARD = "extra_heard"

        @Volatile var isRunning: Boolean = false
        @Volatile var isMuted: Boolean = false
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var shouldListen = false
    private lateinit var router: CommandRouter

    override fun onCreate() {
        super.onCreate()
        router = CommandRouter(applicationContext)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_END -> {
                stopListening()
                broadcastState(listening = false, status = "Stopped", heard = "")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE -> {
                isMuted = true
                pauseListening()
                updateNotification("Muted")
                broadcastState(listening = false, status = "Muted", heard = "")
                return START_STICKY
            }
            ACTION_UNMUTE, ACTION_START, ACTION_START_LISTEN -> {
                startAsForeground(if (isMuted) "Ultron sun raha hai..." else "Ultron sun raha hai...")
                if (intent?.action == ACTION_UNMUTE) isMuted = false
                if (intent?.action == ACTION_START || intent?.action == ACTION_START_LISTEN) isMuted = false
                startListening()
                return START_STICKY
            }
            else -> {
                // Default: start listening (safe for null action start)
                startAsForeground("Ultron sun raha hai...")
                isMuted = false
                startListening()
                return START_STICKY
            }
        }
    }

    private fun startAsForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        isRunning = true
    }

    private fun startListening() {
        shouldListen = true
        isMuted = false
        broadcastState(listening = true, status = "Ultron is listening...", heard = "")
        mainHandler.post { startRecognizerSafely() }
    }

    private fun pauseListening() {
        shouldListen = false
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        // keep service running (foreground) but not listening
        isRunning = true
    }

    private fun startRecognizerSafely() {
        if (!shouldListen || isMuted) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            updateNotification("Speech recognition available nahi hai.")
            broadcastState(listening = false, status = "Speech recognition unavailable", heard = "")
            scheduleRestart(2000)
            return
        }
        try {
            destroyRecognizer()
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(listener)
            }
            recognizer?.startListening(buildRecognizerIntent())
            updateNotification("Sun raha hoon... bolo bhai.")
            broadcastState(listening = true, status = "Ultron is listening...", heard = "")
            Log.i(TAG, "Recognizer started")
        } catch (e: Exception) {
            Log.e(TAG, "Start failed: ${e.message}", e)
            broadcastState(listening = false, status = "Mic start error, retrying...", heard = "")
            scheduleRestart(1200)
        }
    }

    private fun buildRecognizerIntent(): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            Log.i(TAG, "Ready for speech")
            broadcastState(listening = true, status = "Listening...", heard = "")
        }

        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}

        override fun onError(error: Int) {
            val name = errorName(error)
            Log.w(TAG, "Recognizer error: $name ($error)")
            broadcastState(listening = shouldListen && !isMuted, status = "Retrying ($name)...", heard = "")
            // Continuous restart loop for all errors (silence, no match, busy, etc.)
            val delay = when (error) {
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                SpeechRecognizer.ERROR_CLIENT -> 1000L
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 300L
                else -> 700L
            }
            scheduleRestart(delay)
        }

        override fun onResults(results: Bundle?) {
            val text = extractBestResult(results)
            if (!text.isNullOrBlank()) {
                handleCommand(text)
            }
            // Continuous restart loop after result.
            scheduleRestart(300)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = extractBestResult(partialResults)
            if (!partial.isNullOrBlank()) {
                updateNotification("Suna: $partial")
                broadcastState(listening = true, status = "Hearing...", heard = partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun handleCommand(command: String) {
        Log.i(TAG, "Command: $command")
        updateNotification("Command: $command")
        broadcastState(listening = true, status = "Processing...", heard = command)

        val result = try {
            router.processCommand(command)
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
        Log.i(TAG, "Result: $result")
        updateNotification(result.take(100))
        broadcastState(listening = shouldListen && !isMuted, status = result.take(80), heard = command)

        // Broadcast result to UI (MainActivity can listen).
        val b = Intent(ACTION_COMMAND_RESULT).apply {
            setPackage(packageName)
            putExtra(EXTRA_COMMAND, command)
            putExtra(EXTRA_RESULT, result)
        }
        sendBroadcast(b)
    }

    private fun extractBestResult(bundle: Bundle?): String? {
        val list = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        return list?.firstOrNull()?.trim()
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!shouldListen || isMuted) return
        mainHandler.postDelayed({
            if (shouldListen && !isMuted) startRecognizerSafely()
        }, delayMs)
    }

    private fun stopListening() {
        shouldListen = false
        isMuted = false
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        isRunning = false
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.setRecognitionListener(null)
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            recognizer = null
        }
    }

    override fun onDestroy() {
        stopListening()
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

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ultron Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ultron continuous voice listening"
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

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    private fun errorName(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "ERROR_AUDIO"
        SpeechRecognizer.ERROR_CLIENT -> "ERROR_CLIENT"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "ERROR_INSUFFICIENT_PERMISSIONS"
        SpeechRecognizer.ERROR_NETWORK -> "ERROR_NETWORK"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "ERROR_NETWORK_TIMEOUT"
        SpeechRecognizer.ERROR_NO_MATCH -> "ERROR_NO_MATCH"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "ERROR_RECOGNIZER_BUSY"
        SpeechRecognizer.ERROR_SERVER -> "ERROR_SERVER"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "ERROR_SPEECH_TIMEOUT"
        else -> "ERROR_UNKNOWN"
    }
}
