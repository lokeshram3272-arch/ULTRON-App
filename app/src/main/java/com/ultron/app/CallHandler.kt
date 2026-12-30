package com.ultron.app

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat

/**
 * 6. CallHandler - call state awareness, auto-attend + speaker TTS, direct call, SMS & WhatsApp helper.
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
        const val DEFAULT_SCREENING_GREETING =
            "Hello, main Lokesh ka AI assistant bol raha hoon. Woh abhi busy hain, aap apna message bata sakte hain."
        @Volatile var lastEvent: CallEvent? = null
        @Volatile var listener: CallEventListener? = null
        @Volatile private var lastIncomingNumber: String? = null
        @Volatile private var lastAutoAnsweredAtMs: Long = 0L
        @Volatile private var pendingSpeakGreeting: Boolean = false
        @Volatile private var lastAutoSmsAtMs: Long = 0L
        @Volatile private var lastAutoSmsNumber: String? = null

        fun handleTelephonyState(context: Context, state: String?, number: String?) {
            val appCtx = context.applicationContext
            val cleanNumber = number?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanNumber != null) lastIncomingNumber = cleanNumber
            val resolvedNumber = cleanNumber ?: lastIncomingNumber
            val event = CallEvent(state = state ?: "UNKNOWN", incomingNumber = resolvedNumber)
            lastEvent = event
            Log.i(TAG, "Call state: ${event.state} number=${event.incomingNumber ?: "hidden"}")
            listener?.onCallEvent(event)

            when (state) {
                TelephonyManager.EXTRA_STATE_RINGING -> onIncomingRing(appCtx, resolvedNumber)
                TelephonyManager.EXTRA_STATE_OFFHOOK -> onCallOffhook(appCtx)
                TelephonyManager.EXTRA_STATE_IDLE -> {
                    pendingSpeakGreeting = false
                    lastIncomingNumber = null
                }
            }
        }

        private fun onIncomingRing(context: Context, number: String?) {
            val autoAnswer = Prefs.isAutoAnswerEnabled(context)
            val autoReply = Prefs.isAutoReplyEnabled(context)
            if (!autoAnswer) {
                if (autoReply && !number.isNullOrBlank()) {
                    sendAutoBusySmsOnce(context, number)
                }
                return
            }

            val now = System.currentTimeMillis()
            if (now - lastAutoAnsweredAtMs < 5000L) return

            val canAnswer = ContextCompat.checkSelfPermission(
                context, Manifest.permission.ANSWER_PHONE_CALLS
            ) == PackageManager.PERMISSION_GRANTED
            if (!canAnswer) {
                Log.w(TAG, "ANSWER_PHONE_CALLS permission missing; cannot auto-attend call")
                if (autoReply && !number.isNullOrBlank()) {
                    sendAutoBusySmsOnce(context, number)
                }
                return
            }

            lastAutoAnsweredAtMs = now
            pendingSpeakGreeting = true
            // Brief delay so telephony/AudioManager settles cleanly before answering.
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
                    @Suppress("DEPRECATION")
                    tm?.acceptRingingCall()
                    Log.i(TAG, "Auto-answered incoming call")
                } catch (e: Exception) {
                    pendingSpeakGreeting = false
                    Log.w(TAG, "Auto-answer failed: ${e.message}")
                    if (autoReply && !number.isNullOrBlank()) {
                        sendAutoBusySmsOnce(context, number)
                    }
                }
            }, 900L)
        }

        private fun onCallOffhook(context: Context) {
            if (!pendingSpeakGreeting) return
            pendingSpeakGreeting = false
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    @Suppress("DEPRECATION")
                    if (am != null) am.isSpeakerphoneOn = true
                } catch (e: Exception) {
                    Log.w(TAG, "Speakerphone toggle failed: ${e.message}")
                }
                // iPhone-style call screening: polite greeting, capture caller's message,
                // end call cleanly and report a summary to the user.
                val caller = lookupCallerName(context, lastIncomingNumber)
                val greeting = Prefs.getCallGreeting(context).ifBlank { DEFAULT_SCREENING_GREETING }
                val intent = Intent(UltronVoiceService.ACTION_SCREEN_CALL).apply {
                    setPackage(context.packageName)
                    putExtra(UltronVoiceService.EXTRA_CALLER_NAME, caller)
                    putExtra(UltronVoiceService.EXTRA_CALL_GREETING, greeting)
                }
                try {
                    ContextCompat.startForegroundService(context, intent)
                    Log.i(TAG, "Call screening started for $caller")
                } catch (e: Exception) {
                    Log.w(TAG, "Call screening launch failed: ${e.message}")
                    UltronTts.speak(context, greeting)
                }
            }, 900L)
        }

        /** Resolves an incoming number to a contact display name when available. */
        fun lookupCallerName(context: Context, number: String?): String {
            if (number.isNullOrBlank()) return "Caller"
            return try {
                val uri = Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    Uri.encode(number)
                )
                context.contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                    null, null, null
                )?.use { c ->
                    if (c.moveToFirst()) c.getString(0).takeIf { !it.isNullOrBlank() } else null
                } ?: number
            } catch (_: Exception) {
                number
            }
        }

        private fun sendAutoBusySmsOnce(context: Context, number: String) {
            val now = System.currentTimeMillis()
            if (number == lastAutoSmsNumber && now - lastAutoSmsAtMs < 60_000L) return
            val hasSms = ContextCompat.checkSelfPermission(
                context, Manifest.permission.SEND_SMS
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasSms) return
            lastAutoSmsNumber = number
            lastAutoSmsAtMs = now
            val res = CallHandler(context).sendSms(number, Prefs.getAutoReplyMessage(context))
            Log.i(TAG, "Auto-SMS on call: $res")
        }
    }

    /** BroadcastReceiver registered in manifest for PHONE_STATE. */
    class CallStateReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
            val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
            @Suppress("DEPRECATION")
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

    /** Places a direct call when CALL_PHONE is granted, otherwise opens the dialer. */
    fun placeCall(phoneNumber: String): String {
        val clean = phoneNumber.filter { it.isDigit() || it == '+' }
        if (clean.isBlank()) return "Number nahi mila."
        val hasDirectCall = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CALL_PHONE
        ) == PackageManager.PERMISSION_GRANTED
        val action = if (hasDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
        return try {
            context.startActivity(Intent(action, Uri.parse("tel:$clean")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            if (hasDirectCall) "Lo, $clean par direct call laga raha hoon."
            else "Lo, $clean ka dialer khol diya — call button dabao (direct call ke liye CALL_PHONE permission do)."
        } catch (e: Exception) {
            Log.w(TAG, "Call launch failed: ${e.message}")
            "Call launch nahi ho paya: ${e.message}"
        }
    }

    /** Sends SMS if SEND_SMS permission is granted. Use with care. */
    fun sendSms(phoneNumber: String, message: String): String {
        val clean = phoneNumber.filter { it.isDigit() || it == '+' }
        if (clean.isBlank()) return "SMS ke liye number chahiye."
        if (message.isBlank()) return "SMS ka message empty hai."
        return try {
            val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            } ?: return "SMS service unavailable."
            val parts = sms.divideMessage(message)
            if (parts.size > 1) {
                sms.sendMultipartTextMessage(clean, null, parts, null, null)
            } else {
                sms.sendTextMessage(clean, null, message, null, null)
            }
            "SMS bhej diya $clean ko."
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
            val uri = Uri.parse("https://wa.me/$clean?text=${Uri.encode(message)}")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            "WhatsApp reply screen opened."
        } catch (e: Exception) {
            "WhatsApp open nahi hua: ${e.message}"
        }
    }
}
