package com.ultron.app

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

class UltronOverlayService : Service() {

    companion object {
        const val ACTION_READ_REQUEST = "com.ultron.app.OVERLAY_READ_REQUEST"
        const val ACTION_LISTEN_REQUEST = "com.ultron.app.OVERLAY_LISTEN_REQUEST"
        const val ACTION_SCREEN_READ = "com.ultron.app.OVERLAY_SCREEN_READ"
    }

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var panel: View? = null
    private var resultText: TextView? = null
    private var inputText: EditText? = null
    private var panelVisible = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent != null && ACTION_READ_REQUEST == intent.action) {
                readScreen()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onCreate() {
        super.onCreate()
        if (!Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        addOverlay()
        try {
            registerReceiver(receiver, IntentFilter(ACTION_READ_REQUEST))
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        removeOverlay()
        super.onDestroy()
    }

    private fun addOverlay() {
        try {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = LayoutInflater.from(this).inflate(R.layout.overlay_view, null)
            overlayView = view
            panel = view.findViewById(R.id.overlayPanel)
            resultText = view.findViewById(R.id.overlayResult) as TextView
            inputText = view.findViewById(R.id.overlayInput) as EditText

            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                WindowManager.LayoutParams.TYPE_PHONE
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            params.gravity = Gravity.TOP or Gravity.START
            params.x = 16
            params.y = 220

            val bubble = view.findViewById(R.id.overlayBubble) as TextView
            var downX = 0f
            var downY = 0f
            var startX = params.x
            var startY = params.y
            var moved = false
            bubble.setOnTouchListener(object : View.OnTouchListener {
                override fun onTouch(v: View?, event: MotionEvent?): Boolean {
                    if (event == null) return false
                    if (event.action == MotionEvent.ACTION_DOWN) {
                        downX = event.rawX
                        downY = event.rawY
                        startX = params.x
                        startY = params.y
                        moved = false
                    } else if (event.action == MotionEvent.ACTION_MOVE) {
                        val dx = (event.rawX - downX).toInt()
                        val dy = (event.rawY - downY).toInt()
                        if (Math.abs(dx) + Math.abs(dy) > 8) {
                            moved = true
                        }
                        params.x = startX + dx
                        params.y = startY + dy
                        try {
                            windowManager?.updateViewLayout(view, params)
                        } catch (_: Exception) {
                        }
                    } else if (event.action == MotionEvent.ACTION_UP) {
                        if (!moved) {
                            togglePanel()
                        }
                    }
                    return true
                }
            })

            val btnListen = view.findViewById(R.id.btnOverlayListen) as Button
            val btnRead = view.findViewById(R.id.btnOverlayRead) as Button
            val btnBack = view.findViewById(R.id.btnOverlayBack) as Button
            val btnHome = view.findViewById(R.id.btnOverlayHome) as Button
            val btnClose = view.findViewById(R.id.btnOverlayClose) as Button
            val btnType = view.findViewById(R.id.btnOverlayType) as Button

            btnListen.setOnClickListener {
                val intent = Intent(ACTION_LISTEN_REQUEST).setPackage(packageName)
                sendBroadcast(intent)
                togglePanel()
            }
            btnRead.setOnClickListener { readScreen() }
            btnBack.setOnClickListener {
                val ok = UltronAccessibilityService.instance?.doBack() ?: false
                showResult(if (ok) "Back done." else "Accessibility service off.")
            }
            btnHome.setOnClickListener {
                val ok = UltronAccessibilityService.instance?.doHome() ?: false
                showResult(if (ok) "Home done." else "Accessibility service off.")
            }
            btnClose.setOnClickListener { stopSelf() }
            btnType.setOnClickListener {
                val text = inputText?.text?.toString()?.trim().orEmpty()
                if (text.isEmpty()) {
                    showResult("Pehle text likho.")
                    return@setOnClickListener
                }
                val svc = UltronAccessibilityService.instance
                val ok = svc?.doTypeText(text) ?: false
                showResult(if (ok) "Text typed: $text" else "Focused editable field nahi mila.")
            }

            windowManager?.addView(view, params)
        } catch (e: Exception) {
            showResult("Overlay error: " + (e.message ?: ""))
        }
    }

    private fun removeOverlay() {
        try {
            if (overlayView != null) {
                windowManager?.removeView(overlayView)
            }
        } catch (_: Exception) {
        }
        overlayView = null
        windowManager = null
    }

    private fun togglePanel() {
        panelVisible = !panelVisible
        val currentPanel = panel
        if (currentPanel != null) {
            currentPanel.visibility = if (panelVisible) View.VISIBLE else View.GONE
        }
    }

    private fun showResult(text: String) {
        resultText?.text = text.take(800)
        val broadcast = Intent(ACTION_SCREEN_READ).setPackage(packageName)
        broadcast.putExtra("text", text)
        sendBroadcast(broadcast)
    }

    private fun readScreen() {
        val svc = UltronAccessibilityService.instance
        val tree = svc?.dumpActiveWindow()
            ?: "Accessibility service enabled nahi hai. Settings > Accessibility me Ultron ON karo."
        showResult(tree)
    }
}
