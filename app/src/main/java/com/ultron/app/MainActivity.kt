package com.ultron.app

import android.Manifest
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.math.min

class MainActivity : AppCompatActivity() {

    private lateinit var router: CommandRouter
    private lateinit var chatContainer: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var inputBox: EditText
    private lateinit var statusSubtitle: TextView
    private lateinit var micBadge: TextView
    private lateinit var voiceBadge: TextView
    private lateinit var notifBadge: TextView
    private lateinit var orbView: OrbView
    private lateinit var micDockButton: FrameLayout
    private lateinit var micDockIcon: ImageView

    private val bgColor = Color.parseColor("#07090F")
    private val panelColor = Color.parseColor("#101522")
    private val panelStroke = Color.parseColor("#1E2A3D")
    private val accent = Color.parseColor("#00E5FF")
    private val accentSoft = Color.parseColor("#1A00E5FF")
    private val textMain = Color.parseColor("#EAF6FF")
    private val textMuted = Color.parseColor("#8A96A8")

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val micOk = granted[Manifest.permission.RECORD_AUDIO] == true
        val notifOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            granted[Manifest.permission.POST_NOTIFICATIONS] == true
        } else true
        if (micOk && notifOk) {
            startVoiceService()
        } else {
            addSystemMessage("Permissions denied. Mic: $micOk, Notification: $notifOk")
            updateStatusUi()
        }
    }

    private val commandResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != UltronVoiceService.ACTION_COMMAND_RESULT) return
            val cmd = intent.getStringExtra(UltronVoiceService.EXTRA_COMMAND).orEmpty()
            val result = intent.getStringExtra(UltronVoiceService.EXTRA_RESULT).orEmpty()
            if (cmd.isNotBlank()) addUserMessage(cmd, fromVoice = true)
            if (result.isNotBlank()) addUltronMessage(result)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        router = CommandRouter(this)
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        root.addView(buildHeader())
        root.addView(buildHero())
        root.addView(buildChatArea(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        root.addView(buildBottomDock())

        setContentView(root)

        addSystemMessage("Systems online. 12 modules wired through CommandRouter.")
        addUltronMessage("Ready. Try: \"help\", \"open youtube\", \"torch on\", \"brightness 40\".")
        updateStatusUi()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(UltronVoiceService.ACTION_COMMAND_RESULT)
        ContextCompat.registerReceiver(this, commandResultReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        updateStatusUi()
    }

    override fun onResume() {
        super.onResume()
        updateStatusUi()
    }

    override fun onStop() {
        super.onStop()
        try { unregisterReceiver(commandResultReceiver) } catch (_: Exception) {}
    }

    private fun buildHeader(): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val title = TextView(this).apply {
            text = "ULTRON"
            textSize = 28f
            setTextColor(accent)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.18f
            setShadowLayer(dp(14).toFloat(), 0f, 0f, Color.parseColor("#8000E5FF"))
        }
        val sub = TextView(this).apply {
            text = "V2  //  PERSONAL AI ASSISTANT"
            textSize = 10f
            setTextColor(Color.parseColor("#6F8A9A"))
            letterSpacing = 0.2f
        }
        titleCol.addView(title)
        titleCol.addView(sub)

        val badges = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        micBadge = makeBadge("MIC")
        voiceBadge = makeBadge("VOICE")
        notifBadge = makeBadge("NL")
        micBadge.setOnClickListener { onMicBadgeTap() }
        voiceBadge.setOnClickListener { toggleListening() }
        notifBadge.setOnClickListener { openNotificationAccessSettings() }
        badges.addView(micBadge)
        badges.addView(spaceW(6))
        badges.addView(voiceBadge)
        badges.addView(spaceW(6))
        badges.addView(notifBadge)

        row.addView(titleCol)
        row.addView(badges)
        return row
    }

    private fun buildHero(): View {
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(8)
            }
        }

        orbView = OrbView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(190), dp(190)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            setOnClickListener { toggleListening() }
        }

        val statusLabel = TextView(this).apply {
            text = "STATUS"
            textSize = 10f
            setTextColor(Color.parseColor("#5D7085"))
            letterSpacing = 0.25f
            gravity = Gravity.CENTER
        }
        statusSubtitle = TextView(this).apply {
            text = "Tap orb to listen"
            textSize = 14f
            setTextColor(textMain)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val hint = TextView(this).apply {
            text = "Voice + text commands wired to Ultron core"
            textSize = 11f
            setTextColor(textMuted)
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        }

        hero.addView(orbView)
        hero.addView(statusLabel)
        hero.addView(statusSubtitle)
        hero.addView(hint)
        return hero
    }

    private fun buildChatArea(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0
            )
        }

        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        val label = TextView(this).apply {
            text = "ACTIVITY LOG"
            textSize = 11f
            setTextColor(Color.parseColor("#7F93A8"))
            letterSpacing = 0.18f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clear = TextView(this).apply {
            text = "CLEAR"
            textSize = 10f
            setTextColor(accent)
            letterSpacing = 0.1f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = rounded(panelColor, dp(10).toFloat(), panelStroke, 1)
            setOnClickListener {
                chatContainer.removeAllViews()
                addSystemMessage("Log cleared.")
            }
        }
        labelRow.addView(label)
        labelRow.addView(clear)
        wrap.addView(labelRow)

        chatContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(2), dp(4), dp(2), dp(8))
        }
        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
            isFillViewport = true
            background = rounded(Color.parseColor("#0B101A"), dp(18).toFloat(), panelStroke, 1)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(chatContainer)
        }
        wrap.addView(scrollView)
        return wrap
    }

    private fun buildBottomDock(): View {
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = rounded(Color.parseColor("#0E1420"), dp(28).toFloat(), Color.parseColor("#1D2A3C"), 1)
        }

        inputBox = EditText(this).apply {
            hint = "Ask Ultron..."
            setHintTextColor(Color.parseColor("#6E7E92"))
            setTextColor(textMain)
            textSize = 15f
            background = null
            setPadding(dp(14), dp(10), dp(10), dp(10))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEND
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) {
                    runTextCommand(); true
                } else false
            }
        }

        val sendBtn = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) }
            background = rounded(Color.parseColor("#132433"), dp(22).toFloat(), Color.parseColor("#25445D"), 1)
            setOnClickListener { runTextCommand() }
        }
        sendBtn.addView(TextView(this).apply {
            text = "➤"
            textSize = 18f
            setTextColor(accent)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        })

        micDockButton = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(8) }
            background = rounded(accent, dp(26).toFloat(), Color.parseColor("#7BEFFF"), 1)
            setOnClickListener { toggleListening() }
        }
        micDockIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(Color.parseColor("#041014"))
            layoutParams = FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
        }
        micDockButton.addView(micDockIcon)

        dock.addView(inputBox)
        dock.addView(sendBtn)
        dock.addView(micDockButton)
        return dock
    }

    private fun runTextCommand() {
        val cmd = inputBox.text.toString().trim()
        if (cmd.isEmpty()) return
        addUserMessage(cmd, fromVoice = false)
        val response = try {
            router.processCommand(cmd)
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
        addUltronMessage(response)
        inputBox.text.clear()
    }

    private fun toggleListening() {
        if (UltronVoiceService.isRunning) {
            stopVoiceService()
        } else {
            ensureVoicePermissionsAndStart()
        }
    }

    private fun ensureVoicePermissionsAndStart() {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return
        }
        startVoiceService()
    }

    private fun onMicBadgeTap() {
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!micOk) {
            ensureVoicePermissionsAndStart()
        } else {
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(this, "Mic permission already granted", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startVoiceService() {
        val intent = Intent(this, UltronVoiceService::class.java).apply {
            action = UltronVoiceService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        addSystemMessage("Voice service started. Listening...")
        updateStatusUi()
        Toast.makeText(this, "Ultron listening", Toast.LENGTH_SHORT).show()
    }

    private fun stopVoiceService() {
        val intent = Intent(this, UltronVoiceService::class.java).apply {
            action = UltronVoiceService.ACTION_STOP
        }
        startService(intent)
        addSystemMessage("Voice service stopped.")
        updateStatusUi()
    }

    private fun openNotificationAccessSettings() {
        try {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (e: Exception) {
            addSystemMessage("Notification access settings open nahi hua: ${e.message}")
        }
    }

    private fun updateStatusUi() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val running = UltronVoiceService.isRunning

        styleBadge(micBadge, if (mic) "MIC OK" else "MIC NO", mic)
        styleBadge(voiceBadge, if (running) "VOICE ON" else "VOICE OFF", running)
        styleBadge(notifBadge, "NLA", true, neutral = true)

        statusSubtitle.text = when {
            running -> "Listening... tap orb or mic to stop"
            !mic -> "Mic permission needed — tap MIC badge"
            else -> "Tap orb to listen"
        }
        statusSubtitle.setTextColor(if (running) accent else textMain)

        orbView.setListening(running)
        micDockButton.background = rounded(
            if (running) Color.parseColor("#FF3B5F") else accent,
            dp(26).toFloat(),
            if (running) Color.parseColor("#FF8AA0") else Color.parseColor("#7BEFFF"),
            1
        )
        micDockIcon.setColorFilter(if (running) Color.WHITE else Color.parseColor("#041014"))
    }

    private fun styleBadge(view: TextView, text: String, ok: Boolean, neutral: Boolean = false) {
        view.text = text
        val color = when {
            neutral -> Color.parseColor("#8AA7FF")
            ok -> Color.parseColor("#46E6A2")
            else -> Color.parseColor("#FF7A90")
        }
        val bg = when {
            neutral -> Color.parseColor("#141B2A")
            ok -> Color.parseColor("#0F2A22")
            else -> Color.parseColor("#2A1218")
        }
        view.setTextColor(color)
        view.background = rounded(bg, dp(14).toFloat(), color, 1)
    }

    private fun makeBadge(label: String): TextView {
        return TextView(this).apply {
            text = label
            textSize = 9f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            letterSpacing = 0.08f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#141B2A"), dp(14).toFloat(), Color.parseColor("#334155"), 1)
            setTextColor(textMuted)
        }
    }

    private fun addUserMessage(text: String, fromVoice: Boolean) {
        val prefix = if (fromVoice) "🎙 " else ""
        addBubble(prefix + text, isUser = true)
    }

    private fun addUltronMessage(text: String) {
        addBubble(text, isUser = false)
    }

    private fun addSystemMessage(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 11f
            setTextColor(Color.parseColor("#7F93A8"))
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        chatContainer.addView(tv)
        scrollToBottom()
    }

    private fun addBubble(text: String, isUser: Boolean) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6); bottomMargin = dp(2) }
        }

        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(
                if (isUser) Color.parseColor("#123244") else Color.parseColor("#141A28"),
                dp(16).toFloat(),
                if (isUser) Color.parseColor("#1F6A86") else Color.parseColor("#25324A"),
                1
            )
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                (resources.displayMetrics.widthPixels * 0.78f).toInt(),
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val who = TextView(this).apply {
            this.text = if (isUser) "YOU" else "ULTRON"
            textSize = 9f
            letterSpacing = 0.14f
            setTextColor(if (isUser) Color.parseColor("#8BD7F2") else accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val body = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTextColor(if (isUser) Color.parseColor("#E9F7FF") else Color.parseColor("#DCE8F5"))
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(4), 0, 0)
        }
        bubble.addView(who)
        bubble.addView(body)
        row.addView(bubble)
        chatContainer.addView(row)
        scrollToBottom()
    }

    private fun scrollToBottom() {
        scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun rounded(color: Int, radius: Float, strokeColor: Int? = null, strokeDp: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(color)
            if (strokeColor != null && strokeDp > 0) setStroke(dp(strokeDp), strokeColor)
        }
    }

    private fun spaceW(widthDp: Int): View = Space(this).apply {
        layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // Custom animated sci-fi orb
    private class OrbView(context: Context) : View(context) {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#CFFFFF") }
        private val cyan = Color.parseColor("#00E5FF")
        private val cyanDim = Color.parseColor("#2A6F86")
        private val coreDark = Color.parseColor("#07131A")

        private var phase = 0f
        private var listening = false
        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2200
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
        }

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            animator.start()
        }

        fun setListening(active: Boolean) {
            if (listening == active) return
            listening = active
            animator.cancel()
            animator.duration = if (active) 1100 else 2200
            animator.start()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val base = min(width, height) / 2f
            val pulse = (kotlin.math.sin(phase * Math.PI * 2).toFloat() + 1f) / 2f // 0..1
            val amp = if (listening) 0.08f else 0.035f
            val breathe = 1f + (pulse - 0.5f) * 2f * amp

            // Outer glow
            val glowR = base * 0.92f * breathe
            glowPaint.shader = android.graphics.RadialGradient(
                cx, cy, glowR,
                intArrayOf(
                    Color.argb(if (listening) 110 else 70, 0, 229, 255),
                    Color.argb(if (listening) 50 else 25, 0, 229, 255),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0.2f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, glowR, glowPaint)

            // Rings
            val rings = listOf(0.78f, 0.62f, 0.46f)
            rings.forEachIndexed { i, r ->
                val rr = base * r * (1f + (pulse - 0.5f) * 2f * (amp * (0.4f + i * 0.2f)))
                ringPaint.color = cyan
                ringPaint.alpha = if (listening) (120 - i * 20) else (70 - i * 12)
                ringPaint.strokeWidth = base * if (i == 0) 0.018f else 0.012f
                canvas.drawCircle(cx, cy, rr, ringPaint)
            }

            // Rotating arc segments
            ringPaint.strokeCap = Paint.Cap.ROUND
            ringPaint.strokeWidth = base * 0.03f
            ringPaint.color = if (listening) cyan else cyanDim
            ringPaint.alpha = if (listening) 220 else 120
            val arcR = base * 0.70f * breathe
            val rot = phase * 360f
            val rect = android.graphics.RectF(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
            canvas.drawArc(rect, rot, 60f, false, ringPaint)
            canvas.drawArc(rect, rot + 140f, 40f, false, ringPaint)
            canvas.drawArc(rect, rot + 240f, 70f, false, ringPaint)

            // Core
            val coreR = base * 0.34f * (1f + (pulse - 0.5f) * 2f * (amp * 0.7f))
            corePaint.shader = android.graphics.RadialGradient(
                cx - coreR * 0.2f, cy - coreR * 0.25f, coreR * 1.4f,
                intArrayOf(Color.parseColor("#0E3A4A"), coreDark, Color.parseColor("#02070B")),
                floatArrayOf(0f, 0.6f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, coreR, corePaint)

            ringPaint.style = Paint.Style.STROKE
            ringPaint.strokeWidth = base * 0.012f
            ringPaint.color = cyan
            ringPaint.alpha = if (listening) 180 else 100
            canvas.drawCircle(cx, cy, coreR, ringPaint)

            // Inner pulse dot
            dotPaint.alpha = if (listening) (140 + (pulse * 100).toInt()) else (80 + (pulse * 60).toInt())
            canvas.drawCircle(cx, cy, base * 0.045f * (1f + pulse * 0.4f), dotPaint)

            // small orbit dots
            val orbitR = base * 0.54f
            for (i in 0 until 3) {
                val a = Math.toRadians((rot * (if (i % 2 == 0) 1 else -1) + i * 120).toDouble())
                val dx = cx + kotlin.math.cos(a).toFloat() * orbitR
                val dy = cy + kotlin.math.sin(a).toFloat() * orbitR
                dotPaint.alpha = if (listening) 210 else 120
                canvas.drawCircle(dx, dy, base * 0.012f, dotPaint)
            }
            ringPaint.style = Paint.Style.STROKE
        }

        override fun onDetachedFromWindow() {
            animator.cancel()
            super.onDetachedFromWindow()
        }
    }
}
