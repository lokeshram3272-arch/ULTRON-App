package com.ultron.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Instant, natural Hindi/Hinglish TTS.
 * - Pre-warmed at MainActivity.onCreate() so the audio pipeline is awake before the first reply
 * - Strictly prefers offline/local voices (zero network download latency)
 * - First sentence with QUEUE_FLUSH, remaining sentences with QUEUE_ADD for continuous streaming feel
 */
object UltronTts {

    private const val TAG = "UltronTts"
    private const val WARMUP_ID = "ultron_tts_warmup"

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
    @Volatile private var firstUtteranceId: String? = null
    @Volatile private var finalUtteranceId: String? = null
    @Volatile private var remainingUtterances = 0
    private var watchdog: Runnable? = null

    fun isSpeaking(): Boolean = speaking

    /** Pre-warm the engine as soon as the app opens; never queues user speech. */
    fun init(context: Context) {
        mainHandler.post { ensureEngine(context.applicationContext) }
    }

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
            firstUtteranceId = null
            finalUtteranceId = null
            remainingUtterances = 0
            queue.clear()
        }
    }

    private fun ensureEngine(appContext: Context) {
        if (initializing || (tts != null && ready)) {
            val engine = tts
            if (engine != null && ready) warmUp(engine)
            return
        }
        initializing = true
        try {
            tts = TextToSpeech(appContext.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val e = tts
                    if (e != null) {
                        configureEngine(e)
                        ready = true
                        warmUp(e)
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

    /** Tiny silent utterance wakes the Android audio track so the first real sentence starts instantly. */
    private fun warmUp(engine: TextToSpeech) {
        try {
            val params = Bundle()
            params.putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            engine.speak("", TextToSpeech.QUEUE_ADD, params, WARMUP_ID)
            Log.i(TAG, "TTS engine warmed up")
        } catch (e: Exception) {
            Log.w(TAG, "TTS warmup skipped: ${e.message}")
        }
    }

    private fun speakInternal(appContext: Context, text: String, speakListener: SpeakListener?) {
        val engine = tts
        if (engine != null && ready) {
            speakChunks(engine, text, speakListener)
            return
        }
        // Engine still initializing: queue and let onInit() flush automatically.
        queue.add(text to speakListener)
        ensureEngine(appContext)
    }

    private fun configureEngine(engine: TextToSpeech) {
        setBestAvailableVoice(engine)
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .setLegacyStreamType(AudioManager.STREAM_MUSIC)
                .build()
            engine.setAudioAttributes(attrs)
        } catch (e: Exception) {
            Log.w(TAG, "setAudioAttributes failed: ${e.message}")
        }
        try { engine.setSpeechRate(1.04f) } catch (_: Exception) {}
        try { engine.setPitch(1.03f) } catch (_: Exception) {}
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId == WARMUP_ID) return
                cancelWatchdog()
                speaking = true
                if (utteranceId == firstUtteranceId) {
                    val l = listener
                    mainHandler.post { l?.onStart() }
                }
                scheduleWatchdog((remainingUtterances * 4000L + 5000L).coerceIn(6000L, 60000L), listener)
            }
            override fun onDone(utteranceId: String?) {
                if (utteranceId == WARMUP_ID) return
                finishUtterance(utteranceId, error = false)
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == WARMUP_ID) return
                onError(utteranceId, -1)
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == WARMUP_ID) return
                Log.w(TAG, "Utterance error: $errorCode")
                finishUtterance(utteranceId, error = true)
            }
        })
    }

    private fun setBestAvailableVoice(engine: TextToSpeech) {
        val voices: List<Voice> = try {
            engine.voices?.toList().orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "engine.voices unavailable: ${e.message}")
            emptyList()
        }
        // Strictly prefer offline/local voices: network voices cause multi-second download latency.
        val offline = voices.filter { !it.isNetworkConnectionRequired }
        val network = voices.filter { it.isNetworkConnectionRequired }

        fun best(pool: List<Voice>, language: String, country: String?): Voice? =
            pool.filter { v ->
                v.locale.language.equals(language, ignoreCase = true) &&
                    (country == null || v.locale.country.equals(country, ignoreCase = true))
            }.maxByOrNull { v ->
                v.quality * 10 + (if (v.locale.country.equals(country ?: "", ignoreCase = true)) 1 else 0)
            }

        fun tryVoice(v: Voice?): Boolean {
            if (v == null) return false
            return try {
                if (engine.setVoice(v) == TextToSpeech.SUCCESS) {
                    Log.i(TAG, "TTS voice: ${v.name} (${v.locale}, q=${v.quality}, offline=${!v.isNetworkConnectionRequired})")
                    true
                } else false
            } catch (e: Exception) {
                Log.w(TAG, "setVoice failed: ${e.message}")
                false
            }
        }

        fun tryLanguage(locale: Locale): Boolean {
            return try {
                val availability = engine.isLanguageAvailable(locale)
                if (availability != TextToSpeech.LANG_AVAILABLE &&
                    availability != TextToSpeech.LANG_COUNTRY_AVAILABLE &&
                    availability != TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE
                ) return false
                val result = engine.setLanguage(locale)
                if (result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED) {
                    Log.i(TAG, "TTS language set to $locale")
                    true
                } else false
            } catch (e: Exception) {
                Log.w(TAG, "TTS language $locale failed: ${e.message}")
                false
            }
        }

        // Never let setLanguage pick a network voice while any local voice exists.
        fun safeTryLanguage(locale: Locale): Boolean {
            val hasNetworkForLang = network.any {
                it.locale.language.equals(locale.language, ignoreCase = true)
            }
            if (offline.isNotEmpty() && hasNetworkForLang) return false
            return tryLanguage(locale)
        }

        // Local fallback order: hi-IN (best local quality) -> en-IN (local) -> hi-IN default -> Locale.US (local)
        if (tryVoice(best(offline, "hi", "IN"))) return
        if (tryVoice(best(offline, "en", "IN"))) return
        if (safeTryLanguage(Locale("hi", "IN"))) return
        if (tryVoice(best(offline, "en", "US"))) return
        if (safeTryLanguage(Locale.US)) return

        // Only if NO local voice exists at all, fall back to a network voice.
        if (offline.isEmpty()) {
            if (tryVoice(best(network, "hi", "IN"))) return
            if (tryVoice(best(network, "en", "IN"))) return
            if (tryVoice(best(network, "en", "US"))) return
            if (tryLanguage(Locale("hi", "IN"))) return
            if (tryLanguage(Locale.US)) return
        }

        if (tryLanguage(Locale.getDefault())) return
        Log.w(TAG, "No preferred TTS voice available; using engine default")
    }

    private fun splitIntoChunks(text: String): List<String> {
        val parts = text.split(Regex("[.!?।\\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return parts.ifEmpty { listOf(text.trim()) }
    }

    private fun speakChunks(engine: TextToSpeech, text: String, speakListener: SpeakListener?) {
        cancelWatchdog()
        val chunks = splitIntoChunks(text)
        val ids = chunks.map { UUID.randomUUID().toString() }
        listener = speakListener
        firstUtteranceId = ids.firstOrNull()
        finalUtteranceId = ids.lastOrNull()
        remainingUtterances = chunks.size
        val params = Bundle()

        for (i in chunks.indices) {
            // First sentence fires immediately (QUEUE_FLUSH); the rest flow continuously (QUEUE_ADD).
            val mode = if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine.speak(chunks[i], mode, params, ids[i])
        }
        scheduleWatchdog((text.length * 90L + 4000L * chunks.size).coerceIn(6000L, 60000L), speakListener)
    }

    private fun finishUtterance(utteranceId: String?, error: Boolean) {
        if (!error && remainingUtterances > 1 && utteranceId != finalUtteranceId) {
            remainingUtterances--
            return
        }
        cancelWatchdog()
        remainingUtterances = 0
        speaking = false
        val l = listener
        listener = null
        firstUtteranceId = null
        finalUtteranceId = null
        mainHandler.post { if (error) l?.onError() else l?.onDone() }
    }

    private fun drainQueue(engine: TextToSpeech) {
        // Speak only the latest queued text to keep responses snappy.
        var last: Pair<String, SpeakListener?>? = null
        while (true) {
            val item = queue.poll() ?: break
            last?.second?.let { skipped -> mainHandler.post { skipped.onDone() } }
            last = item
        }
        val item = last ?: return
        speakChunks(engine, item.first, item.second)
    }

    private fun drainQueueError() {
        while (true) {
            val item = queue.poll() ?: break
            mainHandler.post { item.second?.onError() }
        }
    }

    private fun scheduleWatchdog(delayMs: Long, speakListener: SpeakListener?) {
        cancelWatchdog()
        val w = Runnable {
            if (listener === speakListener) {
                Log.w(TAG, "TTS watchdog fired for utterance")
                cancelWatchdog()
                remainingUtterances = 0
                speaking = false
                listener = null
                firstUtteranceId = null
                finalUtteranceId = null
                mainHandler.post { speakListener?.onDone() }
            }
        }
        watchdog = w
        mainHandler.postDelayed(w, delayMs)
    }

    private fun cancelWatchdog() {
        watchdog?.let { mainHandler.removeCallbacks(it) }
        watchdog = null
    }
}
