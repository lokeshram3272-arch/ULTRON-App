package com.aether.app

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView

/**
 * Smooth RecyclerView adapter with directional slide-in/fade-in message animations,
 * glowing thinking indicator, and one-tap Settings action for missing API keys.
 */
class ChatAdapter(
    private val onOpenSettingsClick: () -> Unit
) : ListAdapter<ChatMessage, RecyclerView.ViewHolder>(DiffCallback) {

    private var lastAnimatedPosition = -1

    fun resetAnimations() {
        lastAnimatedPosition = -1
    }

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position).sender) {
            ChatMessage.Sender.USER -> VIEW_TYPE_USER
            ChatMessage.Sender.BOT -> VIEW_TYPE_BOT
            ChatMessage.Sender.ERROR -> VIEW_TYPE_ERROR
            ChatMessage.Sender.LOADING -> VIEW_TYPE_LOADING
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_USER -> UserViewHolder(
                inflater.inflate(R.layout.item_message_user, parent, false)
            )
            VIEW_TYPE_LOADING -> LoadingViewHolder(
                inflater.inflate(R.layout.item_message_loading, parent, false)
            )
            else -> BotViewHolder(
                inflater.inflate(R.layout.item_message_bot, parent, false),
                onOpenSettingsClick
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        when (holder) {
            is UserViewHolder -> holder.bind(item)
            is BotViewHolder -> holder.bind(item)
            is LoadingViewHolder -> holder.bind(item)
        }
        animateEntryIfNew(holder.itemView, position, item.sender)
    }

    private fun animateEntryIfNew(view: View, position: Int, sender: ChatMessage.Sender) {
        if (position <= lastAnimatedPosition) return
        lastAnimatedPosition = position
        view.alpha = 0f
        view.translationY = 20f
        view.translationX = if (sender == ChatMessage.Sender.USER) 36f else -36f
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .translationY(0f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        holder.itemView.animate().cancel()
        holder.itemView.alpha = 1f
        holder.itemView.translationX = 0f
        holder.itemView.translationY = 0f
        if (holder is LoadingViewHolder) {
            holder.stopPulse()
        }
        super.onViewDetachedFromWindow(holder)
    }

    private class UserViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvMessage: TextView = itemView.findViewById(R.id.tvMessage)
        private val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)

        fun bind(item: ChatMessage) {
            tvMessage.text = item.text
            tvTimestamp.text = item.timestamp
        }
    }

    private class BotViewHolder(
        itemView: View,
        private val onOpenSettingsClick: () -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val bubbleContainer: LinearLayout = itemView.findViewById(R.id.bubbleContainer)
        private val badgeDot: View = itemView.findViewById(R.id.badgeDot)
        private val tvSenderBadge: TextView = itemView.findViewById(R.id.tvSenderBadge)
        private val tvMessage: TextView = itemView.findViewById(R.id.tvMessage)
        private val btnBubbleAction: TextView = itemView.findViewById(R.id.btnBubbleAction)
        private val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)

        fun bind(item: ChatMessage) {
            val ctx = itemView.context
            val isError = item.sender == ChatMessage.Sender.ERROR

            bubbleContainer.setBackgroundResource(
                if (isError) R.drawable.bg_error_bubble else R.drawable.bg_bot_bubble
            )
            badgeDot.setBackgroundResource(
                if (isError) R.drawable.bg_error_dot else R.drawable.bg_status_dot
            )
            tvSenderBadge.setText(
                if (isError) R.string.error_badge else R.string.bot_badge
            )
            tvSenderBadge.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (isError) R.color.aether_error_text else R.color.aether_scarlet
                )
            )
            tvMessage.setTextColor(
                ContextCompat.getColor(
                    ctx,
                    if (isError) R.color.aether_error_text else R.color.aether_text_primary
                )
            )
            tvMessage.text = item.text
            tvTimestamp.text = item.timestamp

            if (item.actionOpenSettings) {
                btnBubbleAction.visibility = View.VISIBLE
                btnBubbleAction.setOnClickListener { onOpenSettingsClick() }
            } else {
                btnBubbleAction.visibility = View.GONE
                btnBubbleAction.setOnClickListener(null)
            }
        }
    }

    private class LoadingViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvLoading: TextView = itemView.findViewById(R.id.tvLoading)
        private var pulseAnimator: ObjectAnimator? = null

        fun bind(item: ChatMessage) {
            tvLoading.text = item.text.ifBlank {
                itemView.context.getString(R.string.thinking_text)
            }
            stopPulse()
            pulseAnimator = ObjectAnimator.ofFloat(tvLoading, View.ALPHA, 0.55f, 1f).apply {
                duration = 700L
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }

        fun stopPulse() {
            pulseAnimator?.cancel()
            pulseAnimator = null
            tvLoading.alpha = 1f
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<ChatMessage>() {
        override fun areItemsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: ChatMessage, newItem: ChatMessage): Boolean =
            oldItem == newItem
    }

    private companion object {
        const val VIEW_TYPE_USER = 1
        const val VIEW_TYPE_BOT = 2
        const val VIEW_TYPE_ERROR = 3
        const val VIEW_TYPE_LOADING = 4
    }
}
