package com.ultron.app

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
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

class MainActivity : AppCompatActivity() {

    private lateinit var router: CommandRouter
    private lateinit var chatContainer: LinearLayout
    private lateinit var scrollView: ScrollView
    private lateinit var inputBox: EditText
    private lateinit var statusSubtitle: TextView
    private lateinit var micBadge: TextView
    private lateinit var voiceBadge: TextView
    private lateinit var notifBadge: TextView
    private lateinit var avatarImage: ImageView
    private lateinit var avatarRing: FrameLayout
    private lateinit var avatarGlow: View
    private lateinit var hudCore: UltronHudCoreView
    private lateinit var hudBackdrop: UltronHudBackdropView
    private lateinit var micDockButton: FrameLayout
    private lateinit var micDockIcon: ImageView

    private val bgColor = Color.parseColor("#05070C")
    private val panelColor = Color.parseColor("#101522")
    private val panelStroke = Color.parseColor("#1E2A3D")
    private val accent = Color.parseColor("#00D4FF")
    private val accentBlue = Color.parseColor("#0A84FF")
    private val accentAmber = Color.parseColor("#FFB020")
    private val textMain = Color.parseColor("#EAF6FF")
    private val textMuted = Color.parseColor("#8A96A8")

    private var idleAnimator: AnimatorSet? = null
    private var listeningAnimator: AnimatorSet? = null
    private var speakingAnimator: AnimatorSet? = null
    private var ringPulseAnimator: ValueAnimator? = null
    private var currentMode = Mode.IDLE

    private enum class Mode { IDLE, LISTENING, SPEAKING }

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
            val i = intent ?: return
            when (i.action) {
                UltronVoiceService.ACTION_HEARD -> {
                    val text = i.getStringExtra(UltronVoiceService.EXTRA_TEXT).orEmpty()
                    if (text.isNotBlank()) runOnUiThread { addSystemMessage(text) }
                }
                UltronVoiceService.ACTION_COMMAND_RESULT -> {
                    val cmd = i.getStringExtra(UltronVoiceService.EXTRA_COMMAND).orEmpty()
                    val result = i.getStringExtra(UltronVoiceService.EXTRA_RESULT).orEmpty()
                    val spokenByService = i.getBooleanExtra(UltronVoiceService.EXTRA_SPOKEN, false)
                    runOnUiThread {
                        if (cmd.isNotBlank()) addUserMessage(cmd, fromVoice = true)
                        if (result.isNotBlank()) {
                            addAssistantMessage(result)
                            // Service already speaks voice-loop replies; avoid double TTS.
                            if (!spokenByService) speakReply(result) else setAvatarMode(Mode.SPEAKING)
                        }
                        if (!UltronVoiceService.isRunning && !UltronTts.isSpeaking()) setAvatarMode(Mode.IDLE)
                    }
                }
                UltronVoiceService.ACTION_STATE -> {
                    val listening = i.getBooleanExtra(UltronVoiceService.EXTRA_LISTENING, false)
                    val status = i.getStringExtra(UltronVoiceService.EXTRA_STATUS).orEmpty()
                    val heard = i.getStringExtra(UltronVoiceService.EXTRA_HEARD).orEmpty()
                    if (status.isNotBlank()) statusSubtitle.text = status
                    if (heard.isNotBlank() && status.contains("Hearing", true)) {
                        statusSubtitle.text = "Hearing: ${heard.take(42)}"
                    }
                    when {
                        status.contains("Speaking", true) || UltronTts.isSpeaking() -> setAvatarMode(Mode.SPEAKING)
                        listening -> setAvatarMode(Mode.LISTENING)
                        else -> if (!UltronTts.isSpeaking()) setAvatarMode(Mode.IDLE)
                    }
                    // Reactive HUD heat for thinking/processing/transcribing states.
                    if (::hudCore.isInitialized) {
                        val processing = listOf("transcrib", "processing", "thinking", "speaking").any { status.contains(it, true) }
                        hudCore.setHot(processing || UltronTts.isSpeaking())
                    }
                    updateBadgesOnly()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        router = CommandRouter(this)
        // Pre-warm TTS immediately so the first voice reply starts with zero delay.
        UltronTts.init(applicationContext)
        window.statusBarColor = bgColor
        window.navigationBarColor = bgColor

        val root = FrameLayout(this).apply {
            setBackgroundColor(bgColor)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        hudBackdrop = UltronHudBackdropView(this)
        root.addView(hudBackdrop, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        content.addView(buildHeader())
        content.addView(buildHero())
        content.addView(buildChatArea(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        content.addView(buildBottomDock())
        root.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)

        addSystemMessage("Systems online. 12 modules wired through CommandRouter.")
        addAssistantMessage("Hey! Main Ultron hoon, tumhara friendly AI companion. Bolo, kya karna hai? 💙")
        updateStatusUi()
        setAvatarMode(Mode.IDLE)
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(UltronVoiceService.ACTION_COMMAND_RESULT)
            addAction(UltronVoiceService.ACTION_STATE)
            addAction(UltronVoiceService.ACTION_HEARD)
        }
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

    override fun onDestroy() {
        stopAllAnimations()
        if (::hudCore.isInitialized) hudCore.release()
        super.onDestroy()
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
            textSize = 21f
            maxLines = 1
            isSingleLine = true
            setTextColor(accent)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.12f
            setShadowLayer(dp(14).toFloat(), 0f, 0f, Color.parseColor("#8000D4FF"))
        }
        val sub = TextView(this).apply {
            text = "V2  //  PERSONAL AI COMPANION"
            textSize = 10f
            setTextColor(Color.parseColor("#6F8A9A"))
            letterSpacing = 0.2f
        }
        titleCol.addView(title); titleCol.addView(sub)

        val badges = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        micBadge = makeBadge("MIC"); voiceBadge = makeBadge("VOICE"); notifBadge = makeBadge("NL")
        val keysBadge = makeBadge("⚙ KEY")
        micBadge.setOnClickListener { onMicBadgeTap() }
        voiceBadge.setOnClickListener {
            if (UltronVoiceService.isRunning) stopVoiceService() else ensureVoicePermissionsAndStart(manualOnce = false)
        }
        notifBadge.setOnClickListener { openNotificationAccessSettings() }
        keysBadge.setOnClickListener { showApiKeysDialog() }
        badges.addView(micBadge); badges.addView(spaceW(6)); badges.addView(voiceBadge)
        badges.addView(spaceW(6)); badges.addView(notifBadge); badges.addView(spaceW(6)); badges.addView(keysBadge)

        row.addView(titleCol); row.addView(badges)
        return row
    }

    private fun buildHero(): View {
        val hero = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4); bottomMargin = dp(8) }
        }

        val avatarSize = dp(178)
        avatarRing = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(avatarSize + dp(64), avatarSize + dp(64)).apply { gravity = Gravity.CENTER_HORIZONTAL }
            clipChildren = false
            clipToPadding = false
            setOnClickListener { toggleListening() }
        }

        hudCore = UltronHudCoreView(this).apply {
            layoutParams = FrameLayout.LayoutParams(avatarSize + dp(64), avatarSize + dp(64), Gravity.CENTER)
        }
        avatarRing.addView(hudCore)

        avatarGlow = View(this).apply {
            layoutParams = FrameLayout.LayoutParams(avatarSize + dp(20), avatarSize + dp(20), Gravity.CENTER)
            background = ringDrawable(accent, 3)
            alpha = 0.35f
        }
        avatarRing.addView(avatarGlow)

        val avatarCard = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(avatarSize, avatarSize, Gravity.CENTER)
            background = rounded(Color.parseColor("#081019"), (avatarSize / 2f), accentBlue, dp(2))
            clipToOutline = true
            elevation = dp(8).toFloat()
        }
        avatarImage = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(R.drawable.assistant_avatar)
            contentDescription = "Ultron avatar"
        }
        avatarCard.addView(avatarImage)
        avatarRing.addView(avatarCard)

        val statusLabel = TextView(this).apply {
            text = "STATUS"; textSize = 10f; setTextColor(Color.parseColor("#5D7085")); letterSpacing = 0.25f; gravity = Gravity.CENTER
        }
        statusSubtitle = TextView(this).apply {
            text = "Tap avatar to listen"; textSize = 14f; setTextColor(textMain); gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val hint = TextView(this).apply {
            text = "Friendly voice companion • Silent mode (no mic popup)"; textSize = 11f; setTextColor(textMuted); gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, 0)
        }

        hero.addView(avatarRing)
        hero.addView(statusLabel)
        hero.addView(statusSubtitle)
        hero.addView(hint)
        return hero
    }

    private fun buildChatArea(): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0)
        }
        val labelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        val label = TextView(this).apply {
            text = "CONVERSATION"; textSize = 11f; setTextColor(Color.parseColor("#7F93A8")); letterSpacing = 0.18f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clear = TextView(this).apply {
            text = "CLEAR"; textSize = 10f; setTextColor(accent); letterSpacing = 0.1f
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = rounded(panelColor, dp(10).toFloat(), panelStroke, 1)
            setOnClickListener { chatContainer.removeAllViews(); addSystemMessage("Chat cleared.") }
        }
        labelRow.addView(label); labelRow.addView(clear)
        wrap.addView(labelRow)

        chatContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(2), dp(4), dp(2), dp(8)) }
        scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT)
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
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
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
                if (actionId == EditorInfo.IME_ACTION_SEND || actionId == EditorInfo.IME_ACTION_DONE) { runTextCommand(); true } else false
            }
        }

        val sendBtn = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginStart = dp(6) }
            background = rounded(Color.parseColor("#132433"), dp(22).toFloat(), Color.parseColor("#25445D"), 1)
            setOnClickListener { runTextCommand() }
        }
        sendBtn.addView(TextView(this).apply {
            text = "➤"; textSize = 18f; setTextColor(accent); gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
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

        dock.addView(inputBox); dock.addView(sendBtn); dock.addView(micDockButton)
        return dock
    }

    private fun runTextCommand() {
        val cmd = inputBox.text.toString().trim()
        if (cmd.isEmpty()) return
        addUserMessage(cmd, fromVoice = false)
        inputBox.text.clear()
        // Smart hybrid: action first, else friendly AI chat on background thread
        router.handleUserMessage(cmd) { result ->
            val reply = result.text.trim().ifBlank {
                "Bhai, abhi reply nahi aa paya. Phir se bolo na?"
            }
            runOnUiThread {
                // Fire TTS first in the same UI block as the bubble update — no waiting for layout/scroll.
                if (result.speak) speakReply(reply)
                addAssistantMessage(reply)
            }
        }
    }

    private fun speakReply(text: String) {
        if (text.isBlank()) return
        setAvatarMode(Mode.SPEAKING)
        statusSubtitle.text = "Speaking..."
        UltronTts.speak(this, text) {
            runOnUiThread {
                if (UltronVoiceService.isRunning) {
                    setAvatarMode(Mode.LISTENING)
                    statusSubtitle.text = "Listening..."
                } else {
                    setAvatarMode(Mode.IDLE)
                    statusSubtitle.text = "Tap avatar to listen"
                }
                updateBadgesOnly()
            }
        }
    }

    private fun toggleListening() {
        if (UltronVoiceService.isRunning) stopVoiceService() else ensureVoicePermissionsAndStart(manualOnce = true)
    }

    private fun ensureVoicePermissionsAndStart(manualOnce: Boolean = false) {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) { permissionLauncher.launch(missing.toTypedArray()); return }
        startVoiceService(manualOnce = manualOnce)
    }

    private fun onMicBadgeTap() {
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!micOk) { ensureVoicePermissionsAndStart(); return }
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = Uri.parse("package:$packageName") })
        } catch (_: Exception) {
            Toast.makeText(this, "Mic permission already granted", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startVoiceService(manualOnce: Boolean = false) {
        val intent = Intent(this, UltronVoiceService::class.java).apply {
            action = if (manualOnce) UltronVoiceService.ACTION_LISTEN_ONCE else UltronVoiceService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        addSystemMessage(if (manualOnce) "Mic tap: sun raha hoon (5s)..." else "Voice listening started (background silent mode).")
        updateStatusUi()
        setAvatarMode(Mode.LISTENING)
        Toast.makeText(this, if (manualOnce) "Sun raha hoon..." else "Ultron listening", Toast.LENGTH_SHORT).show()
    }

    private fun stopVoiceService() {
        val intent = Intent(this, UltronVoiceService::class.java).apply { action = UltronVoiceService.ACTION_STOP }
        startService(intent)
        addSystemMessage("Voice listening stopped.")
        updateStatusUi()
        setAvatarMode(Mode.IDLE)
    }

    private fun openNotificationAccessSettings() {
        try { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        catch (e: Exception) { addSystemMessage("Notification access settings open nahi hua: ${e.message}") }
    }

    private fun updateStatusUi() {
        updateBadgesOnly()
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val running = UltronVoiceService.isRunning
        statusSubtitle.text = when {
            UltronTts.isSpeaking() -> "Speaking..."
            running -> "Listening... tap avatar or mic to stop"
            !mic -> "Mic permission needed — tap MIC badge"
            else -> "Tap avatar to listen"
        }
        statusSubtitle.setTextColor(when {
            UltronTts.isSpeaking() -> accentAmber
            running -> accent
            else -> textMain
        })
        setAvatarMode(when {
            UltronTts.isSpeaking() -> Mode.SPEAKING
            running -> Mode.LISTENING
            else -> Mode.IDLE
        })
        micDockButton.background = rounded(
            if (running) Color.parseColor("#FF3B5F") else accent,
            dp(26).toFloat(),
            if (running) Color.parseColor("#FF8AA0") else Color.parseColor("#7BEFFF"),
            1
        )
        micDockIcon.setColorFilter(if (running) Color.WHITE else Color.parseColor("#041014"))
    }

    private fun updateBadgesOnly() {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true
        val running = UltronVoiceService.isRunning
        styleBadge(micBadge, if (mic) "MIC OK" else "MIC NO", mic)
        styleBadge(voiceBadge, if (running) "VOICE ON" else "VOICE OFF", running)
        styleBadge(notifBadge, "NLA", neutral = true, ok = notif)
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

    private fun showApiKeysDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            background = rounded(Color.parseColor("#0E1420"), dp(20).toFloat(), Color.parseColor("#1F6A86"), 1)
        }
        val title = TextView(this).apply {
            text = "API KEYS"
            textSize = 16f
            setTextColor(accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.12f
            setPadding(0, 0, 0, dp(6))
        }
        val help = TextView(this).apply {
            text = "Paste all keys together (spaces, commas or new lines).\nGroq gsk_ • Grok xai- • Gemini AQ/AI • Mistral 32+ chars"
            textSize = 11f
            setTextColor(textMuted)
            setPadding(0, 0, 0, dp(10))
        }
        val input = EditText(this).apply {
            hint = "gsk_...  AQ...  xai-...  mistral..."
            setHintTextColor(Color.parseColor("#6E7E92"))
            setTextColor(textMain)
            textSize = 13f
            setBackgroundColor(Color.parseColor("#141A28"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        val status = TextView(this).apply {
            text = Prefs.savedKeysSummary(this@MainActivity).toStatusLine()
            textSize = 11f
            setTextColor(Color.parseColor("#46E6A2"))
            setPadding(dp(2), dp(4), dp(2), dp(10))
        }
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        val cancel = TextView(this).apply {
            text = "CANCEL"
            textSize = 11f
            setTextColor(textMuted)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val save = TextView(this).apply {
            text = "SAVE"
            textSize = 12f
            setTextColor(Color.BLACK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(18), dp(10), dp(18), dp(10))
            background = rounded(accent, dp(14).toFloat())
        }
        actions.addView(cancel)
        actions.addView(save)

        container.addView(title)
        container.addView(help)
        container.addView(input)
        container.addView(status)
        container.addView(actions)

        val dialog = android.app.AlertDialog.Builder(this)
            .setView(container)
            .setCancelable(true)
            .create()
        cancel.setOnClickListener { dialog.dismiss() }
        save.setOnClickListener {
            val summary = Prefs.parseAndSaveKeys(this@MainActivity, input.text.toString())
            status.text = summary.toStatusLine()
            addSystemMessage(summary.toStatusLine())
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun makeBadge(label: String): TextView = TextView(this).apply {
        text = label; textSize = 9f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.08f
        setPadding(dp(10), dp(6), dp(10), dp(6))
        gravity = Gravity.CENTER
        background = rounded(Color.parseColor("#141B2A"), dp(14).toFloat(), Color.parseColor("#334155"), 1)
        setTextColor(textMuted)
    }

    private fun addUserMessage(text: String, fromVoice: Boolean) { addBubble((if (fromVoice) "🎙 " else "") + text, isUser = true) }
    private fun addAssistantMessage(text: String) { addBubble(text, isUser = false) }
    private fun addSystemMessage(text: String) {
        val tv = TextView(this).apply {
            this.text = text; textSize = 11f; setTextColor(Color.parseColor("#7F93A8"))
            gravity = Gravity.CENTER; setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        chatContainer.addView(tv); scrollToBottom()
    }

    private fun addBubble(text: String, isUser: Boolean) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (isUser) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6); bottomMargin = dp(2)
            }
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
            layoutParams = LinearLayout.LayoutParams((resources.displayMetrics.widthPixels * 0.78f).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        val who = TextView(this).apply {
            this.text = if (isUser) "YOU" else "ULTRON"
            textSize = 9f; letterSpacing = 0.14f
            setTextColor(if (isUser) Color.parseColor("#8BD7F2") else accent)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val body = TextView(this).apply {
            this.text = text; textSize = 14f
            setTextColor(if (isUser) Color.parseColor("#E9F7FF") else Color.parseColor("#DCE8F5"))
            setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(4), 0, 0)
        }
        bubble.addView(who); bubble.addView(body); row.addView(bubble)
        chatContainer.addView(row); scrollToBottom()
    }

    private fun scrollToBottom() { scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) } }

    // ---- Avatar animations ----
    private fun setAvatarMode(mode: Mode) {
        if (::avatarImage.isInitialized.not()) return
        if (currentMode == mode && mode != Mode.SPEAKING) {
            // allow speaking retrigger for rhythm; otherwise skip
            if (mode != Mode.SPEAKING) return
        }
        currentMode = mode
        stopAllAnimations()
        if (::hudCore.isInitialized) hudCore.setHot(mode == Mode.SPEAKING)
        when (mode) {
            Mode.IDLE -> startIdleAnimation()
            Mode.LISTENING -> startListeningAnimation()
            Mode.SPEAKING -> startSpeakingAnimation()
        }
    }

    private fun startIdleAnimation() {
        avatarGlow.background = ringDrawable(accent, 3)
        avatarGlow.alpha = 0.35f
        val scaleX = ObjectAnimator.ofFloat(avatarImage, View.SCALE_X, 1.0f, 1.03f).apply {
            duration = 1800; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
        }
        val scaleY = ObjectAnimator.ofFloat(avatarImage, View.SCALE_Y, 1.0f, 1.03f).apply {
            duration = 1800; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
        }
        val floatY = ObjectAnimator.ofFloat(avatarRing, View.TRANSLATION_Y, 0f, -dp(6).toFloat(), 0f, dp(4).toFloat(), 0f).apply {
            duration = 3200; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        }
        val glow = ObjectAnimator.ofFloat(avatarGlow, View.ALPHA, 0.25f, 0.45f).apply {
            duration = 1800; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
        }
        idleAnimator = AnimatorSet().apply { playTogether(scaleX, scaleY, floatY, glow); start() }
    }

    private fun startListeningAnimation() {
        avatarRing.translationY = 0f
        avatarGlow.background = ringDrawable(accent, 4)
        val sx = ObjectAnimator.ofFloat(avatarImage, View.SCALE_X, 1.0f, 1.05f).apply {
            duration = 700; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
        }
        val sy = ObjectAnimator.ofFloat(avatarImage, View.SCALE_Y, 1.0f, 1.05f).apply {
            duration = 700; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
        }
        val glowAlpha = ObjectAnimator.ofFloat(avatarGlow, View.ALPHA, 0.35f, 0.9f).apply {
            duration = 700; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; interpolator = AccelerateDecelerateInterpolator()
        }
        ringPulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                val c = blendColors(accent, accentBlue, t)
                avatarGlow.background = ringDrawable(c, 4 + (t * 2).toInt())
            }
            start()
        }
        listeningAnimator = AnimatorSet().apply { playTogether(sx, sy, glowAlpha); start() }
    }

    private fun startSpeakingAnimation() {
        avatarRing.translationY = 0f
        avatarGlow.background = ringDrawable(accentAmber, 4)
        val sx = ObjectAnimator.ofFloat(avatarImage, View.SCALE_X, 1.0f, 1.06f, 0.99f, 1.04f, 1.0f).apply {
            duration = 520; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        }
        val sy = ObjectAnimator.ofFloat(avatarImage, View.SCALE_Y, 1.0f, 1.06f, 0.99f, 1.04f, 1.0f).apply {
            duration = 520; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        }
        val glow = ObjectAnimator.ofFloat(avatarGlow, View.ALPHA, 0.35f, 0.85f, 0.4f, 0.75f, 0.35f).apply {
            duration = 520; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
        }
        ringPulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener {
                val t = (it.animatedValue as Float)
                val c = blendColors(accentAmber, Color.parseColor("#FF7A00"), t)
                avatarGlow.background = ringDrawable(c, 4)
            }
            start()
        }
        speakingAnimator = AnimatorSet().apply { playTogether(sx, sy, glow); start() }
    }

    private fun stopAllAnimations() {
        idleAnimator?.cancel(); idleAnimator = null
        listeningAnimator?.cancel(); listeningAnimator = null
        speakingAnimator?.cancel(); speakingAnimator = null
        ringPulseAnimator?.cancel(); ringPulseAnimator = null
        if (::avatarImage.isInitialized) { avatarImage.scaleX = 1f; avatarImage.scaleY = 1f }
        if (::avatarRing.isInitialized) { avatarRing.translationY = 0f }
        if (::avatarGlow.isInitialized) { avatarGlow.alpha = 0.35f }
    }

    private fun ringDrawable(color: Int, strokeDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            setStroke(dp(strokeDp), color)
        }
    }

    private fun blendColors(c1: Int, c2: Int, ratio: Float): Int {
        val r = (Color.red(c1) * (1 - ratio) + Color.red(c2) * ratio).toInt()
        val g = (Color.green(c1) * (1 - ratio) + Color.green(c2) * ratio).toInt()
        val b = (Color.blue(c1) * (1 - ratio) + Color.blue(c2) * ratio).toInt()
        return Color.rgb(r, g, b)
    }

    private fun rounded(color: Int, radius: Float, strokeColor: Int? = null, strokeWidthPx: Int = 0): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radius
            setColor(color)
            if (strokeColor != null && strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
        }
    }

    private fun spaceW(widthDp: Int): View = Space(this).apply { layoutParams = LinearLayout.LayoutParams(dp(widthDp), 1) }
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
