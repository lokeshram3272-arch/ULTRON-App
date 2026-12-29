package com.ultron.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.max

/**
 * Feature #5: draggable floating Ultron Core bubble that works over any app.
 * Single tap = one manual voice capture; long press = open MainActivity.
 */
class UltronOverlayService : Service() {

    companion object {
        private const val TAG = "UltronOverlay"
        private const val CHANNEL_ID = "ultron_overlay_channel"
        private const val NOTIF_ID = 1002
        @Volatile var isRunning: Boolean = false
    }

    private var windowManager: WindowManager? = null
    private var bubble: BubbleView? = null
    private var params: WindowManager.LayoutParams? = null
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var activeUntilMs = 0L

    private val pulseChecker = object : Runnable {
        override fun run() {
            val active = UltronVoiceService.isRunning || UltronTts.isSpeaking() ||
                System.currentTimeMillis() < activeUntilMs
            bubble?.setActive(active)
            handler.postDelayed(this, 220L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Call startForeground immediately so background startForegroundService calls never crash.
        startAsForeground()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission missing; stopping")
            stopForegroundSafely()
            stopSelf()
            return
        }
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: run {
            stopForegroundSafely()
            stopSelf()
            return
        }
        windowManager = wm
        val density = resources.displayMetrics.density
        val viewSize = (64f * density).toInt()
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels

        val lp = WindowManager.LayoutParams(
            viewSize,
            viewSize,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = max(0, screenW - viewSize - (16f * density).toInt())
            y = (screenH * 0.52f).toInt().coerceIn(0, max(0, screenH - viewSize))
        }
        params = lp

        val view = BubbleView(this)
        bubble = view
        view.setOnTouchListener { _, event -> handleTouch(event, lp, viewSize) }
        try {
            wm.addView(view, lp)
            isRunning = true
            handler.post(pulseChecker)
        } catch (e: Exception) {
            Log.e(TAG, "Overlay addView failed: ${e.message}")
            stopForegroundSafely()
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        return START_STICKY
    }

    private fun startAsForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ultron Floating Bubble",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the floating Ultron voice bubble active"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Ultron Core")
            .setContentText("Tap floating bubble to speak")
            .setSmallIcon(R.drawable.ic_ultron)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Overlay startForeground failed: ${e.message}")
        }
    }

    private fun stopForegroundSafely() {
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun handleTouch(event: MotionEvent, lp: WindowManager.LayoutParams, viewSize: Int): Boolean {
        val wm = windowManager ?: return false
        val density = resources.displayMetrics.density
        val touchSlop = 8f * density
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startX = lp.x
                startY = lp.y
                downAtMs = System.currentTimeMillis()
                dragging = false
                longPressed = false
                longPressRunnable?.let { handler.removeCallbacks(it) }
                val runnable = Runnable {
                    longPressed = true
                    openMainActivity()
                }
                longPressRunnable = runnable
                handler.postDelayed(runnable, 550L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                    dragging = true
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                }
                if (dragging) {
                    val maxX = max(0, resources.displayMetrics.widthPixels - viewSize)
                    val maxY = max(0, resources.displayMetrics.heightPixels - viewSize)
                    lp.x = (startX + dx).toInt().coerceIn(0, maxX)
                    lp.y = (startY + dy).toInt().coerceIn(0, maxY)
                    try {
                        bubble?.let { wm.updateViewLayout(it, lp) }
                    } catch (e: Exception) {
                        Log.w(TAG, "Overlay move failed: ${e.message}")
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                longPressRunnable?.let { handler.removeCallbacks(it) }
                val quickTap = !dragging && !longPressed && System.currentTimeMillis() - downAtMs < 550L
                if (quickTap) triggerManualVoiceCapture()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                longPressRunnable?.let { handler.removeCallbacks(it) }
                return true
            }
        }
        return false
    }

    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var downAtMs = 0L
    private var dragging = false
    private var longPressed = false
    private var longPressRunnable: Runnable? = null

    private fun openMainActivity() {
        try {
            startActivity(Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            Log.w(TAG, "MainActivity launch failed: ${e.message}")
        }
    }

    private fun triggerManualVoiceCapture() {
        val micOk = ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val notifOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!micOk || !notifOk) {
            Toast.makeText(this, "Mic / notification permission do, phir bulao na.", Toast.LENGTH_SHORT).show()
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (e: Exception) {
                Log.w(TAG, "App settings launch failed: ${e.message}")
            }
            return
        }
        activeUntilMs = System.currentTimeMillis() + 5000L
        bubble?.setActive(true)
        try {
            ContextCompat.startForegroundService(this, Intent(this, UltronVoiceService::class.java).apply {
                action = UltronVoiceService.ACTION_LISTEN_ONCE
            })
        } catch (e: Exception) {
            Log.w(TAG, "Manual voice capture failed: ${e.message}")
            Toast.makeText(this, "Mic start nahi ho paya, phir se tap karo.", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(pulseChecker)
        longPressRunnable?.let { handler.removeCallbacks(it) }
        try {
            bubble?.let { windowManager?.removeViewImmediate(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Overlay remove failed: ${e.message}")
        }
        bubble = null
        windowManager = null
        isRunning = false
        stopForegroundSafely()
        super.onDestroy()
    }

    /** Sleek circular Ultron Core with reactive cyan/orange ring. */
    private class BubbleView(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF090D16.toInt() }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var active = false

        fun setActive(value: Boolean) {
            if (active != value) {
                active = value
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = 24f * density
            val color = if (active) 0xFFFF7A00.toInt() else 0xFF00D4FF.toInt()
            val pulse = if (active) (0.5 + 0.5 * Math.sin(System.currentTimeMillis() / 180.0)).toFloat() else 0f

            glowPaint.color = color
            glowPaint.alpha = (if (active) 85 else 50) + (pulse * 65f).toInt()
            glowPaint.strokeWidth = 7f * density
            canvas.drawCircle(cx, cy, radius + 2f * density, glowPaint)

            canvas.drawCircle(cx, cy, radius, bgPaint)

            ringPaint.color = color
            ringPaint.alpha = 255
            ringPaint.strokeWidth = 2.5f * density
            canvas.drawCircle(cx, cy, radius, ringPaint)

            val inner = radius * 0.58f
            ringPaint.alpha = 170
            ringPaint.strokeWidth = 2f * density
            val startAngle = (System.currentTimeMillis() / 14f) % 360f
            canvas.drawArc(cx - inner, cy - inner, cx + inner, cy + inner, startAngle, 235f, false, ringPaint)

            corePaint.color = color
            corePaint.alpha = 220
            canvas.drawCircle(cx, cy, (if (active) 5f else 4f) * density, corePaint)

            if (active) invalidate()
        }
    }
}
