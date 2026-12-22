package com.ultron.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Reliable Hindi/Hinglish TTS helper.
 * - Always initialized with applicationContext
 * - Falls back hi-IN -> en-IN -> Locale.US -> device default if voice data is missing
 * - Uses AudioAttributes USAGE_ASSISTANT / CONTENT_TYPE_SPEECH (STREAM_MUSIC fallback)
 * - Queues speak() calls made before onInit() and flushes them automatically on init
 */
object UltronTts {

    private const val TAG = "UltronTts"

    interface SpeakListener {
        fun onStart() {}
        fun onDone() {}
        fun onError() {}
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val queue: ConcurrentLinkedQueue<Pair<String, SpeakListener?>> = ConcurrentLinkedQueue()

    @Volatile private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    @Volatile private var initializing = false
    @Volatile private var speaking = false
    @Volatile private var listener: SpeakListener? = null
    private var watchdog: Runnable? = null

    fun isSpeaking(): Boolean = speaking

    fun speak(context: Context, text: String, onDone: (() -> Unit)? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onDone?.invoke()
            return
        }
        val l = object : SpeakListener {
            override fun onDone() { onDone?.invoke() }
            override fun onError() { onDone?.invoke() }
        }
        mainHandler.post { speakInternal(context.applicationContext, clean, l) }
    }

    fun shutdown() {
        mainHandler.post {
            cancelWatchdog()
            try { tts?.stop() } catch (_: Exception) {}
            try { tts?.shutdown() } catch (_: Exception) {}
            tts = null
            ready = false
            initializing = false
            speaking = false
            listener = null
            queue.clear()
        }
    }

    private fun speakInternal(appContext: Context, text: String, speakListener: SpeakListener?) {
        val engine = tts
        if (engine != null && ready) {
            doSpeak(engine, text, speakListener)
            return
        }
        // Engine not initialized yet: queue and let onInit() flush automatically.
        queue.add(text to speakListener)
        if (initializing) return
        initializing = true
        try {
            tts = TextToSpeech(appContext.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val e = tts
                    if (e != null) {
                        configureEngine(e)
                        ready = true
                        drainQueue(e)
                    } else {
                        Log.e(TAG, "TTS engine null on init")
                        ready = false
                        drainQueueError()
                    }
                } else {
                    Log.e(TAG, "TTS init failed: $status")
                    ready = false
                    drainQueueError()
                }
                initializing = false
            }
        } catch (e: Exception) {
            Log.e(TAG, "TTS init exception: ${e.message}", e)
            initializing = false
            ready = false
            drainQueueError()
        }
    }

    private fun configureEngine(engine: TextToSpeech) {
        setBestAvailableLanguage(engine)
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            engine.setAudioAttributes(attrs)
        } catch (e: Exception) {
            Log.w(TAG, "setAudioAttributes failed, falling back to STREAM_MUSIC: ${e.message}")
            try { engine.setLegacyStreamType(AudioManager.STREAM_MUSIC) } catch (_: Exception) {}
        }
        try { engine.setSpeechRate(1.0f) } catch (_: Exception) {}
        try { engine.setPitch(1.02f) } catch (_: Exception) {}
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                cancelWatchdog()
                speaking = true
                val l = listener
                mainHandler.post { l?.onStart() }
            }
            override fun onDone(utteranceId: String?) {
                cancelWatchdog()
                speaking = false
                val l = listener
                listener = null
                mainHandler.post { l?.onDone() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onError(utteranceId, -1)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                Log.w(TAG, "Utterance error: $errorCode")
                cancelWatchdog()
                speaking = false
                val l = listener
                listener = null
                mainHandler.post { l?.onError() }
            }
        })
    }

    private fun setBestAvailableLanguage(engine: TextToSpeech) {
        val candidates = listOf(
            Locale("hi", "IN"),
            Locale("en", "IN"),
            Locale.US,
            Locale.getDefault()
        )
        for (locale in candidates) {
            try {
                val availability = engine.isLanguageAvailable(locale)
                if (availability == TextToSpeech.LANG_AVAILABLE ||
                    availability == TextToSpeech.LANG_COUNTRY_AVAILABLE ||
                    availability == TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
                ) {
                    val result = engine.setLanguage(locale)
                    if (result != TextToSpeech.LANG_MISSING_DATA &&
                        result != TextToSpeech.LANG_NOT_SUPPORTED
                    ) {
                        Log.i(TAG, "TTS language set to $locale")
                        return
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "TTS language $locale failed: ${e.message}")
            }
        }
        // Last resort: let the engine keep its own default voice instead of staying silent.
        Log.w(TAG, "No preferred TTS locale available; using engine default")
    }

    private fun drainQueue(engine: TextToSpeech) {
        // Speak the latest queued text to keep responses snappy.
        var last: Pair<String, SpeakListener?>? = null
        while (true) {
            val item = queue.poll() ?: break
            last?.second?.let { skipped -> mainHandler.post { skipped.onDone() } }
            last = item
        }
        val item = last ?: return
        doSpeak(engine, item.first, item.second)
    }

    private fun drainQueueError() {
        while (true) {
            val item = queue.poll() ?: break
            mainHandler.post { item.second?.onError() }
        }
    }

    private fun doSpeak(engine: TextToSpeech, text: String, speakListener: SpeakListener?) {
        cancelWatchdog()
        listener = speakListener
        try {
            val id = UUID.randomUUID().toString()
            val params = Bundle()
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
            // Some OEM TTS engines never fire onStart/onDone; release UI state after a safe max.
            val expectedMs = (text.length * 90L + 4000L).coerceIn(5000L, 30000L)
            val w = Runnable {
                if (listener === speakListener) {
                    Log.w(TAG, "TTS watchdog fired for utterance")
                    speaking = false
                    listener = null
                    mainHandler.post { speakListener?.onDone() }
                }
            }
            watchdog = w
            mainHandler.postDelayed(w, expectedMs)
        } catch (e: Exception) {
            Log.e(TAG, "Speak failed: ${e.message}", e)
            cancelWatchdog()
            speaking = false
            listener = null
            mainHandler.post { speakListener?.onError() }
        }
    }

    private fun cancelWatchdog() {
        watchdog?.let { mainHandler.removeCallbacks(it) }
        watchdog = null
    }
}
