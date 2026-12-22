package com.ultron.app

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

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
            try { tts?.stop() } catch (_: Exception) {}
            try { tts?.shutdown() } catch (_: Exception) {}
            tts = null
            ready = false
            initializing = false
            speaking = false
            queue.clear()
        }
    }

    private fun speakInternal(appContext: Context, text: String, speakListener: SpeakListener?) {
        val engine = tts
        if (engine != null && ready) {
            doSpeak(engine, text, speakListener)
            return
        }
        queue.add(text to speakListener)
        if (initializing) return
        initializing = true
        try {
            tts = TextToSpeech(appContext) { status ->
                initializing = false
                if (status == TextToSpeech.SUCCESS) {
                    val e = tts
                    if (e == null) {
                        drainQueueError()
                        return@TextToSpeech
                    }
                    configureEngine(e)
                    ready = true
                    drainQueue(e)
                } else {
                    Log.e(TAG, "TTS init failed: $status")
                    ready = false
                    drainQueueError()
                }
            }
        } catch (e: Exception) {
            initializing = false
            ready = false
            Log.e(TAG, "TTS init exception: ${e.message}", e)
            drainQueueError()
        }
    }

    private fun configureEngine(engine: TextToSpeech) {
        try {
            val hi = Locale("hi", "IN")
            val result = engine.setLanguage(hi)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.language = Locale.ENGLISH
            }
        } catch (_: Exception) {
            try { engine.language = Locale.getDefault() } catch (_: Exception) {}
        }
        try { engine.setSpeechRate(1.0f) } catch (_: Exception) {}
        try { engine.setPitch(1.02f) } catch (_: Exception) {}
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                speaking = true
                val l = listener
                mainHandler.post { l?.onStart() }
            }
            override fun onDone(utteranceId: String?) {
                speaking = false
                val l = listener
                listener = null
                mainHandler.post { l?.onDone() }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                speaking = false
                val l = listener
                listener = null
                mainHandler.post { l?.onError() }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                speaking = false
                val l = listener
                listener = null
                mainHandler.post { l?.onError() }
            }
        })
    }

    private fun drainQueue(engine: TextToSpeech) {
        // Speak only the latest queued text to keep responses snappy.
        var last: Pair<String, SpeakListener?>? = null
        while (true) {
            val item = queue.poll() ?: break
            // notify skipped ones as done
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
        listener = speakListener
        try {
            val id = UUID.randomUUID().toString()
            val params = Bundle()
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
        } catch (e: Exception) {
            Log.e(TAG, "Speak failed: ${e.message}", e)
            speaking = false
            listener = null
            mainHandler.post { speakListener?.onError() }
        }
    }
}
