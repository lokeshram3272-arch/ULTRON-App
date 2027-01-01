package com.aether.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * UI chat item displayed inside the conversation RecyclerView.
 */
data class ChatMessage(
    val id: Long,
    val sender: Sender,
    val text: String,
    val timestamp: String = currentTimestamp(),
    val actionOpenSettings: Boolean = false
) {
    enum class Sender {
        USER,
        BOT,
        LOADING,
        ERROR
    }

    companion object {
        private val idSequence = AtomicLong(1L)
        private val timeFormat = ThreadLocal.withInitial {
            SimpleDateFormat("hh:mm a", Locale.getDefault())
        }

        fun nextId(): Long = idSequence.getAndIncrement()

        fun currentTimestamp(): String =
            timeFormat.get()?.format(Date()).orEmpty()
    }
}

/**
 * Clean conversation turn sent in Gemini's multi-turn `contents` array.
 */
data class ConversationTurn(
    val role: String,
    val text: String
)
