package com.ultron.app

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import java.util.Locale

/**
 * Permission-first WhatsApp/Instagram reply listener.
 * NEVER sends a reply automatically: for normal 1:1 text DMs it stores the sender,
 * message and Notification.Action as pendingReply and asks the user for confirmation.
 * CommandRouter sends the Gemini-generated reply only after an explicit "yes send".
 */
class UltronNotificationService : NotificationListenerService() {

    data class PendingReply(
        val packageName: String,
        val senderName: String,
        val messageText: String,
        val action: Notification.Action,
        val timestamp: Long
    )

    companion object {
        private const val TAG = "UltronNotif"
        @Volatile var pendingReply: PendingReply? = null

        private val SUPPORTED_PACKAGES = setOf(
            "com.whatsapp",
            "com.whatsapp.w4b",
            "com.instagram.android",
            "com.facebook.orca"
        )

        private val SKIP_MARKERS = listOf(
            "instagram.com/reel",
            "youtu.be",
            "youtube.com",
            "http://",
            "https://",
            "sent a reel",
            "sent a post",
            "shared a video"
        )

        fun isBlockedContent(text: String): Boolean {
            val low = text.lowercase(Locale.ROOT)
            return SKIP_MARKERS.any { low.contains(it) }
        }

        /** Sends the confirmed reply through the saved Notification.Action RemoteInput. */
        fun sendPendingReply(replyText: String): Boolean {
            val pending = pendingReply ?: return false
            val clean = replyText.trim()
            if (clean.isEmpty()) return false
            val action = pending.action
            val inputs = action.remoteInputs
            if (inputs.isNullOrEmpty() || action.actionIntent == null) return false
            return try {
                val sendIntent = Intent()
                val results = Bundle()
                for (ri in inputs) results.putCharSequence(ri.resultKey, clean)
                RemoteInput.addResultsToIntent(inputs, sendIntent, results)
                action.actionIntent.send(null, 0, sendIntent)
                pendingReply = null
                Log.i(TAG, "Confirmed reply sent to ${pending.senderName} (${pending.packageName})")
                true
            } catch (e: Exception) {
                Log.w(TAG, "Confirmed reply send failed: ${e.message}")
                false
            }
        }

        fun clearPendingReply() {
            pendingReply = null
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg !in SUPPORTED_PACKAGES) return
        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val extras = notif.extras ?: return
        val senderName = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val messageText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (senderName.isEmpty() || messageText.isEmpty()) return
        if (isGroupChat(pkg, notif, senderName, messageText)) return
        if (isBlockedContent(messageText) || isBlockedContent(senderName)) return

        val replyAction = notif.actions?.firstOrNull { action ->
            !action.remoteInputs.isNullOrEmpty() && action.actionIntent != null
        } ?: return

        pendingReply = PendingReply(pkg, senderName, messageText, replyAction, sbn.postTime)
        val prompt = "$senderName ka message aaya hai: '$messageText'. Kya main reply bhej doon?"
        Log.i(TAG, "Pending reply from $senderName ($pkg)")
        try {
            UltronTts.speak(applicationContext, prompt)
        } catch (e: Exception) {
            Log.w(TAG, "Reply prompt TTS failed: ${e.message}")
        }
        sendBroadcast(Intent(UltronVoiceService.ACTION_HEARD).apply {
            setPackage(packageName)
            putExtra(UltronVoiceService.EXTRA_TEXT, prompt)
        })
    }

    /** Skip group chats and app/status summaries; keep only normal direct text messages. */
    private fun isGroupChat(pkg: String, notif: Notification, senderName: String, messageText: String): Boolean {
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)
        if (style?.isGroupConversation == true) return true
        val lowTitle = senderName.lowercase(Locale.ROOT)
        val lowBody = messageText.lowercase(Locale.ROOT)
        if (lowTitle in setOf("whatsapp", "whatsapp business", "instagram", "messenger")) return true
        if (listOf("group", "ग्रुप", "समूह").any { lowTitle.contains(it) }) return true
        if (listOf(
                "added you", "joined the group", "created group", "started a group",
                "ग्रुप में", "समूह में"
            ).any { lowBody.contains(it) }
        ) return true
        // WhatsApp group notifications typically prefix the body with "Sender: message".
        if (pkg.startsWith("com.whatsapp") && style != null &&
            Regex("^[^:]{1,40}:\\s").containsMatchIn(messageText)
        ) return true
        return false
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {}
}
