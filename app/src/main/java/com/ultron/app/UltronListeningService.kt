package com.ultron.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.core.content.ContextCompat

/**
 * Notification-only foreground listening service.
 * No floating window is ever created. Recognition retries are deliberately
 * capped: two 1500 ms retries, then idle until the user taps Listen again.
 */
class UltronListeningService : Service() {

    companion object {
        const val ACTION_START = "com.ultron.app.START_LISTENING"
        const val ACTION_START_BACKGROUND = "com.ultron.app.START_BACKGROUND_LISTEN"
        const val ACTION_STOP = "com.ultron.app.STOP_LISTENING"
        const val ACTION_MUTE = "com.ultron.app.MUTE_LISTENING"
        const val ACTION_UNMUTE = "com.ultron.app.UNMUTE_LISTENING"
        const val ACTION_RELISTEN = "com.ultron.app.RELISTEN"
        const val ACTION_STATE = "com.ultron.app.LISTEN_STATE"
        const val ACTION_HEARD = "com.ultron.app.HEARD"

        const val EXTRA_LISTENING = "listening"
        const val EXTRA_MUTED = "muted"
        const val EXTRA_REASON = "reason"
        const val EXTRA_HEARD = "heard"
        const val EXTRA_TEXT = "text"

        private const val CHANNEL_ID = "ultron_listening"
        private const val NOTIFICATION_ID = 2202
        private const val RETRY_DELAY_MS = 1500L
        private const val MAX_RETRIES = 2

        private const val TAG = "UltronListen"
    }

    private var speechRecognizer: SpeechRecognizer? = null
    private var listening = false
    private var muted = false
    private var retryCount = 0
    private var retryPending = false
    private var restartPending = false
    private var lastReason = ""

    private val handler = Handler(Looper.getMainLooper())

    private val retryRunnable = Runnable {
        retryPending = false
        startListening(false)
    }

    private val restartRunnable = Runnable {
        restartPending = false
        startListening(false)
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            listening = true
            publishState()
        }

        override fun onBeginningOfSpeech() {
        }

        override fun onRmsChanged(rmsdB: Float) {
        }

        override fun onBufferReceived(buffer: ByteArray?) {
        }

        override fun onEndOfSpeech() {
            listening = false
            publishState()
        }

        override fun onError(error: Int) {
            listening = false
            lastReason = speechErrorMessage(error)
            Log.w(TAG, "STT error=$error ($lastReason) retry=$retryCount")
            publishState()

            if (error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            ) {
                if (retryCount < MAX_RETRIES) {
                    retryCount++
                    scheduleRetry()
                } else {
                    retryCount = 0
                    publishState("Idle. Tap Listen again.")
                }
            } else {
                retryCount = 0
                publishState(lastReason)
            }
        }

        override fun onResults(results: Bundle?) {
            listening = false
            retryCount = 0
            val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()

            if (heard.isEmpty()) {
                if (retryCount < MAX_RETRIES) {
                    retryCount++
                    scheduleRetry()
                } else {
                    publishState("Idle. Tap Listen again.")
                }
                return
            }

            publishState(heard = heard)
            broadcastHeard(heard)
            if (!muted) {
                try {
                    UltronBrain.handle(applicationContext, heard)
                } catch (e: Exception) {
                    Log.w(TAG, "Command dispatch failed: ${e.message}")
                }
            }
            scheduleRestart(1200)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) publishState(heard = partial)
        }

        override fun onEvent(eventType: Int, params: Bundle?) {
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        UltronTts.init(applicationContext)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        startForeground(NOTIFICATION_ID, buildNotification())

        when (intent?.action) {
            ACTION_STOP -> {
                stopListening()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE -> {
                muted = true
                stopListening()
                publishState("Muted")
            }
            ACTION_UNMUTE, ACTION_RELISTEN -> {
                muted = false
                startListening(true)
            }
            ACTION_START, ACTION_START_BACKGROUND -> {
                muted = false
                lastReason = ""
                startListening(true)
            }
            else -> {
                // Sticky restart: resume quietly without spawning any UI.
                startListening(false)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        cancelPending()
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
        try {
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        }
        speechRecognizer = null
        listening = false
        super.onDestroy()
    }

    private fun startListening(resetRetries: Boolean) {
        if (resetRetries) {
            cancelPending()
            retryCount = 0
            lastReason = ""
        }
        if (muted) {
            publishState("Muted")
            return
        }
        if (listening || retryPending || restartPending) return

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            publishState("Microphone permission denied")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            publishState("Speech recognizer unavailable")
            return
        }

        if (speechRecognizer == null) {
            speechRecognizer = try {
                SpeechRecognizer.createSpeechRecognizer(this)
            } catch (e: Exception) {
                Log.w(TAG, "createSpeechRecognizer failed: ${e.message}")
                publishState("Mic unavailable")
                return
            }
            speechRecognizer?.setRecognitionListener(recognitionListener)
        }

        val recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        try {
            speechRecognizer?.startListening(recognizerIntent)
            listening = true
            publishState()
        } catch (e: Exception) {
            listening = false
            publishState("Mic start failed: ${e.message?.take(80).orEmpty()}")
        }
    }

    private fun stopListening() {
        cancelPending()
        try {
            speechRecognizer?.stopListening()
        } catch (_: Exception) {
        }
        try {
            speechRecognizer?.cancel()
        } catch (_: Exception) {
        }
        listening = false
        publishState()
    }

    private fun scheduleRetry() {
        cancelPending()
        retryPending = true
        handler.postDelayed(retryRunnable, RETRY_DELAY_MS)
        publishState("Retrying in 1.5s ($retryCount/$MAX_RETRIES)")
    }

    private fun scheduleRestart(delayMs: Long) {
        cancelPending()
        restartPending = true
        handler.postDelayed(restartRunnable, delayMs)
        publishState()
    }

    private fun cancelPending() {
        handler.removeCallbacks(retryRunnable)
        handler.removeCallbacks(restartRunnable)
        retryPending = false
        restartPending = false
    }

    private fun broadcastHeard(text: String) {
        val broadcast = Intent(ACTION_HEARD).setPackage(packageName)
        broadcast.putExtra(EXTRA_TEXT, text)
        try {
            sendBroadcast(broadcast)
        } catch (_: Exception) {
        }
    }

    private fun publishState(reason: String = "", heard: String = "") {
        if (reason.isNotEmpty()) lastReason = reason
        val state = Intent(ACTION_STATE).setPackage(packageName)
        state.putExtra(EXTRA_LISTENING, listening)
        state.putExtra(EXTRA_MUTED, muted)
        state.putExtra(EXTRA_REASON, lastReason)
        state.putExtra(EXTRA_HEARD, heard)
        try {
            sendBroadcast(state)
        } catch (_: Exception) {
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        try {
            manager?.notify(NOTIFICATION_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Ultron Voice",
            NotificationManager.IMPORTANCE_LOW
        )
        channel.description = "Background listening without a floating window"
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = Intent(this, VoiceCallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPending = PendingIntent.getActivity(this, 11, open, flags)

        val contentText = when {
            muted -> "Muted — tap Unmute to resume"
            retryPending -> lastReason.ifBlank { "Retrying..." }
            listening -> "Listening in background"
            lastReason.isNotBlank() -> lastReason
            else -> "Idle — tap Listen"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Ultron is active")
            .setContentText(contentText)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                0,
                if (muted) "Unmute" else "Mute",
                servicePendingIntent(if (muted) ACTION_UNMUTE else ACTION_MUTE, 12)
            )
            .addAction(0, "Listen", servicePendingIntent(ACTION_RELISTEN, 13))
            .addAction(0, "End", servicePendingIntent(ACTION_STOP, 14))
            .build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, UltronListeningService::class.java).setAction(action)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getForegroundService(this, requestCode, intent, flags)
    }

    private fun speechErrorMessage(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "Audio error"
        SpeechRecognizer.ERROR_CLIENT -> "Client error"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission missing"
        SpeechRecognizer.ERROR_NETWORK -> "Network error"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "No speech match"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy"
        SpeechRecognizer.ERROR_SERVER -> "Speech server error"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard"
        else -> "Speech error ($code)"
    }
}
