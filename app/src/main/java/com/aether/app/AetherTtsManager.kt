package com.aether.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Dual-engine speech synthesizer:
 * 1) ElevenLabs streaming/audio REST API (`eleven_flash_v2_5`) when API key + Voice ID are configured.
 * 2) Automatic fallback to Android TextToSpeech if ElevenLabs is unconfigured or fails.
 */
class AetherTtsManager(context: Context) {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private var androidTts: TextToSpeech? = null
    private var isAndroidTtsReady = false
    private var pendingFallbackText: String? = null
    private var pendingFallbackOnStart: (() -> Unit)? = null
    private var pendingFallbackOnDone: (() -> Unit)? = null

    private var mediaPlayer: MediaPlayer? = null
    private var activeElevenCall: Call? = null
    private var speakGeneration = 0L
    private var isReleased = false

    init {
        androidTts = TextToSpeech(appContext) { status ->
            if (isReleased) return@TextToSpeech
            if (status == TextToSpeech.SUCCESS) {
                val tts = androidTts ?: return@TextToSpeech
                val indiaResult = tts.setLanguage(Locale("en", "IN"))
                if (indiaResult == TextToSpeech.LANG_MISSING_DATA ||
                    indiaResult == TextToSpeech.LANG_NOT_SUPPORTED
                ) {
                    tts.setLanguage(Locale.US)
                }
                tts.setSpeechRate(1.03f)
                tts.setPitch(0.98f)
                isAndroidTtsReady = true

                val queuedText = pendingFallbackText
                if (queuedText != null) {
                    val onStart = pendingFallbackOnStart
                    val onDone = pendingFallbackOnDone
                    pendingFallbackText = null
                    pendingFallbackOnStart = null
                    pendingFallbackOnDone = null
                    speakWithAndroidTts(queuedText, speakGeneration, onStart, onDone)
                }
            }
        }
    }

    fun speak(
        text: String,
        elevenLabsApiKey: String,
        voiceId: String,
        onStart: () -> Unit = {},
        onFinished: () -> Unit = {}
    ) {
        if (isReleased) return
        val spokenText = cleanForSpeech(text)
        if (spokenText.isBlank()) {
            postToMain { onFinished() }
            return
        }

        stop()
        val generation = ++speakGeneration

        val cleanKey = elevenLabsApiKey.trim()
        val cleanVoice = voiceId.trim()
        if (cleanKey.isBlank() || cleanVoice.isBlank()) {
            speakWithAndroidTts(spokenText, generation, onStart, onFinished)
            return
        }

        val payload = JSONObject().apply {
            put("text", spokenText)
            put("model_id", ELEVENLABS_MODEL)
            put("voice_settings", JSONObject().apply {
                put("stability", 0.5)
                put("similarity_boost", 0.75)
            })
        }

        val url = "https://api.elevenlabs.io/v1/text-to-speech/${Uri.encode(cleanVoice)}"
        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .addHeader("xi-api-key", cleanKey)
            .addHeader("Accept", "audio/mpeg")
            .addHeader("Content-Type", "application/json")
            .build()

        val call = httpClient.newCall(request)
        activeElevenCall = call

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (call.isCanceled() || isReleased || generation != speakGeneration) return
                postToMain {
                    speakWithAndroidTts(spokenText, generation, onStart, onFinished)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (call.isCanceled() || isReleased || generation != speakGeneration) {
                    response.close()
                    return
                }
                response.use { res ->
                    val audioBytes = if (res.isSuccessful) res.body?.bytes() else null
                    if (audioBytes == null || audioBytes.isEmpty()) {
                        postToMain {
                            speakWithAndroidTts(spokenText, generation, onStart, onFinished)
                        }
                        return
                    }
                    try {
                        val outFile = File(appContext.cacheDir, "aether_tts_reply.mp3")
                        outFile.writeBytes(audioBytes)
                        postToMain {
                            playElevenLabsFile(outFile, spokenText, generation, onStart, onFinished)
                        }
                    } catch (_: Exception) {
                        postToMain {
                            speakWithAndroidTts(spokenText, generation, onStart, onFinished)
                        }
                    }
                }
            }
        })
    }

    private fun playElevenLabsFile(
        audioFile: File,
        fallbackText: String,
        generation: Long,
        onStart: () -> Unit,
        onFinished: () -> Unit
    ) {
        if (isReleased || generation != speakGeneration) return
        try {
            releaseMediaPlayer()
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(audioFile.absolutePath)
                setOnPreparedListener { mp ->
                    if (isReleased || generation != speakGeneration) {
                        releaseMediaPlayer()
                        return@setOnPreparedListener
                    }
                    onStart()
                    mp.start()
                }
                setOnCompletionListener {
                    releaseMediaPlayer()
                    if (generation == speakGeneration) {
                        onFinished()
                    }
                }
                setOnErrorListener { _, _, _ ->
                    releaseMediaPlayer()
                    if (generation == speakGeneration) {
                        speakWithAndroidTts(fallbackText, generation, onStart, onFinished)
                    }
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
        } catch (_: Exception) {
            releaseMediaPlayer()
            speakWithAndroidTts(fallbackText, generation, onStart, onFinished)
        }
    }

    private fun speakWithAndroidTts(
        spokenText: String,
        generation: Long,
        onStart: (() -> Unit)?,
        onFinished: (() -> Unit)?
    ) {
        if (isReleased || generation != speakGeneration) return
        val tts = androidTts
        if (tts == null || !isAndroidTtsReady) {
            pendingFallbackText = spokenText
            pendingFallbackOnStart = onStart
            pendingFallbackOnDone = onFinished
            if (tts == null) {
                onFinished?.invoke()
            }
            return
        }

        val utteranceId = "aether_utt_$generation"
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                if (generation == speakGeneration && !isReleased) {
                    postToMain { onStart?.invoke() }
                }
            }

            override fun onDone(id: String?) {
                if (generation == speakGeneration && !isReleased) {
                    postToMain { onFinished?.invoke() }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) {
                if (generation == speakGeneration && !isReleased) {
                    postToMain { onFinished?.invoke() }
                }
            }

            override fun onError(id: String?, errorCode: Int) {
                if (generation == speakGeneration && !isReleased) {
                    postToMain { onFinished?.invoke() }
                }
            }
        })

        val res = tts.speak(spokenText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (res == TextToSpeech.ERROR) {
            postToMain { onFinished?.invoke() }
        }
    }

    fun stop() {
        speakGeneration++
        activeElevenCall?.cancel()
        activeElevenCall = null
        pendingFallbackText = null
        pendingFallbackOnStart = null
        pendingFallbackOnDone = null
        releaseMediaPlayer()
        try {
            androidTts?.stop()
        } catch (_: Exception) {
        }
    }

    fun release() {
        isReleased = true
        stop()
        try {
            androidTts?.shutdown()
        } catch (_: Exception) {
        }
        androidTts = null
    }

    private fun releaseMediaPlayer() {
        val player = mediaPlayer ?: return
        mediaPlayer = null
        try {
            if (player.isPlaying) {
                player.stop()
            }
        } catch (_: Exception) {
        }
        try {
            player.release()
        } catch (_: Exception) {
        }
    }

    private fun cleanForSpeech(raw: String): String {
        return raw
            .replace(Regex("```[\\s\\S]*?```"), " code snippet ")
            .replace(Regex("[*_`#>]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(MAX_TTS_CHARS)
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val ELEVENLABS_MODEL = "eleven_flash_v2_5"
        const val MAX_TTS_CHARS = 700
    }
}
