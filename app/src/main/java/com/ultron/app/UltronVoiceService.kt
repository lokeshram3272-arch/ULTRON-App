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
import java.io.FileOutputStream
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

        const val EXTRA_LISTENING = "extra_listening"
        const val EXTRA_MUTED = "extra_muted"
        const val EXTRA_STATUS = "extra_status"
        const val EXTRA_HEARD = "extra_heard"

        @Volatile var isRunning: Boolean = false
        @Volatile var isMuted: Boolean = false
        @Volatile var isManuallyStopped: Boolean = false
    }

    private val sampleRate = 16000
    private val channelConfig = AudioFormat.CHANNEL_IN_MONO
    private val audioFormat = AudioFormat.ENCODING_PCM_16BIT
    private val silenceMs = 1200L
    private val minSpeechMs = 350L
    private val maxUtteranceMs = 15000L
    private val vadThreshold = 1400 // RMS threshold; tune if needed

    private var audioThread: Thread? = null
    private var recorder: AudioRecord? = null
    private val shouldListen = AtomicBoolean(false)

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
                stopListeningInternal()
                broadcastState(listening = false, status = "Stopped", heard = "")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_MUTE -> {
                isMuted = true
                pauseListening()
                updateNotification("Muted")
                broadcastState(listening = false, status = "Muted", heard = "")
                return START_STICKY
            }
            ACTION_UNMUTE, ACTION_START, ACTION_START_LISTEN -> {
                isManuallyStopped = false
                isMuted = false
                startAsForeground("Ultron sun raha hai...")
                startListening()
                return START_STICKY
            }
            else -> {
                isManuallyStopped = false
                isMuted = false
                startAsForeground("Ultron sun raha hai...")
                startListening()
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

    private fun startListening() {
        if (shouldListen.get()) {
            broadcastState(listening = true, status = "Ultron is listening...", heard = "")
            return
        }
        if (isManuallyStopped || isMuted) return

        val key = Prefs.getGroqApiKey(applicationContext)
        if (key.isBlank()) {
            val msg = "Groq API key missing. Prefs me Groq API key set karo (Whisper STT ke liye)."
            Log.w(TAG, msg)
            updateNotification("Groq API key missing")
            broadcastState(listening = false, status = msg, heard = "")
            // Keep service alive but don't start recorder; user can set key then restart.
            isRunning = true
            return
        }

        shouldListen.set(true)
        isRunning = true
        broadcastState(listening = true, status = "Ultron is listening...", heard = "")
        updateNotification("Sun raha hoon... (silent mode)")

        audioThread = Thread({ audioLoop() }, "ultron-audio-loop").apply { start() }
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

    private fun audioLoop() {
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
        var speaking = false
        var speechStartMs = 0L
        var lastVoiceMs = 0L

        try {
            localRecorder.startRecording()
            Log.i(TAG, "AudioRecord started (silent, no SpeechRecognizer)")
            broadcastState(listening = true, status = "Listening...", heard = "")

            while (shouldListen.get() && !isManuallyStopped && !isMuted) {
                val read = localRecorder.read(shorts, 0, shorts.size)
                if (read <= 0) continue

                val level = rms(shorts, read)
                val now = System.currentTimeMillis()

                if (!speaking) {
                    if (level >= vadThreshold) {
                        speaking = true
                        speechStartMs = now
                        lastVoiceMs = now
                        speechBuffer.reset()
                        appendPcm16Le(speechBuffer, shorts, read)
                        broadcastState(listening = true, status = "Hearing...", heard = "")
                    }
                } else {
                    appendPcm16Le(speechBuffer, shorts, read)
                    if (level >= vadThreshold) {
                        lastVoiceMs = now
                    }
                    val silenceElapsed = now - lastVoiceMs
                    val speechElapsed = now - speechStartMs
                    val reachedSilence = silenceElapsed >= silenceMs
                    val reachedMax = speechElapsed >= maxUtteranceMs

                    if (reachedSilence || reachedMax) {
                        val utteranceMs = speechElapsed
                        val pcm = speechBuffer.toByteArray()
                        speechBuffer.reset()
                        speaking = false

                        if (utteranceMs >= minSpeechMs && pcm.size > 3200) {
                            handleUtterance(pcm)
                        } else {
                            broadcastState(listening = shouldListen.get(), status = "Listening...", heard = "")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Audio loop error: ${e.message}", e)
            broadcastState(listening = false, status = "Audio loop error: ${e.message}", heard = "")
        } finally {
            try { localRecorder.stop() } catch (_: Exception) {}
            try { localRecorder.release() } catch (_: Exception) {}
            if (recorder === localRecorder) recorder = null
            Log.i(TAG, "AudioRecord stopped/released")
        }
    }

    private fun handleUtterance(pcm: ByteArray) {
        if (isManuallyStopped || isMuted) return
        val key = Prefs.getGroqApiKey(applicationContext)
        if (key.isBlank()) {
            val msg = "Groq API key missing. Prefs me Groq API key set karo (Whisper STT ke liye)."
            Log.w(TAG, msg)
            updateNotification("Groq API key missing")
            broadcastState(listening = false, status = msg, heard = "")
            return
        }

        var wavFile: File? = null
        try {
            broadcastState(listening = true, status = "Transcribing...", heard = "")
            updateNotification("Transcribing...")

            wavFile = File.createTempFile("ultron_", ".wav", cacheDir)
            writeWav(pcm, sampleRate, wavFile)

            val text = transcribeWithGroq(wavFile, key)
            if (text.isNullOrBlank()) {
                broadcastState(listening = shouldListen.get(), status = "Listening...", heard = "")
                updateNotification("Sun raha hoon...")
                return
            }

            Log.i(TAG, "Heard: $text")
            handleCommand(text)
        } catch (e: Exception) {
            Log.e(TAG, "STT/command error: ${e.message}", e)
            broadcastState(listening = shouldListen.get(), status = "STT error: ${e.message}", heard = "")
            updateNotification("STT error")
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
                Log.e(TAG, "Groq STT failed ${res.code}: ${raw.take(300)}")
                throw RuntimeException("Groq STT ${res.code}")
            }
            return try {
                val text = JSONObject(raw).optString("text", "").trim()
                text.ifBlank { null }
            } catch (e: Exception) {
                Log.e(TAG, "Groq parse error: ${e.message} raw=${raw.take(200)}")
                null
            }
        }
    }

    private fun handleCommand(command: String) {
        if (isManuallyStopped) return
        Log.i(TAG, "Command: $command")
        updateNotification("Command: ${command.take(60)}")
        broadcastState(listening = true, status = "Processing...", heard = command)

        // Smart hybrid brain (action or friendly chat). Async for chat replies.
        router.handleUserMessage(command) { result ->
            val finalText = result.text.ifBlank { "Main yahin hoon, batao na." }
            Log.i(TAG, "Result: $finalText")
            updateNotification(finalText.take(100))

            // Speak reply out loud (works even if UI not visible)
            if (result.speak && !isManuallyStopped) {
                broadcastState(listening = shouldListen.get() && !isMuted, status = "Speaking...", heard = command)
                UltronTts.speak(applicationContext, finalText) {
                    if (!isManuallyStopped && shouldListen.get() && !isMuted) {
                        broadcastState(listening = true, status = "Listening...", heard = "")
                        updateNotification("Sun raha hoon...")
                    } else {
                        broadcastState(listening = shouldListen.get() && !isMuted, status = if (isMuted) "Muted" else "Stopped", heard = "")
                    }
                }
            } else {
                broadcastState(listening = shouldListen.get() && !isMuted, status = finalText.take(80), heard = command)
            }

            // Broadcast result to UI (MainActivity can listen). Mark as spoken so UI won't double-speak.
            val b = Intent(ACTION_COMMAND_RESULT).apply {
                setPackage(packageName)
                putExtra(EXTRA_COMMAND, command)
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
