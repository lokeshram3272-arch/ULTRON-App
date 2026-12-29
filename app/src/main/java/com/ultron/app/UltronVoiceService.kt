package com.ultron.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Foreground mic service using silent AudioRecord + VAD + Groq Whisper STT.
 * NO SpeechRecognizer, NO RecognizerIntent, NO system mic popup/beep.
 */
class UltronVoiceService : Service() {

    companion object {
        private const val TAG = "UltronVoice"
        private const val CHANNEL_ID = "ultron_voice_channel"
        private const val NOTIF_ID = 1001

        // Existing actions (used by MainActivity / other callers)
        const val ACTION_START = "com.ultron.app.action.START_LISTEN"
        const val ACTION_STOP = "com.ultron.app.action.STOP_LISTEN"
        const val ACTION_COMMAND_RESULT = "com.ultron.app.action.COMMAND_RESULT"
        const val EXTRA_COMMAND = "extra_command"
        const val EXTRA_RESULT = "extra_result"
        const val EXTRA_SPOKEN = "extra_spoken"

        // Actions/extras used by VoiceCallActivity
        const val ACTION_START_LISTEN = "com.ultron.app.action.START_LISTEN" // alias of ACTION_START
        const val ACTION_MUTE = "com.ultron.app.action.MUTE"
        const val ACTION_UNMUTE = "com.ultron.app.action.UNMUTE"
        const val ACTION_END = "com.ultron.app.action.END"
        const val ACTION_STATE = "com.ultron.app.action.STATE"
        const val ACTION_HEARD = "com.ultron.app.action.HEARD"
        const val ACTION_LISTEN_ONCE = "com.ultron.app.action.LISTEN_ONCE"

        const val EXTRA_LISTENING = "extra_listening"
        const val EXTRA_MUTED = "extra_muted"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_HEARD = "extra_heard"
        const val EXTRA_TEXT = "extra_text"

        @Volatile var isRunning: Boolean = false
        @Volatile var isMuted: Boolean = false
        @Volatile var isManuallyStopped: Boolean = false
    }

    private val sampleRate = 16000
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT
    private val silenceMs = 1100L
    private val minSpeechMs = 400L
    private val minVoicedMs = 400L // sustained speech required before sending to Whisper
    private val maxUtteranceMs = 6000L // safe cap: always flush audio
    private val ttsCooldownMs = 450L // ignore mic briefly after TTS ends to avoid echo loop
    private val vadThreshold = 850 // raised: ignore light fan/room noise (background mode)
    private val manualVadThreshold = 350 // lower threshold for explicit mic-tap capture
    private val manualTimeoutMs = 5000L // hard timeout: manual listen never hangs forever
    private val minPcmBytes = 3200 // >= 100ms of 16kHz 16-bit mono PCM

    private var audioThread: Thread? = null
    private var recorder: AudioRecord? = null
    private val shouldListen = AtomicBoolean(false)
    @Volatile private var isBackgroundMode = false
    @Volatile private var resumeBackgroundAfterManual = false

    private lateinit var router: CommandRouter

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        router = CommandRouter(applicationContext)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP, ACTION_END -> {
                isManuallyStopped = true
                isBackgroundMode = false
                resumeBackgroundAfterManual = false
                stopListeningInternal()
                broadcastState(listening = false, status = "Stopped", heard = "")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE -> {
                isMuted = true
                isBackgroundMode = false
                resumeBackgroundAfterManual = false
                pauseListening()
                updateNotification("Muted")
                broadcastState(listening = false, status = "Muted", heard = "")
                return START_STICKY
            }
            ACTION_LISTEN_ONCE -> {
                // Manual mic tap: one active capture with lower threshold + hard timeout, then restore background mode if it was active.
                isManuallyStopped = false
                isMuted = false
                if (isBackgroundMode && shouldListen.get()) {
                    resumeBackgroundAfterManual = true
                }
                isBackgroundMode = false
                startAsForeground("Ultron sun raha hai...")
                startListening(manualOnce = true)
                return START_NOT_STICKY
            }
            ACTION_UNMUTE, ACTION_START, ACTION_START_LISTEN -> {
                // VOICE ON / background listening: silent-gated VAD (higher threshold) to avoid ghost triggers.
                isManuallyStopped = false
                isMuted = false
                isBackgroundMode = true
                resumeBackgroundAfterManual = false
                startAsForeground("Ultron sun raha hai...")
                startListening(manualOnce = false)
                return START_STICKY
            }
            else -> {
                isManuallyStopped = false
                isMuted = false
                isBackgroundMode = true
                resumeBackgroundAfterManual = false
                startAsForeground("Ultron sun raha hai...")
                startListening(manualOnce = false)
                return START_STICKY
            }
        }
    }

    private fun startAsForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
        isRunning = true
    }

    private fun startListening(manualOnce: Boolean = false) {
        // If a manual tap arrives while a background loop is active, stop the old loop first.
        if (manualOnce && shouldListen.get()) {
            pauseListening()
        }
        if (shouldListen.get()) {
            broadcastState(listening = true, status = "Ultron is listening...", heard = "")
            return
        }
        if (isManuallyStopped || isMuted) return

        if (!hasGroqKeyOrNotify()) return

        shouldListen.set(true)
        isRunning = true
        broadcastState(listening = true, status = "Ultron is listening...", heard = "")
        updateNotification(if (manualOnce) "Sun raha hoon... (manual)" else "Sun raha hoon... (silent mode)")

        audioThread = Thread({ audioLoop(manualOnce) }, "ultron-audio-loop").apply { start() }
    }

    /** Uses the exact same key helper as the key dialog and CommandRouter. */
    private fun hasGroqKeyOrNotify(): Boolean {
        if (ApiKeys.getGroqKey(applicationContext).isNotBlank()) return true
        val msg = "Groq API key missing (Whisper STT). Upar ⚙ KEY me gsk_ key paste karo."
        Log.w(TAG, msg)
        updateNotification("Groq API key missing")
        // Never leave isRunning=true with no recorder: that would make the next avatar tap a STOP.
        shouldListen.set(false)
        isRunning = false
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        broadcastHeard(msg)
        broadcastState(listening = false, status = msg, heard = "")
        return false
    }

    private fun pauseListening() {
        shouldListen.set(false)
        releaseRecorder()
        joinAudioThread()
    }

    private fun stopListeningInternal() {
        shouldListen.set(false)
        isMuted = false
        releaseRecorder()
        joinAudioThread()
        isRunning = false
    }

    private fun joinAudioThread() {
        try {
            audioThread?.join(800)
        } catch (_: Exception) {
        } finally {
            audioThread = null
        }
    }

    private fun audioLoop(manualOnce: Boolean = false) {
        val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat)
        if (minBuf == AudioRecord.ERROR || minBuf == AudioRecord.ERROR_BAD_VALUE) {
            Log.e(TAG, "Invalid min buffer size: $minBuf")
            broadcastState(listening = false, status = "AudioRecord init failed", heard = "")
            return
        }
        val bufferSize = maxOf(minBuf, sampleRate) // >= 1 sec buffer
        val localRecorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                sampleRate,
                channelConfig,
                audioFormat,
                bufferSize
            )
        } catch (se: SecurityException) {
            Log.e(TAG, "Mic permission missing: ${se.message}", se)
            broadcastState(listening = false, status = "Mic permission missing", heard = "")
            return
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord create failed: ${e.message}", e)
            broadcastState(listening = false, status = "AudioRecord create failed", heard = "")
            return
        }

        if (localRecorder.state != AudioRecord.STATE_INITIALIZED) {
            Log.e(TAG, "AudioRecord not initialized")
            localRecorder.release()
            broadcastState(listening = false, status = "AudioRecord not initialized", heard = "")
            return
        }

        recorder = localRecorder
        val shorts = ShortArray(bufferSize / 2)
        val speechBuffer = ByteArrayOutputStream()

        try {
            localRecorder.startRecording()
            Log.i(TAG, "AudioRecord started (manualOnce=$manualOnce, vad=${if (manualOnce) manualVadThreshold else vadThreshold})")
            broadcastState(listening = true, status = if (manualOnce) "Listening (tap)..." else "Listening...", heard = "")

            if (manualOnce) {
                captureManualOnce(localRecorder, shorts, speechBuffer)
            } else {
                captureBackgroundLoop(localRecorder, shorts, speechBuffer)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio loop error: ${e.message}", e)
            broadcastState(listening = false, status = "Audio loop error: ${e.message}", heard = "")
        } finally {
            try { localRecorder.stop() } catch (_: Exception) {}
            try { localRecorder.release() } catch (_: Exception) {}
            if (recorder === localRecorder) recorder = null
            if (manualOnce) {
                shouldListen.set(false)
                val shouldResumeBg = resumeBackgroundAfterManual && !isManuallyStopped && !isMuted
                resumeBackgroundAfterManual = false
                if (shouldResumeBg) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        if (!isManuallyStopped && !isMuted) {
                            isBackgroundMode = true
                            startAsForeground("Ultron sun raha hai...")
                            startListening(manualOnce = false)
                        }
                    }
                } else {
                    isRunning = false
                    broadcastState(listening = false, status = "Tap avatar to listen", heard = "")
                    try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
                }
                // Keep service alive (idle) so async TTS/reply callbacks are not killed by onDestroy race.
            }
            Log.i(TAG, "AudioRecord stopped/released (manualOnce=$manualOnce)")
        }
    }

    /**
     * Manual mic/avatar tap: record 16kHz mono PCM for up to 5s, stopping early only after
     * clear silence follows real speech. Never gate on a strict RMS threshold or drop audio —
     * if any PCM was captured, ALWAYS send it to Groq Whisper.
     */
    private fun captureManualOnce(
        localRecorder: AudioRecord,
        shorts: ShortArray,
        speechBuffer: ByteArrayOutputStream
    ) {
        val startMs = System.currentTimeMillis()
        var lastVoiceMs = startMs
        var heardAnyVoice = false
        var hearingBroadcast = false

        while (shouldListen.get() && !isManuallyStopped && !isMuted) {
            if (System.currentTimeMillis() - startMs >= manualTimeoutMs) break
            val read = localRecorder.read(shorts, 0, shorts.size)
            if (read < 0) {
                Log.e(TAG, "AudioRecord.read error: $read")
                broadcastHeard("Mic read error ($read)")
                break
            }
            if (read == 0) {
                Thread.sleep(10)
                continue
            }
            val frameMs = ((read * 1000L) / sampleRate).coerceAtLeast(10L)
            appendPcm16Le(speechBuffer, shorts, read)
            val now = System.currentTimeMillis()
            val level = rms(shorts, read)
            if (level >= manualVadThreshold) {
                lastVoiceMs = now
                heardAnyVoice = true
                if (!hearingBroadcast) {
                    hearingBroadcast = true
                    broadcastState(listening = true, status = "Hearing...", heard = "")
                }
            }
            // Clear silence AFTER speech lets us finish early; otherwise record the full 5s.
            if (heardAnyVoice && now - lastVoiceMs >= silenceMs) break
        }

        val pcm = speechBuffer.toByteArray()
        Log.i(TAG, "Manual capture done: ${pcm.size} bytes, voiced=$heardAnyVoice")
        if (!isManuallyStopped && !isMuted && pcm.isNotEmpty() && pcm.size % 2 == 0) {
            handleUtterance(pcm, forceSend = true)
        } else if (pcm.isEmpty()) {
            broadcastHeard("Mic se audio nahi mila. Phir se tap karke bolo na.")
        }
    }

    /** Background VOICE ON loop: silent-gated VAD to avoid ghost triggers / TTS echo. */
    private fun captureBackgroundLoop(
        localRecorder: AudioRecord,
        shorts: ShortArray,
        speechBuffer: ByteArrayOutputStream
    ) {
        var speaking = false
        var speechStartMs = 0L
        var lastVoiceMs = 0L
        var voicedMs = 0L
        var lastTtsSpeakingMs = 0L

        while (shouldListen.get() && !isManuallyStopped && !isMuted) {
            val now = System.currentTimeMillis()
            // Don't let TTS output feed back into the mic and trigger a self-reply loop.
            if (UltronTts.isSpeaking()) {
                lastTtsSpeakingMs = now
                if (speaking || speechBuffer.size() > 0) {
                    speechBuffer.reset()
                    speaking = false
                    voicedMs = 0L
                }
                Thread.sleep(40)
                continue
            }
            if (lastTtsSpeakingMs != 0L && now - lastTtsSpeakingMs < ttsCooldownMs) {
                Thread.sleep(30)
                continue
            }

            val read = localRecorder.read(shorts, 0, shorts.size)
            if (read < 0) {
                Log.e(TAG, "AudioRecord.read error: $read")
                broadcastHeard("Mic read error ($read)")
                break
            }
            if (read == 0) {
                Thread.sleep(10)
                continue
            }

            val level = rms(shorts, read)
            val nowFrame = System.currentTimeMillis()
            val frameMs = ((read * 1000L) / sampleRate).coerceAtLeast(10L)

            if (!speaking) {
                if (level >= vadThreshold) {
                    speaking = true
                    speechStartMs = nowFrame
                    lastVoiceMs = nowFrame
                    voicedMs = frameMs
                    speechBuffer.reset()
                    appendPcm16Le(speechBuffer, shorts, read)
                    Log.d(TAG, "VAD speech start rms=$level threshold=$vadThreshold")
                    broadcastState(listening = true, status = "Hearing...", heard = "")
                }
            } else {
                appendPcm16Le(speechBuffer, shorts, read)
                if (level >= vadThreshold) {
                    lastVoiceMs = nowFrame
                    voicedMs += frameMs
                }
                val silenceElapsed = nowFrame - lastVoiceMs
                val speechElapsed = nowFrame - speechStartMs
                val reachedSilence = silenceElapsed >= silenceMs
                val reachedMax = speechElapsed >= maxUtteranceMs

                if (reachedSilence || reachedMax) {
                    val pcm = speechBuffer.toByteArray()
                    val voiced = voicedMs
                    speechBuffer.reset()
                    speaking = false
                    voicedMs = 0L
                    Log.i(TAG, "Utterance ready: ${speechElapsed}ms voiced=${voiced}ms ${pcm.size} bytes silence=$reachedSilence max=$reachedMax")
                    if (speechElapsed >= minSpeechMs && voiced >= minVoicedMs && pcm.size >= minPcmBytes) {
                        handleUtterance(pcm)
                    } else {
                        val msg = "Audio chhota/noise tha (voiced=${voiced}ms). Phir se clearly bolo na."
                        Log.d(TAG, msg)
                        broadcastHeard(msg)
                        broadcastState(listening = shouldListen.get(), status = "Listening...", heard = "")
                    }
                }
            }
        }
    }

    private fun handleUtterance(pcm: ByteArray, forceSend: Boolean = false) {
        if (isManuallyStopped || isMuted) return
        if (!hasGroqKeyOrNotify()) return
        if (pcm.isEmpty() || pcm.size % 2 != 0 || (!forceSend && pcm.size < minPcmBytes)) {
            val msg = "Audio chunk invalid/too short (${pcm.size} bytes); phir se bolo na."
            Log.w(TAG, msg)
            broadcastHeard(msg)
            broadcastState(listening = shouldListen.get(), status = "Listening...", heard = "")
            return
        }

        var wavFile: File? = null
        try {
            broadcastState(listening = true, status = "Transcribing...", heard = "")
            updateNotification("Transcribing...")

            wavFile = File.createTempFile("ultron_", ".wav", cacheDir)
            writeWav(pcm, sampleRate, wavFile)
            if (!validateWavFile(wavFile, pcm.size)) {
                val msg = "WAV header invalid; audio discard hua, phir se bolo na."
                Log.e(TAG, msg)
                broadcastHeard(msg)
                broadcastState(listening = shouldListen.get(), status = msg, heard = "")
                return
            }

            val text = transcribeWithGroq(wavFile, ApiKeys.getGroqKey(applicationContext))
            if (text.isNullOrBlank()) {
                val msg = "Whisper: empty transcript (audio silent ya unclear tha)."
                Log.w(TAG, msg)
                broadcastHeard(msg)
                broadcastState(listening = shouldListen.get(), status = msg, heard = "")
                updateNotification("Sun raha hoon...")
                return
            }
            if (isLikelyNoiseTranscript(text)) {
                Log.i(TAG, "Ignored Whisper noise/hallucination: '$text'")
                broadcastState(listening = shouldListen.get(), status = "Listening...", heard = "")
                updateNotification("Sun raha hoon...")
                return
            }

            Log.i(TAG, "Heard: $text")
            broadcastHeard("Heard: $text")
            handleCommand(text)
        } catch (e: Exception) {
            val msg = "Whisper error: ${e.message}"
            Log.e(TAG, msg, e)
            broadcastHeard(msg)
            broadcastState(listening = shouldListen.get(), status = msg, heard = "")
            updateNotification("Whisper error")
        } finally {
            try { wavFile?.delete() } catch (_: Exception) {}
        }
    }

    private fun transcribeWithGroq(wavFile: File, apiKey: String): String? {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", wavFile.name, wavFile.asRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("response_format", "json")
            .build()

        val req = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .addHeader("Authorization", "Bearer $apiKey")
            .post(body)
            .build()

        http.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val detail = raw.take(160).replace(Regex("\\s+"), " ").trim()
                val suffix = if (detail.isNotEmpty()) ": $detail" else ""
                Log.e(TAG, "Groq STT failed ${res.code}: $detail")
                throw RuntimeException("Groq Whisper HTTP ${res.code}$suffix")
            }
            val text = try {
                JSONObject(raw).optString("text", "").trim()
            } catch (e: Exception) {
                throw RuntimeException("Groq Whisper parse error: ${e.message}")
            }
            return text.ifBlank { null }
        }
    }

    private fun isWakeToggleTranscript(text: String): Boolean {
        val c = " ${text.trim().lowercase(Locale.ROOT)} "
        return listOf(
            "wake word on", "wake word off", "wake word enable", "wake word disable",
            "sirf ultron par suno", "normal mode", "वेक वर्ड ऑन", "वेक वर्ड ऑफ",
            "सिर्फ अल्ट्रॉन पर सुनो", "सामान्य मोड"
        ).any { c.contains(it) }
    }

    /** Returns null when the wake-word gate is ON but no wake phrase is present. */
    private fun stripWakePhrase(text: String): String? {
        val c = text.trim()
        val hasWake = Regex("(?i)(?:hey\\s+)?ultron|हे\\s*अल्ट्रॉन|अल्ट्रॉन|अल्ट्रान").containsMatchIn(c)
        if (!hasWake) return null
        if (isWakeToggleTranscript(c)) return c
        val cleaned = c.replace(Regex("(?i)\\b(?:hey\\s+)?ultron\\b"), " ")
            .replace(Regex("(?:हे\\s*)?(?:अल्ट्रॉन|अल्ट्रान)"), " ")
            .replace(Regex("\\s*[,:.!]+\\s*"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.ifBlank { c }
    }

    private fun handleCommand(command: String) {
        if (isManuallyStopped) return
        val heard = command.trim()
        val wakeEnabled = Prefs.isWakeWordEnabled(applicationContext)
        val forwarded = if (wakeEnabled && !isWakeToggleTranscript(heard)) {
            val stripped = stripWakePhrase(heard)
            if (stripped == null) {
                Log.i(TAG, "Wake word filter: ignored '$heard'")
                broadcastState(listening = shouldListen.get() && !isMuted, status = "Waiting for 'Ultron'...", heard = "")
                return
            }
            stripped
        } else heard
        Log.i(TAG, "Command: $forwarded")
        updateNotification("Command: ${forwarded.take(60)}")
        broadcastState(listening = true, status = "Processing...", heard = heard)

        // Smart hybrid brain (action or friendly chat). Async for chat replies.
        router.handleUserMessage(forwarded) { result ->
            val finalText = result.text.ifBlank { "Main yahin hoon, batao na." }
            Log.i(TAG, "Result: $finalText")
            updateNotification(finalText.take(100))

            // Speak reply out loud (works even if UI not visible)
            if (result.speak && !isManuallyStopped) {
                broadcastState(listening = shouldListen.get() && !isMuted, status = "Speaking...", heard = heard)
                UltronTts.speak(applicationContext, finalText) {
                    if (!isManuallyStopped && shouldListen.get() && !isMuted) {
                        broadcastState(listening = true, status = "Listening...", heard = "")
                        updateNotification("Sun raha hoon...")
                    } else {
                        broadcastState(listening = shouldListen.get() && !isMuted, status = if (isMuted) "Muted" else "Stopped", heard = "")
                    }
                }
            } else {
                broadcastState(listening = shouldListen.get() && !isMuted, status = finalText.take(80), heard = heard)
            }

            // Broadcast result to UI (MainActivity can listen). Mark as spoken so UI won't double-speak.
            val b = Intent(ACTION_COMMAND_RESULT).apply {
                setPackage(packageName)
                putExtra(EXTRA_COMMAND, forwarded)
                putExtra(EXTRA_RESULT, finalText)
                putExtra(EXTRA_SPOKEN, result.speak)
            }
            sendBroadcast(b)
        }
    }

    private fun appendPcm16Le(out: ByteArrayOutputStream, shorts: ShortArray, count: Int) {
        for (i in 0 until count) {
            val v = shorts[i].toInt()
            out.write(v and 0xff)
            out.write((v shr 8) and 0xff)
        }
    }

    private fun rms(buffer: ShortArray, read: Int): Int {
        if (read <= 0) return 0
        var sum = 0.0
        for (i in 0 until read) {
            val s = buffer[i].toDouble()
            sum += s * s
        }
        return sqrt(sum / read).toInt()
    }

    private fun writeWav(pcm: ByteArray, sampleRate: Int, file: File) {
        val channels = 1
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcm.size
        val totalSize = 36 + dataSize
        FileOutputStream(file).use { out ->
            fun writeIntLE(v: Int) {
                out.write(byteArrayOf(
                    (v and 0xff).toByte(),
                    ((v shr 8) and 0xff).toByte(),
                    ((v shr 16) and 0xff).toByte(),
                    ((v shr 24) and 0xff).toByte()
                ))
            }
            fun writeShortLE(v: Int) {
                out.write(byteArrayOf(
                    (v and 0xff).toByte(),
                    ((v shr 8) and 0xff).toByte()
                ))
            }
            out.write("RIFF".toByteArray())
            writeIntLE(totalSize)
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            writeIntLE(16)
            writeShortLE(1)
            writeShortLE(channels)
            writeIntLE(sampleRate)
            writeIntLE(byteRate)
            writeShortLE(blockAlign)
            writeShortLE(bitsPerSample)
            out.write("data".toByteArray())
            writeIntLE(dataSize)
            out.write(pcm)
        }
    }

    private fun releaseRecorder() {
        val r = recorder
        recorder = null
        if (r != null) {
            try { r.stop() } catch (_: Exception) {}
            try { r.release() } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        isManuallyStopped = true
        stopListeningInternal()
        broadcastState(listening = false, status = "Stopped", heard = "")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun broadcastState(listening: Boolean, status: String, heard: String) {
        val i = Intent(ACTION_STATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_LISTENING, listening)
            putExtra(EXTRA_MUTED, isMuted)
            putExtra(EXTRA_STATUS, status)
            putExtra(EXTRA_HEARD, heard)
        }
        sendBroadcast(i)
    }

    /** Pushes "Heard: ..." or exact STT errors straight into the chat log. */
    private fun broadcastHeard(text: String) {
        val i = Intent(ACTION_HEARD).apply {
            setPackage(packageName)
            putExtra(EXTRA_TEXT, text)
        }
        sendBroadcast(i)
    }

    /** Verifies RIFF/WAVE header, 16kHz mono 16-bit PCM, and exact data length before upload. */
    private fun isLikelyNoiseTranscript(text: String): Boolean {
        val clean = text.trim().trim('.', '!', '?', ',', '"', '\'', '…', '。')
        if (clean.isEmpty()) return true
        val lower = clean.lowercase().replace(Regex("\\s+"), " ")
        val hallucinations = setOf(
            "you", "you.", "thank you", "thank you.", "thanks", "thanks.", "thanks for watching",
            "thanks for watching.", "thank you for watching", "thank you for watching.",
            "hmm", "uh", "um", "ah", "huh", "kia", "kya",
            "subtitles", "subtitle", "subtitles by", "music", "[music]", "(music)",
            "silence", "background noise"
        )
        if (lower in hallucinations) return true
        // punctuation-only / no letters or digits
        if (!clean.any { it.isLetterOrDigit() }) return true
        return false
    }

    private fun validateWavFile(file: File, expectedPcmBytes: Int): Boolean {
        if (expectedPcmBytes <= 0 || expectedPcmBytes % 2 != 0) return false
        if (file.length() != 44L + expectedPcmBytes) return false
        return try {
            val h = ByteArray(44)
            FileInputStream(file).use { it.read(h) }
            fun tag(off: Int) = String(h, off, 4, Charsets.US_ASCII)
            fun u16(off: Int) = (h[off].toInt() and 0xff) or ((h[off + 1].toInt() and 0xff) shl 8)
            fun u32(off: Int) = (h[off].toInt() and 0xff) or ((h[off + 1].toInt() and 0xff) shl 8) or
                ((h[off + 2].toInt() and 0xff) shl 16) or ((h[off + 3].toInt() and 0xff) shl 24)
            tag(0) == "RIFF" && tag(8) == "WAVE" && tag(12) == "fmt " && tag(36) == "data" &&
                u16(20) == 1 && u16(22) == 1 && u32(24) == sampleRate &&
                u16(34) == 16 && u32(4) == 36 + expectedPcmBytes && u32(40) == expectedPcmBytes
        } catch (e: Exception) {
            Log.e(TAG, "WAV validation failed: ${e.message}")
            false
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Ultron Voice",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ultron continuous voice listening (silent AudioRecord)"
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Ultron Voice")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_ultron)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text))
    }
}
