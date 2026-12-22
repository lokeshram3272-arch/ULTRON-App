package com.ultron.app

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

/**
 * 8. SocialAutomation - NotificationListenerService skeleton for WhatsApp/Instagram auto-reply.
 * User must enable notification access in system settings.
 */
class SocialAutomation : NotificationListenerService() {

    data class IncomingMessage(
        val packageName: String,
        val title: String?,
        val text: String?,
        val timestamp: Long
    )

    interface AutoReplyEngine {
        fun shouldReply(message: IncomingMessage): Boolean
        fun buildReply(message: IncomingMessage): String?
    }

    class DefaultAutoReplyEngine : AutoReplyEngine {
        override fun shouldReply(message: IncomingMessage): Boolean = false // safe default: off
        override fun buildReply(message: IncomingMessage): String? = null
    }

    companion object {
        private const val TAG = "UltronSocial"
        @Volatile var engine: AutoReplyEngine = DefaultAutoReplyEngine()
        @Volatile var lastMessage: IncomingMessage? = null

        private val SUPPORTED_PACKAGES = setOf(
            "com.whatsapp",
            "com.instagram.android",
            "com.facebook.orca" // Messenger
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg !in SUPPORTED_PACKAGES) return

        val extras = sbn.notification.extras
        val title = extras.getString(Notification.EXTRA_TITLE)
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val msg = IncomingMessage(pkg, title, text, sbn.postTime)
        lastMessage = msg
        Log.i(TAG, "Notification from $pkg title=$title text=$text")

        // Auto-reply hook: actual reply sending requires Accessibility/intent-based action per app.
        if (engine.shouldReply(msg)) {
            val reply = engine.buildReply(msg)
            Log.i(TAG, "Auto-reply (hook): $reply")
            // TODO: wire app-specific reply action (MessagingStyle quick reply / accessibility).
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        // no-op
    }
}
