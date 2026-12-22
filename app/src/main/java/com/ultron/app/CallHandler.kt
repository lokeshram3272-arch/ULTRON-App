package com.ultron.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Log

/**
 * 6. CallHandler - call state awareness + smart SMS/WhatsApp reply helper.
 * Note: actual auto-SMS/WhatsApp sending needs appropriate permissions and user consent.
 */
class CallHandler(private val context: Context) {

    data class CallEvent(
        val state: String,
        val incomingNumber: String?,
        val timestamp: Long = System.currentTimeMillis()
    )

    interface CallEventListener {
        fun onCallEvent(event: CallEvent)
    }

    companion object {
        private const val TAG = "UltronCallHandler"
        @Volatile var lastEvent: CallEvent? = null
        @Volatile var listener: CallEventListener? = null

        fun handleTelephonyState(context: Context, state: String?, number: String?) {
            val event = CallEvent(state = state ?: "UNKNOWN", incomingNumber = number)
            lastEvent = event
            Log.i(TAG, "Call state: ${event.state} number=${event.incomingNumber ?: "hidden"}")
            listener?.onCallEvent(event)
        }
    }

    /** BroadcastReceiver registered in manifest for PHONE_STATE. */
    class CallStateReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
            val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
            handleTelephonyState(context, state, number)
        }
    }

    fun getLastCallEvent(): CallEvent? = lastEvent

    fun suggestReply(contextHint: String = "busy"): String {
        return when (contextHint.lowercase()) {
            "busy" -> "Abhi busy hoon, thodi der me call karta hoon."
            "meeting" -> "Meeting me hoon, baad me baat karte hain."
            "driving" -> "Drive kar raha hoon, pahunch kar call karta hoon."
            else -> "Abhi available nahi hoon, thoda baad me baat karte hain."
        }
    }

    /** Sends SMS if SEND_SMS permission is granted. Use with care. */
    fun sendSms(phoneNumber: String, message: String): String {
        return try {
            val sms = context.getSystemService(SmsManager::class.java)
                ?: return "SMS service unavailable."
            sms.sendTextMessage(phoneNumber, null, message, null, null)
            "SMS sent to $phoneNumber."
        } catch (e: SecurityException) {
            "SMS permission nahi hai: ${e.message}"
        } catch (e: Exception) {
            "SMS send failed: ${e.message}"
        }
    }

    /** Helper to open WhatsApp chat with prefilled text (no auto-send). */
    fun openWhatsAppReply(phoneNumberWithCountryCode: String, message: String): String {
        return try {
            val clean = phoneNumberWithCountryCode.filter { it.isDigit() || it == '+' }.removePrefix("+")
            val uri = android.net.Uri.parse("https://wa.me/$clean?text=${android.net.Uri.encode(message)}")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            "WhatsApp reply screen opened."
        } catch (e: Exception) {
            "WhatsApp open nahi hua: ${e.message}"
        }
    }
}
