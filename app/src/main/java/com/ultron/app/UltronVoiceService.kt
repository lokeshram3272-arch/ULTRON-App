package com.ultron.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat

class UltronVoiceService : Service() {

    companion object {
        const val ACTION_START_LISTEN = "com.ultron.app.action.START_LISTEN"
        const val ACTION_STOP_LISTEN = "com.ultron.app.action.STOP_LISTEN"
        const val ACTION_MUTE = "com.ultron.app.action.MUTE"
        const val ACTION_UNMUTE = "com.ultron.app.action.UNMUTE"
        const val ACTION_END = "com.ultron.app.action.END"

        const val ACTION_COMMAND = "com.ultron.app.action.COMMAND"
        const val ACTION_STATE = "com.ultron.app.action.STATE"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_LISTENING = "listening"
        const val EXTRA_MUTED = "muted"
        const val EXTRA_STATUS = "status"
        const val EXTRA_HEARD = "heard"

        private const val CHANNEL_ID = "ultron_voice"
        private const val NOTIF_ID = 3301
        private const val RETRY_DELAY_MS = 1500L
        private const val MAX_RETRIES = 2
    }

    private val handler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var wantsListening = false
    private var muted = false
    private var retryCount = 0
    private var destroyed = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat("Ready")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_LISTEN -> { muted = false; wantsListening = true; retryCount = 0; startListeningInternal() }
            ACTION_STOP_LISTEN -> { wantsListening = false; stopListeningInternal("Paused") }
            ACTION_MUTE -> { muted = true; stopListeningInternal("Muted") }
            ACTION_UNMUTE -> { muted = false; wantsListening = true; retryCount = 0; startListeningInternal() }
            ACTION_END, "STOP" -> { shutdown(); return START_NOT_STICKY }
            else -> { /* keep service alive if already running */ }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        wantsListening = false
        handler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        speechRecognizer = null
        super.onDestroy()
    }

    private fun shutdown() {
        wantsListening = false
        stopListeningInternal("Stopped")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun startForegroundCompat(status: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Ultron Voice", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Keeps Ultron listening in background"
            nm.createNotificationChannel(ch)
        }
        val openIntent = Intent(this, VoiceCallActivity::class.java)
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val openPi = PendingIntent.getActivity(this, 1, openIntent, piFlags)

        fun svcAction(action: String, req: Int): PendingIntent {
            val i = Intent(this, UltronVoiceService::class.java).setAction(action)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(this, req, i, piFlags)
            } else {
                PendingIntent.getService(this, req, i, piFlags)
            }
        }

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Ultron voice mode")
            .setContentText(status)
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(0, if (muted) "Unmute" else "Mute", svcAction(if (muted) ACTION_UNMUTE else ACTION_MUTE, 2))
            .addAction(0, "End", svcAction(ACTION_END, 3))
            .build()
        startForeground(NOTIF_ID, notif)
    }

    private fun publishState(status: String, heard: String = "") {
        val i = Intent(ACTION_STATE).setPackage(packageName)
        i.putExtra(EXTRA_LISTENING, isListening)
        i.putExtra(EXTRA_MUTED, muted)
        i.putExtra(EXTRA_STATUS, status)
        i.putExtra(EXTRA_HEARD, heard)
        sendBroadcast(i)
        startForegroundCompat(status)
    }

    private fun startListeningInternal() {
        if (destroyed || muted || !wantsListening) {
            publishState(if (muted) "Muted" else "Idle")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            wantsListening = false
            publishState("Speech recognizer not available")
            return
        }
        handler.post {
            if (destroyed || muted || !wantsListening) return@post
            try {
                if (speechRecognizer == null) {
                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                        setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) {
                                isListening = true
                                retryCount = 0
                                publishState("Ultron is listening...")
                            }
                            override fun onBeginningOfSpeech() {}
                            override fun onRmsChanged(rmsdB: Float) {}
                            override fun onBufferReceived(buffer: ByteArray?) {}
                            override fun onEndOfSpeech() { isListening = false }
                            override fun onError(error: Int) { handleError(error) }
                            override fun onResults(results: Bundle?) { handleResults(results) }
                            override fun onPartialResults(partialResults: Bundle?) {}
                            override fun onEvent(eventType: Int, params: Bundle?) {}
                        })
                    }
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("hi-IN", "en-IN", "mr-IN", "en-US"))
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                }
                speechRecognizer?.startListening(intent)
                isListening = true
                publishState("Ultron is listening...")
            } catch (_: Exception) {
                isListening = false
                scheduleRetryOrIdle("Mic start failed")
            }
        }
    }

    private fun stopListeningInternal(status: String) {
        handler.removeCallbacksAndMessages(null)
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        isListening = false
        publishState(status)
    }

    private fun handleResults(results: Bundle?) {
        isListening = false
        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        val text = matches?.firstOrNull()?.trim().orEmpty()
        if (text.isNotBlank()) {
            retryCount = 0
            publishState("Heard command", text)
            dispatchCommand(text)
            // Continue listening after a successful command (stable delay).
            if (wantsListening && !muted && !destroyed) {
                handler.postDelayed({ startListeningInternal() }, 900L)
            }
        } else {
            handleError(SpeechRecognizer.ERROR_NO_MATCH)
        }
    }

    private fun handleError(error: Int) {
        isListening = false
        if (destroyed || muted || !wantsListening) {
            publishState(if (muted) "Muted" else "Idle")
            return
        }
        when (error) {
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                // CRITICAL: no tight loop. wait 1500ms, max 2 retries, then idle.
                if (retryCount < MAX_RETRIES) {
                    retryCount += 1
                    publishState("Didn't catch that. Retrying...")
                    handler.postDelayed({ startListeningInternal() }, RETRY_DELAY_MS)
                } else {
                    wantsListening = false
                    retryCount = 0
                    publishState("Idle. Tap Listen to start.")
                }
            }
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
            SpeechRecognizer.ERROR_CLIENT -> {
                // Back off safely; do not loop tightly.
                scheduleRetryOrIdle("Listening paused")
            }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                wantsListening = false
                publishState("Mic permission missing")
            }
            else -> {
                // Network/audio/etc: one safe retry, then idle.
                scheduleRetryOrIdle("Listening paused")
            }
        }
    }

    private fun scheduleRetryOrIdle(status: String) {
        if (retryCount < MAX_RETRIES) {
            retryCount += 1
            publishState(status)
            handler.postDelayed({ startListeningInternal() }, RETRY_DELAY_MS)
        } else {
            wantsListening = false
            retryCount = 0
            publishState("Idle. Tap Listen to start.")
        }
    }

    private fun dispatchCommand(text: String) {
        // Never auto-launch HOME on errors. Only explicit commands.
        val b = Intent(ACTION_COMMAND).setPackage(packageName)
        b.putExtra(EXTRA_COMMAND, text)
        sendBroadcast(b)

        // Also nudge MainActivity (singleTop) so command executes even if minimized/backgrounded.
        try {
            val launch = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_COMMAND, text)
            }
            startActivity(launch)
        } catch (_: Exception) {
        }
    }
}
