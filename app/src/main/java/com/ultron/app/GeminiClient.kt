package com.ultron.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Base64
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

object GeminiClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private const val MODEL = "gemini-2.5-flash"
    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent"

    private const val SYSTEM_INSTRUCTION = """
Tum Ultron ho — Lokesh ka smart, warm aur close dost jaisa AI assistant.
Tumhara vibe friendly, real aur supportive hai (robotic nahi).
Hamesha Hindi/Hinglish me naturally baat karo, jaise ek dost karta hai.
Replies short aur clear rakho: usually 1-3 sentences, voice ke liye perfect.
Lokesh ki energy match karo — agar wo casual hai to tum bhi casual, agar serious hai to helpful aur calm.
Jab zarurat ho to halka sa encouragement ya friendly touch do, lekin overacting mat karo.
Agar user kuch device action maange (jaise app kholna, torch, back/home), to confirm style me short reply do.
Kabhi bhi aaj ki taaza khabar, live news, weather, ya unknown facts khud se bana kar mat bolo; agar live data nahi hai to seedha batao.
"""

    fun generateReply(
        apiKey: String,
        userText: String,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val key = apiKey.trim()
        if (key.isBlank()) {
            post { onError("MISSING_KEY") }
            return
        }
        val prompt = userText.trim()
        if (prompt.isBlank()) {
            post { onError("EMPTY") }
            return
        }

        val bodyJson = JSONObject().apply {
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().apply { put("text", SYSTEM_INSTRUCTION.trim()) })
                })
            })
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", prompt) })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.8)
                put("maxOutputTokens", 220)
                put("topP", 0.95)
            })
        }

        val req = Request.Builder()
            .url("$ENDPOINT?key=$key")
            .post(bodyJson.toString().toRequestBody(jsonMedia))
            .addHeader("Content-Type", "application/json")
            .build()

        enqueueGenerateRequest(req, onResult, onError)
    }

    /** Multimodal Gemini Vision analysis for a captured camera Bitmap. */
    fun analyzeImage(
        apiKey: String,
        bitmap: Bitmap,
        prompt: String,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val key = apiKey.trim()
        if (key.isBlank()) {
            post { onError("MISSING_KEY") }
            return
        }
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        val userPrompt = prompt.trim().ifBlank {
            "Is photo me kya dikh raha hai? 2-3 short clear Hindi/Hinglish sentences me batao."
        }

        val bodyJson = JSONObject().apply {
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().apply { put("text", SYSTEM_INSTRUCTION.trim()) })
                })
            })
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply { put("text", userPrompt) })
                        put(JSONObject().apply {
                            put("inlineData", JSONObject().apply {
                                put("mimeType", "image/jpeg")
                                put("data", b64)
                            })
                        })
                    })
                })
            })
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.4)
                put("maxOutputTokens", 240)
            })
        }

        val req = Request.Builder()
            .url("$ENDPOINT?key=$key")
            .post(bodyJson.toString().toRequestBody(jsonMedia))
            .addHeader("Content-Type", "application/json")
            .build()

        enqueueGenerateRequest(req, onResult, onError)
    }

    private fun enqueueGenerateRequest(
        req: Request,
        onResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                post { onError("NETWORK:${e.message ?: "network error"}") }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    val raw = try { res.body?.string().orEmpty() } catch (_: Exception) { "" }
                    if (!res.isSuccessful) {
                        val msg = extractApiError(raw).ifBlank { "HTTP ${res.code}" }
                        post { onError(msg) }
                        return
                    }
                    val text = extractText(raw)
                    if (text.isNotBlank()) post { onResult(text) }
                    else post { onError("EMPTY_RESPONSE") }
                }
            }
        })
    }

    private fun extractText(raw: String): String {
        return try {
            val root = JSONObject(raw)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                if (t.isNotBlank()) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    sb.append(t.trim())
                }
            }
            sb.toString().trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractApiError(raw: String): String {
        return try {
            val root = JSONObject(raw)
            val err = root.optJSONObject("error") ?: return ""
            err.optString("message").orEmpty().take(180)
        } catch (_: Exception) {
            ""
        }
    }

    private fun post(block: () -> Unit) {
        mainHandler.post(block)
    }
}
