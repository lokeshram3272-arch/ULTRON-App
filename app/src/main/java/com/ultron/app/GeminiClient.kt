package com.ultron.app

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class UltronAction(
    val intent: String = "chat",
    val app: String = "",
    val query: String = "",
    val phone: String = "",
    val message: String = "",
    val on: Boolean? = null,
    val volumeAction: String = "",
    val volumeLevel: Int? = null,
    val direction: String = "",
    val x: Int? = null,
    val y: Int? = null,
    val reply: String = ""
)

object GeminiClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private const val API_BASE = "https://generativelanguage.googleapis.com"

    /**
     * gemini-2.0-flash was shut down on 2026-06-01 (that caused the 404).
     * Use currently active models. Ordered by preference: cheap/fast first,
     * then stronger Flash models, then legacy 2.5 IDs that may still work for
     * existing projects.
     */
    private val PREFERRED_MODELS = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "gemini-3.6-flash",
        "gemini-3.1-flash-lite",
        "gemini-2.5-flash-lite",
        "gemini-2.5-flash"
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    /** Remember the last model that worked, so we don't re-probe every command. */
    @Volatile
    private var workingModel: String? = null

    private val systemPrompt = """
You are Ultron, a multilingual Android voice assistant.
Understand and reply naturally in Hindi, Hinglish, Marathi, English, or Tamil. Reply in the same language/style as the user. If unclear, use natural conversational Hindi.
Keep replies short and voice-friendly (1-3 sentences).

Return ONLY valid JSON with this schema:
{
  "intent": "open_app|youtube_search|spotify_search|whatsapp_msg|torch|volume|lock_screen|tap|scroll|chat",
  "app": "app name for open_app else empty",
  "query": "search text for youtube/spotify/chat context else empty",
  "phone": "phone number for whatsapp else empty",
  "message": "message text for whatsapp else empty",
  "on": true/false/null for torch,
  "volume_action": "up|down|set|get or empty",
  "volume_level": 0-15 or null,
  "direction": "up|down|left|right for scroll else empty",
  "x": number or null for tap,
  "y": number or null for tap,
  "reply": "short spoken reply for the user"
}

Rules:
- Open/launch any installed app => intent open_app and set app.
- "YouTube pe ... search/play" => youtube_search with query.
- "Spotify pe ... search/play" => spotify_search with query.
- WhatsApp message/open chat => whatsapp_msg with phone/message when available.
- Torch/flashlight on/off => torch with on.
- Volume up/down/set/mute/max => volume.
- Lock screen => lock_screen.
- Tap/click coordinates => tap with x,y.
- Scroll up/down/left/right => scroll with direction.
- Normal question/chat => chat with helpful reply.
- No markdown. JSON only.
""".trimIndent()

    /**
     * @param onLog optional UI logger: MainActivity passes { runOnUiThread { appendLog(it) } }
     *              so the exact HTTP error body is visible in the response log.
     */
    fun ask(
        apiKey: String,
        userText: String,
        history: List<Pair<String, String>>,
        onLog: ((String) -> Unit)? = null
    ): UltronAction {
        if (apiKey.isBlank()) {
            return UltronAction(
                intent = "chat",
                reply = "Gemini API key missing hai. Settings me API key save karo."
            )
        }

        val contents = JSONArray()
        history.takeLast(6).forEach { (role, text) ->
            contents.put(
                JSONObject()
                    .put("role", role)
                    .put("parts", JSONArray().put(JSONObject().put("text", text)))
            )
        }
        contents.put(
            JSONObject()
                .put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", userText)))
        )

        // NOTE: temperature/top_p/top_k are deprecated on Gemini 3.x/4.x and can
        // return HTTP 400. Structured JSON output via responseMimeType is kept.
        val bodyJson = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("maxOutputTokens", 512)
                    .put("responseMimeType", "application/json")
            )
            .toString()
            .toRequestBody(JSON_MEDIA)

        val models = candidateModels(apiKey, onLog)
        var lastCode = -1
        var lastBody = ""
        var lastModel = ""

        for (model in models) {
            val url = "$API_BASE/v1beta/models/$model:generateContent".toHttpUrl()
                .newBuilder()
                .addQueryParameter("key", apiKey) // correct URL format: ?key=API_KEY
                .build()
            val req = Request.Builder().url(url).post(bodyJson).build()

            try {
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val text = extractModelText(raw)
                        if (text.isNotBlank()) {
                            workingModel = model
                            onLog?.invoke("[Gemini] OK via $model")
                            return parseAction(text, userText)
                        }
                        lastCode = resp.code
                        lastBody = raw
                        lastModel = model
                        onLog?.invoke("[Gemini] $model returned HTTP ${resp.code} with empty text. Body: ${clip(raw)}")
                        return@use
                    }

                    lastCode = resp.code
                    lastBody = raw
                    lastModel = model
                    val detail = errorDetail(raw)
                    onLog?.invoke("[Gemini] FAILED model=$model HTTP ${resp.code}: $detail | body: ${clip(raw)}")

                    // Auth/quota errors won't be fixed by switching models.
                    if (resp.code in listOf(400, 401, 403) && looksLikeKeyProblem(raw)) {
                        return UltronAction(
                            intent = "chat",
                            reply = "Gemini $detail (model=$model, HTTP ${resp.code}). Body: ${clip(raw, 260)}"
                        )
                    }
                }
            } catch (e: Exception) {
                lastBody = e.message.orEmpty()
                onLog?.invoke("[Gemini] network error for $model: ${e.message}")
            }
        }

        val detail = errorDetail(lastBody)
        return UltronAction(
            intent = "chat",
            reply = "Gemini failed (model=$lastModel, HTTP $lastCode): $detail. Body: ${clip(lastBody, 300)}"
        )
    }

    /** Query v1beta/models for models available to THIS key, then merge with preferences. */
    private fun candidateModels(apiKey: String, onLog: ((String) -> Unit)?): List<String> {
        val discovered = mutableListOf<String>()
        try {
            val url = "$API_BASE/v1beta/models".toHttpUrl()
                .newBuilder()
                .addQueryParameter("key", apiKey)
                .addQueryParameter("pageSize", "100")
                .build()
            val req = Request.Builder().url(url).get().build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    onLog?.invoke("[Gemini] models.list HTTP ${resp.code}: ${clip(raw, 300)}")
                } else {
                    val root = JSONObject(raw)
                    val arr = root.optJSONArray("models") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val name = o.optString("name", "").removePrefix("models/")
                        if (name.isBlank()) continue
                        val methods = o.optJSONArray("supportedGenerationMethods")
                        val canGenerate = methods == null || (0 until methods.length()).any {
                            methods.optString(it) == "generateContent"
                        }
                        if (canGenerate && name !in discovered) discovered.add(name)
                    }
                    onLog?.invoke("[Gemini] models.list: ${discovered.size} generateContent models available")
                }
            }
        } catch (e: Exception) {
            onLog?.invoke("[Gemini] models.list error: ${e.message}")
        }

        val result = LinkedHashSet<String>()
        workingModel?.let { result.add(it) } // last known good first
        PREFERRED_MODELS.forEach { result.add(it) }

        // Prefer discovered models that are in our preference list, then other Flash models.
        val prioritized = discovered
            .filter { it in PREFERRED_MODELS }
            .sortedBy { PREFERRED_MODELS.indexOf(it) }
        val others = discovered
            .filter { it !in PREFERRED_MODELS && (it.contains("flash", true) || it.contains("gemini-4")) }
            .sorted()
            .take(3)
        (prioritized + others).forEach { result.add(it) }

        return result.toList()
    }

    private fun looksLikeKeyProblem(raw: String): Boolean {
        val msg = errorDetail(raw).lowercase()
        return msg.contains("api key") || msg.contains("api_key") ||
            msg.contains("permission") || msg.contains("credential") ||
            msg.contains("quota") || msg.contains("not enabled")
    }

    private fun errorDetail(raw: String): String {
        if (raw.isBlank()) return "empty error body"
        return try {
            val root = JSONObject(raw)
            val err = root.optJSONObject("error")
            err?.optString("message", "").takeIf { it.isNotBlank() }?.take(220)
                ?: clip(raw, 220)
        } catch (_: Exception) {
            clip(raw, 220)
        }
    }

    private fun clip(text: String, max: Int = 500): String =
        text.replace('\n', ' ').trim().take(max)

    private fun extractModelText(raw: String): String {
        return try {
            val root = JSONObject(raw)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) return ""
            val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val sb = StringBuilder()
            for (i in 0 until parts.length()) {
                val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                if (t.isNotBlank()) sb.append(t)
            }
            sb.toString().trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseAction(text: String, fallbackUserText: String): UltronAction {
        val jsonText = extractJsonObject(text)
        if (jsonText.isBlank()) {
            return UltronAction(intent = "chat", reply = text.ifBlank { "Samajh nahi aaya, dobara bolo." })
        }
        return try {
            val o = JSONObject(jsonText)
            UltronAction(
                intent = o.optString("intent", "chat").ifBlank { "chat" },
                app = o.optString("app", ""),
                query = o.optString("query", ""),
                phone = o.optString("phone", ""),
                message = o.optString("message", ""),
                on = if (o.has("on") && !o.isNull("on")) o.optBoolean("on") else null,
                volumeAction = o.optString("volume_action", ""),
                volumeLevel = if (o.has("volume_level") && !o.isNull("volume_level")) o.optInt("volume_level") else null,
                direction = o.optString("direction", ""),
                x = if (o.has("x") && !o.isNull("x")) o.optInt("x") else null,
                y = if (o.has("y") && !o.isNull("y")) o.optInt("y") else null,
                reply = o.optString("reply", "").ifBlank { "Theek hai." }
            )
        } catch (_: Exception) {
            UltronAction(intent = "chat", reply = text.ifBlank { "Main samajh gaya, lekin response parse nahi hua." })
        }
    }

    private fun extractJsonObject(text: String): String {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else ""
    }
}
