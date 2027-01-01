package com.aether.app

import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import okhttp3.Call

// Paste your Google AI Studio / Gemini API key below before building & running.
private const val GEMINI_API_KEY = "PASTE_YOUR_GEMINI_API_KEY_HERE"

/**
 * Main chat interface for the Aether AI Assistant.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var rootLayout: View
    private lateinit var aetherOrb: AetherOrbView
    private lateinit var tvStatus: TextView
    private lateinit var recyclerChat: RecyclerView
    private lateinit var etMessage: EditText
    private lateinit var btnSend: ImageButton
    private lateinit var btnClearChat: ImageButton

    private val chatAdapter = ChatAdapter()
    private val messages = mutableListOf<ChatMessage>()
    private val conversationHistory = mutableListOf<ConversationTurn>()

    private var activeCall: Call? = null
    private var loadingMessageId: Long? = null
    private var isRequestInFlight = false
    private var requestGeneration = 0L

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
        seedWelcomeMessage()
    }

    private fun bindViews() {
        rootLayout = findViewById(R.id.rootLayout)
        aetherOrb = findViewById(R.id.aetherOrb)
        tvStatus = findViewById(R.id.tvStatus)
        recyclerChat = findViewById(R.id.recyclerChat)
        etMessage = findViewById(R.id.etMessage)
        btnSend = findViewById(R.id.btnSend)
        btnClearChat = findViewById(R.id.btnClearChat)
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
                addDuration = 200L
                removeDuration = 140L
            }
        }
    }

    private fun setupListeners() {
        btnSend.setOnClickListener { sendCurrentInput() }
        btnClearChat.setOnClickListener { resetConversation() }

        etMessage.setOnEditorActionListener { _, actionId, event ->
            val isSendAction = actionId == EditorInfo.IME_ACTION_SEND
            val isEnterKey = event?.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN &&
                !event.isShiftPressed
            if (isSendAction || isEnterKey) {
                sendCurrentInput()
                true
            } else {
                false
            }
        }
    }

    private fun seedWelcomeMessage() {
        messages.clear()
        conversationHistory.clear()
        chatAdapter.resetAnimations()
        messages.add(
            ChatMessage(
                id = ChatMessage.nextId(),
                sender = ChatMessage.Sender.BOT,
                text = getString(R.string.welcome_message)
            )
        )
        submitChatList(scrollToBottom = false)
    }

    private fun resetConversation() {
        requestGeneration++
        activeCall?.cancel()
        activeCall = null
        loadingMessageId = null
        setThinkingState(false)
        seedWelcomeMessage()
    }

    private fun sendCurrentInput() {
        if (isRequestInFlight) return

        val prompt = etMessage.text?.toString()?.trim().orEmpty()
        if (prompt.isEmpty()) return

        etMessage.setText("")

        messages.add(
            ChatMessage(
                id = ChatMessage.nextId(),
                sender = ChatMessage.Sender.USER,
                text = prompt
            )
        )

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
            apiKey = GEMINI_API_KEY,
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
            onError = { errorText ->
                if (currentGeneration != requestGeneration || isFinishing || isDestroyed) return@sendMessage
                activeCall = null
                removeLoadingIndicator()
                setThinkingState(false)

                messages.add(
                    ChatMessage(
                        id = ChatMessage.nextId(),
                        sender = ChatMessage.Sender.ERROR,
                        text = errorText
                    )
                )
                submitChatList(scrollToBottom = true)
            }
        )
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
        btnSend.isEnabled = !thinking
        btnSend.alpha = if (thinking) 0.45f else 1f
    }

    private fun trimHistoryIfNeeded() {
        // Keep the latest 20 turns (10 user/model exchanges) so payloads stay compact and start with "user".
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
        super.onDestroy()
    }

    private companion object {
        const val MAX_HISTORY_TURNS = 20
    }
}
