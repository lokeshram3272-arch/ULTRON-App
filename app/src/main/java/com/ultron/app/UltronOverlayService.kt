package com.ultron.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.core.app.NotificationCompat

class UltronOverlayService : Service() {

    companion object {
        const val ACTION_READ_REQUEST = "com.ultron.app.OVERLAY_READ_REQUEST"
        const val ACTION_LISTEN_REQUEST = "com.ultron.app.OVERLAY_LISTEN_REQUEST"
        const val ACTION_SCREEN_READ = "com.ultron.app.OVERLAY_SCREEN_READ"
        const val ACTION_OVERLAY_COMMAND = "com.ultron.app.OVERLAY_COMMAND"
        const val EXTRA_COMMAND = "command"
        const val EXTRA_MUTED = "muted"
        const val EXTRA_PAUSED = "paused"

        private const val CHANNEL_ID = "ultron_overlay"
        private const val NOTIF_ID = 2201
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var panel: View? = null
    private var resultText: TextView? = null
    private var inputText: EditText? = null
    private var statusText: TextView? = null
    private var listenBtn: Button? = null
    private var muteBtn: Button? = null
    private var pauseBtn: Button? = null
    private var panelVisible = false

    private var speechRecognizer: SpeechRecognizer? = null
    private var isListening = false
    private var keepListening = false
    private var muted = false
    private var paused = false
    private val handler = Handler(Looper.getMainLooper())

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                ACTION_READ_REQUEST -> readScreen()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        startForegroundWithNotification()
        addOverlay()
        try {
            val filter = IntentFilter().apply { addAction(ACTION_READ_REQUEST) }
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") registerReceiver(receiver, filter)
        } catch (_: Exception) {
        }
        showResult("Overlay active. Leave app and use Tap-to-Talk anytime.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "STOP" -> { stopListening(); stopSelf(); return START_NOT_STICKY }
            "MUTE" -> { muted = !muted; updateControlUi(); showResult(if (muted) "Muted." else "Unmuted.") }
            "PAUSE" -> { paused = !paused; if (paused) stopListening(); updateControlUi(); showResult(if (paused) "Paused." else "Resumed.") }
            "LISTEN" -> { paused = false; startListening() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopListening()
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        speechRecognizer = null
        try { unregisterReceiver(receiver) } catch (_: Exception) {}
        removeOverlay()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Ultron Overlay", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Keeps Ultron floating overlay active"
            nm.createNotificationChannel(ch)
        }
        val openIntent = Intent(this, MainActivity::class.java)
        val piFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        val openPi = PendingIntent.getActivity(this, 1, openIntent, piFlags)

        fun actionPending(action: String, req: Int): PendingIntent {
            val i = Intent(this, UltronOverlayService::class.java).setAction(action)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(this, req, i, piFlags)
            } else {
                PendingIntent.getService(this, req, i, piFlags)
            }
        }

        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Ultron overlay active")
            .setContentText("Tap bubble to talk/control. Keeps listening if you leave this screen.")
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(0, "Listen", actionPending("LISTEN", 2))
            .addAction(0, "Mute", actionPending("MUTE", 3))
            .addAction(0, "Pause", actionPending("PAUSE", 4))
            .addAction(0, "End", actionPending("STOP", 5))
            .build()
        startForeground(NOTIF_ID, notif)
    }

    private fun addOverlay() {
        try {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = LayoutInflater.from(this).inflate(R.layout.overlay_view, null)
            overlayView = view
            panel = view.findViewById(R.id.overlayPanel)
            resultText = view.findViewById(R.id.overlayResult)
            inputText = view.findViewById(R.id.overlayInput)
            statusText = view.findViewById(R.id.overlayStatus)
            listenBtn = view.findViewById(R.id.btnOverlayListen)
            muteBtn = view.findViewById(R.id.btnOverlayMute)
            pauseBtn = view.findViewById(R.id.btnOverlayPause)

            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            params.gravity = Gravity.TOP or Gravity.START
            params.x = 16
            params.y = 220

            val bubble = view.findViewById<TextView>(R.id.overlayBubble)
            var downX = 0f
            var downY = 0f
            var startX = params.x
            var startY = params.y
            var moved = false
            bubble.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; startX = params.x; startY = params.y; moved = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - downX).toInt()
                        val dy = (event.rawY - downY).toInt()
                        if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > 8) moved = true
                        params.x = startX + dx; params.y = startY + dy
                        try { windowManager?.updateViewLayout(view, params) } catch (_: Exception) {}
                    }
                    MotionEvent.ACTION_UP -> { if (!moved) togglePanel() }
                }
                true
            }

            listenBtn?.setOnClickListener {
                if (isListening) { keepListening = false; stopListening() } else { paused = false; startListening() }
            }
            view.findViewById<Button>(R.id.btnOverlayRead).setOnClickListener { readScreen() }
            view.findViewById<Button>(R.id.btnOverlayBack).setOnClickListener {
                val ok = UltronAccessibilityService.instance?.doBack() ?: false
                showResult(if (ok) "Back done." else "Accessibility service off.")
            }
            view.findViewById<Button>(R.id.btnOverlayHome).setOnClickListener {
                val ok = UltronAccessibilityService.instance?.doHome() ?: false
                showResult(if (ok) "Home done." else "Accessibility service off.")
            }
            muteBtn?.setOnClickListener { muted = !muted; updateControlUi(); showResult(if (muted) "Muted (mic paused)." else "Unmuted.") }
            pauseBtn?.setOnClickListener { paused = !paused; if (paused) { keepListening = false; stopListening() }; updateControlUi(); showResult(if (paused) "Paused." else "Resumed.") }
            view.findViewById<Button>(R.id.btnOverlayEnd).setOnClickListener { stopSelf() }
            view.findViewById<Button>(R.id.btnOverlayClose).setOnClickListener { togglePanel() }
            view.findViewById<Button>(R.id.btnOverlayType).setOnClickListener {
                val text = inputText?.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) { showResult("Pehle text likho."); return@setOnClickListener }
                val svc = UltronAccessibilityService.instance
                val ok = svc?.doTypeText(text) ?: false
                showResult(if (ok) "Text typed: $text" else "Focused editable field nahi mila.")
            }

            windowManager?.addView(view, params)
            updateControlUi()
        } catch (e: Exception) {
            showResult("Overlay error: " + (e.message ?: ""))
        }
    }

    private fun removeOverlay() {
        try { if (overlayView != null) windowManager?.removeView(overlayView) } catch (_: Exception) {}
        overlayView = null
        windowManager = null
    }

    private fun togglePanel() {
        panelVisible = !panelVisible
        panel?.visibility = if (panelVisible) View.VISIBLE else View.GONE
        // when panel opens, make input focusable; when closed, return to non-focusable so touches pass through outside
        updateWindowFocus(panelVisible)
    }

    private fun updateWindowFocus(focusable: Boolean) {
        val view = overlayView ?: return
        val wm = windowManager ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        params.flags = if (focusable) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        try { wm.updateViewLayout(view, params) } catch (_: Exception) {}
    }

    private fun showResult(text: String) {
        handler.post {
            resultText?.text = text.take(800)
            statusText?.text = when {
                paused -> "Paused"
                muted -> "Muted"
                isListening -> "Listening..."
                else -> "Overlay active"
            }
        }
        val broadcast = Intent(ACTION_SCREEN_READ).setPackage(packageName)
        broadcast.putExtra("text", text)
        sendBroadcast(broadcast)
    }

    private fun readScreen() {
        val svc = UltronAccessibilityService.instance
        val tree = svc?.snapshotElements(25) ?: "Accessibility service OFF. Settings > Accessibility me Ultron ON karo."
        showResult(tree)
    }

    private fun updateControlUi() {
        handler.post {
            muteBtn?.text = if (muted) "Unmute" else "Mute"
            pauseBtn?.text = if (paused) "Resume" else "Pause"
            listenBtn?.text = if (isListening) "Stop" else "Listen"
            statusText?.text = when {
                paused -> "Paused"
                muted -> "Muted"
                isListening -> "Listening..."
                else -> "Ready. Tap Listen."
            }
        }
    }

    private fun startListening() {
        if (muted) { showResult("Muted. Unmute first."); return }
        if (paused) { paused = false }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            showResult("Speech recognizer not available.")
            return
        }
        handler.post {
            try {
                if (speechRecognizer == null) {
                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this)
                    speechRecognizer?.setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) { isListening = true; updateControlUi(); showResult("Listening...") }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEndOfSpeech() { isListening = false; updateControlUi() }
                        override fun onError(error: Int) {
                            isListening = false
                            updateControlUi()
                            val msg = "STT error: $error"
                            statusText?.text = msg
                            if (keepListening && !paused && !muted) handler.postDelayed({ startListening() }, 900)
                        }
                        override fun onResults(results: Bundle?) {
                            isListening = false
                            updateControlUi()
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val text = matches?.firstOrNull()?.trim().orEmpty()
                            if (text.isNotBlank()) {
                                showResult("Heard: $text")
                                dispatchCommand(text)
                            } else {
                                showResult("Kuch suna nahi.")
                            }
                            if (keepListening && !paused && !muted) handler.postDelayed({ startListening() }, 700)
                        }
                        override fun onPartialResults(partialResults: Bundle?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
                    putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("hi-IN", "mr-IN", "en-IN", "en-US"))
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                }
                keepListening = true
                speechRecognizer?.startListening(intent)
                isListening = true
                updateControlUi()
            } catch (e: Exception) {
                isListening = false
                showResult("Mic start failed: ${e.message}")
                updateControlUi()
            }
        }
    }

    private fun stopListening() {
        keepListening = false
        try { speechRecognizer?.stopListening() } catch (_: Exception) {}
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        isListening = false
        updateControlUi()
    }

    private fun dispatchCommand(text: String) {
        // Send to MainActivity if alive; also handle simple global actions directly.
        val lower = text.lowercase()
        when {
            lower.contains("home") || lower.contains("home screen") || lower.contains("home jao") || lower.contains("ghar") -> {
                val ok = UltronAccessibilityService.instance?.doHome() ?: false
                showResult(if (ok) "Home done." else "Home failed (Accessibility OFF).")
                return
            }
            lower == "back" || lower.contains("peeche") || lower.contains("wapas") -> {
                val ok = UltronAccessibilityService.instance?.doBack() ?: false
                showResult(if (ok) "Back done." else "Back failed (Accessibility OFF).")
                return
            }
        }
        val b = Intent(ACTION_OVERLAY_COMMAND).setPackage(packageName)
        b.putExtra(EXTRA_COMMAND, text)
        b.putExtra(EXTRA_MUTED, muted)
        b.putExtra(EXTRA_PAUSED, paused)
        sendBroadcast(b)

        // Also bring MainActivity handling by launching it with command if needed
        try {
            val launch = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_COMMAND, text)
            }
            startActivity(launch)
        } catch (_: Exception) {}
    }
}
