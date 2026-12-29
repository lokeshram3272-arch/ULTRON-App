package com.ultron.app

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * 8. SocialAutomation - NotificationListenerService for SMS/WhatsApp/Instagram/Messenger auto-reply.
 * User must enable notification access in system settings and toggle Auto-Reply ON.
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

    class DefaultAutoReplyEngine(private val contextProvider: () -> android.content.Context?) : AutoReplyEngine {
        override fun shouldReply(message: IncomingMessage): Boolean {
            val ctx = contextProvider() ?: return false
            if (!Prefs.isAutoReplyEnabled(ctx)) return false
            val t = message.title?.trim().orEmpty()
            val body = message.text?.trim().orEmpty()
            if (t.isEmpty() || body.isEmpty()) return false
            // Skip common summary/status notifications rather than direct messages.
            val lowTitle = t.lowercase()
            if (lowTitle == "whatsapp" || lowTitle.contains("checking for new messages")) return false
            return true
        }

        override fun buildReply(message: IncomingMessage): String? {
            val ctx = contextProvider() ?: return null
            return Prefs.getAutoReplyMessage(ctx)
        }
    }

    companion object {
        private const val TAG = "UltronSocial"
        @Volatile var engine: AutoReplyEngine? = null
        @Volatile var lastMessage: IncomingMessage? = null
        private val replyCooldown = ConcurrentHashMap<String, Long>()
        private const val COOLDOWN_MS = 60_000L

        private val SUPPORTED_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.google.android.apps.messaging",
            "com.android.mms",
            "com.samsung.android.messaging",
            "com.instagram.android",
            "com.facebook.orca"
        )
    }

    override fun onCreate() {
        super.onCreate()
        if (engine == null) engine = DefaultAutoReplyEngine { applicationContext }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg !in SUPPORTED_PACKAGES) return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        val msg = IncomingMessage(pkg, title, text, sbn.postTime)
        lastMessage = msg
        Log.i(TAG, "Notification from $pkg title=$title text=$text")

        val activeEngine = engine ?: DefaultAutoReplyEngine { applicationContext }
        if (!activeEngine.shouldReply(msg)) return

        val senderKey = "$pkg|${title.orEmpty().lowercase()}"
        val now = System.currentTimeMillis()
        val prev = replyCooldown[senderKey] ?: 0L
        if (now - prev < COOLDOWN_MS) return

        val reply = activeEngine.buildReply(msg)?.trim().orEmpty()
        if (reply.isEmpty()) return

        if (sendNotificationQuickReply(notif, reply)) {
            replyCooldown[senderKey] = now
            Log.i(TAG, "Auto-reply sent to $pkg ($title): $reply")
        }
    }

    private fun sendNotificationQuickReply(notification: Notification, replyText: String): Boolean {
        val actions = notification.actions ?: return false
        for (action in actions) {
            val inputs = action.remoteInputs
            if (inputs.isNullOrEmpty() || action.actionIntent == null) continue
            return try {
                val intent = Intent()
                val bundle = Bundle()
                for (ri in inputs) {
                    bundle.putCharSequence(ri.resultKey, replyText)
                }
                RemoteInput.addResultsToIntent(inputs, intent, bundle)
                action.actionIntent.send(this, 0, intent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Quick reply send failed: ${e.message}")
                false
            }
        }
        return false
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        // no-op
    }
}
