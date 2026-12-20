package com.ultron.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale

/**
 * Single shared TTS instance for the app and the background service.
 * Prefers the best available en-IN / hi-IN device voice and applies the
 * saved Male/Female preference. Rate and pitch are kept natural.
 */
object UltronTts : TextToSpeech.OnInitListener {

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ready = false

    @Volatile
    private var femaleVoice = false

    private val mainHandler = Handler(Looper.getMainLooper())

    fun init(context: Context) {
        femaleVoice = Prefs.isFemaleVoice(context)
        if (tts == null) {
            tts = TextToSpeech(context.applicationContext, this)
        } else {
            applyVoice()
        }
    }

    fun setFemaleVoice(context: Context, female: Boolean) {
        femaleVoice = female
        Prefs.setFemaleVoice(context, female)
        applyVoice()
    }

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            ready = false
            return
        }
        ready = true
        val engine = tts
        if (engine == null) {
            ready = false
            return
        }
        try {
            engine.setLanguage(Locale("en", "IN"))
        } catch (_: Exception) {
            try {
                engine.setLanguage(Locale.ENGLISH)
            } catch (_: Exception) {
            }
        }
        applyVoice()
    }

    fun speak(text: String) {
        val message = text.trim().take(500)
        if (message.isEmpty()) return
        val engine = tts
        if (engine == null || !ready) return
        mainHandler.post {
            try {
                engine.speak(
                    message,
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "ultron-" + System.currentTimeMillis()
                )
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        val engine = tts ?: return
        mainHandler.post {
            try {
                engine.stop()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Android's Voice API has no gender field. Most engines encode it in the
     * voice name, so use a conservative name-based hint and fall back safely.
     */
    private fun looksFemale(voice: Voice): Boolean {
        val name = voice.name.lowercase(Locale.getDefault())
        val femaleHints = listOf("female", "woman", "zira", "samantha", "victoria", "serena", "moira", "karen", "susan")
        val maleHints = listOf("male", "man", "david", "daniel", "mark", "google uk english male")
        return when {
            femaleHints.any { name.contains(it) } -> true
            maleHints.any { name.contains(it) } -> false
            else -> false
        }
    }

    private fun applyVoice() {
        val engine = tts
        if (engine == null || !ready) return
        mainHandler.post {
            try {
                engine.setPitch(1.0f)
                engine.setSpeechRate(0.98f)

                val voices: Set<Voice> = engine.voices ?: emptySet()
                val supported = voices.filter { voice ->
                    val lang = voice.locale?.language?.lowercase(Locale.getDefault()).orEmpty()
                    lang == "en" || lang == "hi" || lang == "mr"
                }
                if (supported.isEmpty()) return@post

                // QUALITY_HIGH also covers QUALITY_VERY_HIGH where exposed.
                val highQuality = supported.filter { it.quality >= Voice.QUALITY_HIGH }
                val pool = highQuality.ifEmpty { supported }
                val preferred = pool.filter { looksFemale(it) == femaleVoice }
                val chosen = preferred.firstOrNull()
                    ?: pool.sortedByDescending { it.quality }.firstOrNull()
                if (chosen != null) {
                    engine.setVoice(chosen)
                }
            } catch (_: Exception) {
            }
        }
    }
}
