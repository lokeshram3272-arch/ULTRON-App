package com.aether.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Lightweight asynchronous Gemini REST client powered by OkHttp.
 * Reads user-configured API keys via SharedPreferences and dispatches callbacks on main thread.
 */
object GeminiClient {

    private const val MODEL_NAME = "gemini-3.5-flash-lite"
    private const val BASE_URL =
        "https://generativelanguage.googleapis.com/v1beta/models/$MODEL_NAME:generateContent"

    private const val BASE_SYSTEM_INSTRUCTION = """
You are Ultron, a sleek, intelligent, cybernetic AI assistant.
Match the user's language naturally (Hinglish, Hindi, or English).
Keep spoken-friendly replies concise, confident, and helpful.
Never invent live news, weather, or facts you don't know; state clearly when unsure.
"""

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val workerExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Sends a voice/audio turn (WAV base64) and asks Gemini to STRICTLY gate on wake words.
     * Returns: "IGNORE" (no wake word / ambient), "WAKE_ONLY" (wake word only), or
     * "TRANSCRIPT: ...\nREPLY: ..." for a real command.
     */
    fun sendAudioMessage(
        context: Context,
        apiKey: String,
        history: List<ConversationTurn>,
        audioBase64: String,
        mimeType: String = "audio/wav",
        instruction: String = "",
        visionModeActive: Boolean = false,
        pilotModeActive: Boolean = false,
        onCallCreated: (Call) -> Unit = {},
        onSuccess: (String) -> Unit,
        onError: (message: String, isMissingKey: Boolean) -> Unit
    ) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isBlank()) {
            postToMain { onError("Gemini API key abhi set nahi hai.\nTop-right Settings icon par tap karke apni API key save karo.", true) }
            return
        }
        if (!isNetworkAvailable(context)) {
            postToMain { onError("Internet connection nahi mila. Wi-Fi ya mobile data check karo.", false) }
            return
        }
        val historySnapshot = history.toList()
        workerExecutor.execute {
            try {
                val systemText = buildString {
                    append(BASE_SYSTEM_INSTRUCTION.trim())
                    append("\nYou are running as a background voice assistant. The audio may contain random background conversation. ")
                    append("ONLY act if the user clearly says the wake word: 'ultron', 'loki', or 'aether' (case-insensitive). ")
                    append("If NO wake word is present, reply with exactly: IGNORE. ")
                    append("If the wake word is present but there is NO command/question after it, reply with exactly: WAKE_ONLY. ")
                    append("If the wake word is present with a command/question, reply in this exact format:\nTRANSCRIPT: <what the user said>\nREPLY: <your helpful spoken reply>. ")
                    append("For commands, remove the wake word and answer the command. Keep REPLY short, confident, Hinglish-friendly. ")
                    append(instruction)
                }
                val contentsArray = JSONArray()
                for (turn in historySnapshot.takeLast(12)) {
                    contentsArray.put(JSONObject().apply {
                        put("role", turn.role)
                        put("parts", JSONArray().apply { put(JSONObject().apply { put("text", turn.text) }) })
                    })
                }
                contentsArray.put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", "Listen to this audio. Follow the wake-word rules strictly.") })
                        put(JSONObject().apply {
                            put("inline_data", JSONObject().apply {
                                put("mime_type", mimeType)
                                put("data", audioBase64)
                            })
                        })
                    })
                })
                val requestJson = JSONObject().apply {
                    put("system_instruction", JSONObject().apply {
                        put("parts", JSONArray().apply { put(JSONObject().apply { put("text", systemText) }) })
                    })
                    put("contents", contentsArray)
                    put("generationConfig", JSONObject().apply {
                        put("temperature", 0.2)
                        put("topP", 0.9)
                        put("maxOutputTokens", 256)
                    })
                }
                val endpointUrl = "$BASE_URL?key=${Uri.encode(trimmedKey)}"
                val request = Request.Builder()
                    .url(endpointUrl)
                    .post(requestJson.toString().toRequestBody(jsonMediaType))
                    .addHeader("Content-Type", "application/json")
                    .build()
                val call = client.newCall(request)
                postToMain { onCallCreated(call) }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (call.isCanceled()) return
                        postToMain { onError(formatNetworkException(e), false) }
                    }
                    override fun onResponse(call: Call, response: Response) {
                        if (call.isCanceled()) { response.close(); return }
                        response.use { res ->
                            val rawBody = res.body?.string().orEmpty()
                            if (!res.isSuccessful) {
                                postToMain { onError(formatHttpError(res.code, rawBody), res.code == 401 || res.code == 403) }
                                return
                            }
                            parseGeminiReply(rawBody).fold(
                                onSuccess = { reply -> postToMain { onSuccess(reply) } },
                                onFailure = { err -> postToMain { onError(err.message ?: "Gemini response parse nahi ho saka.", false) } }
                            )
                        }
                    }
                })
            } catch (t: Throwable) {
                postToMain { onError("Request prepare karte waqt error aaya: ${t.localizedMessage ?: t.javaClass.simpleName}", false) }
            }
        }
    }

    /**
     * Sends a multi-turn chat message asynchronously and invokes callbacks on the main thread.
     */
    fun sendMessage(
        context: Context,
        apiKey: String,
        history: List<ConversationTurn>,
        userMessage: String,
        visionModeActive: Boolean = false,
        pilotModeActive: Boolean = false,
        onCallCreated: (Call) -> Unit = {},
        onSuccess: (String) -> Unit,
        onError: (message: String, isMissingKey: Boolean) -> Unit
    ) {
        val trimmedKey = apiKey.trim()
        if (trimmedKey.isBlank()) {
            postToMain {
                onError(
                    "Gemini API key abhi set nahi hai.\nTop-right Settings icon par tap karke apni API key save karo.",
                    true
                )
            }
            return
        }

        val prompt = userMessage.trim()
        if (prompt.isBlank()) {
            postToMain { onError("Message khali hai. Kuch type karke bhejo.", false) }
            return
        }

        if (!isNetworkAvailable(context)) {
            postToMain {
                onError("Internet connection nahi mila. Wi-Fi ya mobile data check karo.", false)
            }
            return
        }

        val historySnapshot = history.toList()

        workerExecutor.execute {
            try {
                val requestJson = buildRequestPayload(
                    history = historySnapshot,
                    currentUserMessage = prompt,
                    visionModeActive = visionModeActive,
                    pilotModeActive = pilotModeActive
                )
                val endpointUrl = "$BASE_URL?key=${Uri.encode(trimmedKey)}"
                val request = Request.Builder()
                    .url(endpointUrl)
                    .post(requestJson.toString().toRequestBody(jsonMediaType))
                    .addHeader("Content-Type", "application/json")
                    .build()

                val call = client.newCall(request)
                postToMain { onCallCreated(call) }

                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (call.isCanceled()) return
                        val readable = formatNetworkException(e)
                        postToMain { onError(readable, false) }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        if (call.isCanceled()) {
                            response.close()
                            return
                        }
                        response.use { res ->
                            val rawBody = res.body?.string().orEmpty()
                            if (!res.isSuccessful) {
                                val errorMsg = formatHttpError(res.code, rawBody)
                                postToMain { onError(errorMsg, res.code == 401 || res.code == 403) }
                                return
                            }
                            parseGeminiReply(rawBody).fold(
                                onSuccess = { reply -> postToMain { onSuccess(reply) } },
                                onFailure = { err ->
                                    postToMain {
                                        onError(
                                            err.message ?: "Gemini response parse nahi ho saka.",
                                            false
                                        )
                                    }
                                }
                            )
                        }
                    }
                })
            } catch (t: Throwable) {
                postToMain {
                    onError(
                        "Request prepare karte waqt error aaya: ${t.localizedMessage ?: t.javaClass.simpleName}",
                        false
                    )
                }
            }
        }
    }

    private fun buildRequestPayload(
        history: List<ConversationTurn>,
        currentUserMessage: String,
        visionModeActive: Boolean,
        pilotModeActive: Boolean
    ): JSONObject {
        val systemText = buildString {
            append(BASE_SYSTEM_INSTRUCTION.trim())
            if (visionModeActive) {
                append("\nVISION MODE is active: prioritize structured visual observations, UI/scene guidance, and camera-ready clarity.")
            }
            if (pilotModeActive) {
                append("\nPILOT MODE is active: behave like a sharp tactical voice co-pilot with direct, step-by-step execution clarity.")
            }
        }

        val contentsArray = JSONArray()
        for (turn in history) {
            contentsArray.put(JSONObject().apply {
                put("role", turn.role)
                put("parts", JSONArray().apply {
                    put(JSONObject().apply { put("text", turn.text) })
                })
            })
        }
        contentsArray.put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().apply {
                put(JSONObject().apply { put("text", currentUserMessage) })
            })
        })

        return JSONObject().apply {
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().apply { put("text", systemText) })
                })
            })
            put("contents", contentsArray)
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.7)
                put("topP", 0.95)
                put("maxOutputTokens", 1024)
            })
        }
    }

    private fun parseGeminiReply(rawBody: String): Result<String> {
        if (rawBody.isBlank()) {
            return Result.failure(IllegalStateException("Gemini API ne empty response bheja."))
        }
        return try {
            val json = JSONObject(rawBody)
            val candidates = json.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                val blockReason = json.optJSONObject("promptFeedback")
                    ?.optString("blockReason")
                    .orEmpty()
                val msg = if (blockReason.isNotBlank()) {
                    "Request blocked by Gemini safety filter ($blockReason)."
                } else {
                    "Gemini se koi candidate reply nahi aaya."
                }
                return Result.failure(IllegalStateException(msg))
            }

            val first = candidates.getJSONObject(0)
            val finishReason = first.optString("finishReason")
            val parts = first.optJSONObject("content")?.optJSONArray("parts")

            val replyBuilder = StringBuilder()
            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    if (part.optBoolean("thought", false)) continue
                    val partText = part.optString("text", "")
                    if (partText.isNotBlank()) {
                        if (replyBuilder.isNotEmpty()) replyBuilder.append('\n')
                        replyBuilder.append(partText)
                    }
                }
            }

            val finalReply = replyBuilder.toString().trim()
            if (finalReply.isBlank()) {
                val reasonSuffix = if (finishReason.isNotBlank()) " (finishReason: $finishReason)" else ""
                return Result.failure(
                    IllegalStateException("Gemini ne empty text return kiya$reasonSuffix.")
                )
            }
            Result.success(finalReply)
        } catch (e: Exception) {
            Result.failure(
                IllegalStateException("Response JSON parse error: ${e.localizedMessage ?: "Invalid JSON"}")
            )
        }
    }

    private fun formatHttpError(code: Int, rawBody: String): String {
        val apiDetail = extractErrorDetail(rawBody)
        val detailLine = if (apiDetail.isNotBlank()) "\n$apiDetail" else ""
        return when (code) {
            400 -> "Bad Request (HTTP 400): API key ya request format check karo.$detailLine"
            401, 403 -> "Authentication Failed (HTTP $code): Gemini API key invalid ya unauthorized hai.$detailLine"
            404 -> "Endpoint / Model Not Found (HTTP 404): Model `$MODEL_NAME` available nahi hai.$detailLine"
            429 -> "Rate Limit / Quota Exceeded (HTTP 429): Thodi der baad dobara try karo.$detailLine"
            in 500..599 -> "Gemini Server Error (HTTP $code): Server side temporary issue hai, retry karo.$detailLine"
            else -> "API Error (HTTP $code)$detailLine"
        }
    }

    private fun extractErrorDetail(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return try {
            val errObj = JSONObject(rawBody).optJSONObject("error")
            errObj?.optString("message")?.trim().orEmpty()
        } catch (_: Exception) {
            rawBody.take(220).trim()
        }
    }

    private fun formatNetworkException(e: IOException): String {
        return when (e) {
            is UnknownHostException ->
                "Internet unreachable: Gemini server resolve nahi hua. Network check karo."
            is SocketTimeoutException ->
                "Connection timeout: Server ne time par respond nahi kiya. Dobara try karo."
            else ->
                "Network error: ${e.localizedMessage ?: e.javaClass.simpleName}"
        }
    }

    private fun isNetworkAvailable(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}
