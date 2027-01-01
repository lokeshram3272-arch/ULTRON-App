package com.aether.app

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Dialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import okhttp3.Call

/**
 * Futuristic AI HUD / Dashboard and Chat interface for Aether.
 * Reads the Gemini API key dynamically from SharedPreferences via [AetherPrefs].
 */
class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: View
    private lateinit var aetherOrb: AetherOrbView
    private lateinit var statusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var btnClearChat: ImageButton
    private lateinit var btnSettings: ImageButton
    private lateinit var settingsAlertDot: View

    private lateinit var dashboardContainer: ScrollView
    private lateinit var bannerMissingKey: View
    private lateinit var cardAskAnything: View
    private lateinit var cardCodeHelper: View
    private lateinit var cardDailyPlanner: View
    private lateinit var cardStoreManager: View

    private lateinit var recyclerChat: RecyclerView
    private lateinit var inputContainer: View
    private lateinit var etMessage: EditText
    private lateinit var sendGlowHalo: View
    private lateinit var btnSend: ImageButton

    private val chatAdapter = ChatAdapter { showSettingsDialog() }
    private val messages = mutableListOf<ChatMessage>()
    private val conversationHistory = mutableListOf<ConversationTurn>()

    private var activeCall: Call? = null
    private var loadingMessageId: Long? = null
    private var isRequestInFlight = false
    private var requestGeneration = 0L
    private var sendGlowAnimator: ObjectAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        setContentView(R.layout.activity_main)

        bindViews()
        applyWindowInsets()
        setupRecyclerView()
        setupListeners()
        startSendGlowPulse()
        refreshApiKeyIndicators()
        showDashboardState()
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
        aetherOrb = findViewById(R.id.aetherOrb)
        statusDot = findViewById(R.id.statusDot)
        tvStatus = findViewById(R.id.tvStatus)
        btnClearChat = findViewById(R.id.btnClearChat)
        btnSettings = findViewById(R.id.btnSettings)
        settingsAlertDot = findViewById(R.id.settingsAlertDot)

        dashboardContainer = findViewById(R.id.dashboardContainer)
        bannerMissingKey = findViewById(R.id.bannerMissingKey)
        cardAskAnything = findViewById(R.id.cardAskAnything)
        cardCodeHelper = findViewById(R.id.cardCodeHelper)
        cardDailyPlanner = findViewById(R.id.cardDailyPlanner)
        cardStoreManager = findViewById(R.id.cardStoreManager)

        recyclerChat = findViewById(R.id.recyclerChat)
        inputContainer = findViewById(R.id.inputContainer)
        etMessage = findViewById(R.id.etMessage)
        sendGlowHalo = findViewById(R.id.sendGlowHalo)
        btnSend = findViewById(R.id.btnSend)
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { view, insets ->
            val barsAndKeyboard = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(
                barsAndKeyboard.left,
                barsAndKeyboard.top,
                barsAndKeyboard.right,
                barsAndKeyboard.bottom
            )
            if (insets.isVisible(WindowInsetsCompat.Type.ime()) && messages.isNotEmpty()) {
                recyclerChat.post { scrollToLatest() }
            }
            insets
        }
    }

    private fun setupRecyclerView() {
        recyclerChat.apply {
            layoutManager = LinearLayoutManager(this@MainActivity).apply {
                stackFromEnd = false
            }
            adapter = chatAdapter
            itemAnimator?.apply {
                changeDuration = 160L
                addDuration = 220L
                removeDuration = 150L
            }
        }
    }

    private fun setupListeners() {
        aetherOrb.setOnClickListener {
            aetherOrb.triggerTapPulse()
            etMessage.requestFocus()
        }

        btnSettings.setOnClickListener { showSettingsDialog() }
        bannerMissingKey.setOnClickListener { showSettingsDialog() }
        btnClearChat.setOnClickListener { resetConversation() }

        cardAskAnything.setOnClickListener {
            launchQuickModule(getString(R.string.card_ask_prompt))
        }
        cardCodeHelper.setOnClickListener {
            launchQuickModule(getString(R.string.card_code_prompt))
        }
        cardDailyPlanner.setOnClickListener {
            launchQuickModule(getString(R.string.card_planner_prompt))
        }
        cardStoreManager.setOnClickListener {
            launchQuickModule(getString(R.string.card_store_prompt))
        }

        etMessage.setOnFocusChangeListener { _, hasFocus ->
            inputContainer.setBackgroundResource(
                if (hasFocus) R.drawable.bg_input_dock_focused else R.drawable.bg_input_dock_idle
            )
        }

        etMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateSendGlowIntensity(!s.isNullOrBlank())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        btnSend.setOnClickListener {
            btnSend.animate()
                .scaleX(0.90f)
                .scaleY(0.90f)
                .setDuration(80L)
                .withEndAction {
                    btnSend.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                }
                .start()
            sendPrompt(etMessage.text?.toString().orEmpty(), clearInput = true)
        }

        etMessage.setOnEditorActionListener { _, actionId, event ->
            val isSendAction = actionId == EditorInfo.IME_ACTION_SEND
            val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN &&
                !event.isShiftPressed
            if (isSendAction || isEnterKey) {
                sendPrompt(etMessage.text?.toString().orEmpty(), clearInput = true)
                true
            } else {
                false
            }
        }
    }

    private fun startSendGlowPulse() {
        sendGlowAnimator?.cancel()
        sendGlowAnimator = ObjectAnimator.ofFloat(sendGlowHalo, View.ALPHA, 0.35f, 0.90f).apply {
            duration = 1600L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            start()
        }
        updateSendGlowIntensity(false)
    }

    private fun updateSendGlowIntensity(hasText: Boolean) {
        val scale = if (hasText && !isRequestInFlight) 1.08f else 0.92f
        sendGlowHalo.animate().scaleX(scale).scaleY(scale).setDuration(180L).start()
    }

    private fun launchQuickModule(prompt: String) {
        aetherOrb.triggerTapPulse()
        sendPrompt(prompt, clearInput = false)
    }

    private fun showDashboardState() {
        messages.clear()
        conversationHistory.clear()
        chatAdapter.resetAnimations()
        chatAdapter.submitList(emptyList())

        recyclerChat.visibility = View.GONE
        dashboardContainer.visibility = View.VISIBLE
        dashboardContainer.alpha = 0f
        dashboardContainer.animate().alpha(1f).setDuration(220L).start()
        refreshApiKeyIndicators()
    }

    private fun switchToChatView() {
        if (recyclerChat.visibility == View.VISIBLE) return
        dashboardContainer.animate().cancel()
        dashboardContainer.visibility = View.GONE
        recyclerChat.visibility = View.VISIBLE
        recyclerChat.alpha = 0f
        recyclerChat.animate().alpha(1f).setDuration(220L).start()
    }

    private fun resetConversation() {
        requestGeneration++
        activeCall?.cancel()
        activeCall = null
        loadingMessageId = null
        setThinkingState(false)
        showDashboardState()
    }

    private fun sendPrompt(rawPrompt: String, clearInput: Boolean) {
        if (isRequestInFlight) return

        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) return

        if (clearInput) {
            etMessage.setText("")
        }

        switchToChatView()

        messages.add(
            ChatMessage(
                id = ChatMessage.nextId(),
                sender = ChatMessage.Sender.USER,
                text = prompt
            )
        )

        val savedKey = AetherPrefs.getApiKey(this)
        if (savedKey.isBlank()) {
            messages.add(
                ChatMessage(
                    id = ChatMessage.nextId(),
                    sender = ChatMessage.Sender.ERROR,
                    text = "Gemini API key abhi save nahi hai.\nSettings me apni key paste karke Save karo taaki Aether reply kar sake.",
                    actionOpenSettings = true
                )
            )
            submitChatList(scrollToBottom = true)
            return
        }

        val thinkingId = ChatMessage.nextId()
        loadingMessageId = thinkingId
        messages.add(
            ChatMessage(
                id = thinkingId,
                sender = ChatMessage.Sender.LOADING,
                text = getString(R.string.thinking_text)
            )
        )

        val currentGeneration = ++requestGeneration
        setThinkingState(true)
        submitChatList(scrollToBottom = true)

        GeminiClient.sendMessage(
            context = applicationContext,
            apiKey = savedKey,
            history = conversationHistory,
            userMessage = prompt,
            onCallCreated = { call ->
                if (currentGeneration == requestGeneration && !isFinishing && !isDestroyed) {
                    activeCall = call
                } else {
                    call.cancel()
                }
            },
            onSuccess = { reply ->
                if (currentGeneration != requestGeneration || isFinishing || isDestroyed) return@sendMessage
                activeCall = null
                removeLoadingIndicator()
                setThinkingState(false)

                conversationHistory.add(ConversationTurn(role = "user", text = prompt))
                conversationHistory.add(ConversationTurn(role = "model", text = reply))
                trimHistoryIfNeeded()

                messages.add(
                    ChatMessage(
                        id = ChatMessage.nextId(),
                        sender = ChatMessage.Sender.BOT,
                        text = reply
                    )
                )
                submitChatList(scrollToBottom = true)
            },
            onError = { errorText, isMissingKey ->
                if (currentGeneration != requestGeneration || isFinishing || isDestroyed) return@sendMessage
                activeCall = null
                removeLoadingIndicator()
                setThinkingState(false)

                messages.add(
                    ChatMessage(
                        id = ChatMessage.nextId(),
                        sender = ChatMessage.Sender.ERROR,
                        text = errorText,
                        actionOpenSettings = isMissingKey
                    )
                )
                submitChatList(scrollToBottom = true)
            }
        )
    }

    private fun showSettingsDialog() {
        val dialog = Dialog(this, R.style.Theme_Aether_Dialog)
        dialog.setContentView(R.layout.dialog_settings)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                (resources.displayMetrics.widthPixels * 0.90f).toInt(),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val tvKeyStatus = dialog.findViewById<TextView>(R.id.tvKeyStatus)
        val etApiKeyInput = dialog.findViewById<EditText>(R.id.etApiKeyInput)
        val btnClearKey = dialog.findViewById<TextView>(R.id.btnClearKey)
        val btnCancel = dialog.findViewById<TextView>(R.id.btnCancelSettings)
        val btnSave = dialog.findViewById<TextView>(R.id.btnSaveKey)

        val existingKey = AetherPrefs.getApiKey(this)
        if (existingKey.isNotBlank()) {
            etApiKeyInput.setText(existingKey)
            etApiKeyInput.setSelection(existingKey.length)
            tvKeyStatus.text = getString(R.string.settings_status_saved, AetherPrefs.maskedKey(this))
            tvKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.aether_cyan))
        } else {
            tvKeyStatus.text = getString(R.string.settings_status_empty)
            tvKeyStatus.setTextColor(ContextCompat.getColor(this, R.color.aether_text_muted))
        }

        btnClearKey.setOnClickListener {
            AetherPrefs.clearApiKey(this)
            etApiKeyInput.setText("")
            refreshApiKeyIndicators()
            Toast.makeText(this, "API key cleared.", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnSave.setOnClickListener {
            val entered = etApiKeyInput.text?.toString()?.trim().orEmpty()
            if (entered.isBlank()) {
                Toast.makeText(this, "Valid Gemini API key paste karo.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            AetherPrefs.setApiKey(this, entered)
            refreshApiKeyIndicators()
            aetherOrb.triggerTapPulse()
            Toast.makeText(this, "Gemini API key saved!", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun refreshApiKeyIndicators() {
        val hasKey = AetherPrefs.hasApiKey(this)
        settingsAlertDot.visibility = if (hasKey) View.GONE else View.VISIBLE
        bannerMissingKey.visibility = if (hasKey) View.GONE else View.VISIBLE
    }

    private fun removeLoadingIndicator() {
        val targetId = loadingMessageId ?: return
        messages.removeAll { it.id == targetId }
        loadingMessageId = null
    }

    private fun setThinkingState(thinking: Boolean) {
        isRequestInFlight = thinking
        aetherOrb.setThinking(thinking)
        tvStatus.setText(if (thinking) R.string.status_thinking else R.string.status_online)
        statusDot.setBackgroundResource(
            if (thinking) R.drawable.bg_violet_dot else R.drawable.bg_status_dot
        )
        btnSend.isEnabled = !thinking
        btnSend.alpha = if (thinking) 0.45f else 1f
        updateSendGlowIntensity(!etMessage.text.isNullOrBlank())
    }

    private fun trimHistoryIfNeeded() {
        while (conversationHistory.size > MAX_HISTORY_TURNS && conversationHistory.size >= 2) {
            conversationHistory.removeAt(0)
            conversationHistory.removeAt(0)
        }
    }

    private fun submitChatList(scrollToBottom: Boolean) {
        chatAdapter.submitList(messages.toList()) {
            if (scrollToBottom) {
                scrollToLatest()
            }
        }
    }

    private fun scrollToLatest() {
        val lastIndex = messages.lastIndex
        if (lastIndex >= 0) {
            recyclerChat.smoothScrollToPosition(lastIndex)
        }
    }

    override fun onDestroy() {
        activeCall?.cancel()
        activeCall = null
        sendGlowAnimator?.cancel()
        super.onDestroy()
    }

    private companion object {
        const val MAX_HISTORY_TURNS = 20
    }
}
