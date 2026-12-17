package com.ultron.app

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
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private const val MODEL = "gemini-2.0-flash"
    private const val ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent"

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

    fun ask(apiKey: String, userText: String, history: List<Pair<String, String>>): UltronAction {
        if (apiKey.isBlank()) {
            return UltronAction(
                intent = "chat",
                reply = "Gemini API key missing hai. Settings me API key save karo."
            )
        }

        val contents = JSONArray()
        // include small history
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

        val bodyJson = JSONObject()
            .put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", 0.4)
                    .put("maxOutputTokens", 400)
                    .put("responseMimeType", "application/json")
            )

        val req = Request.Builder()
            .url("$ENDPOINT?key=$apiKey")
            .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return UltronAction(
                    intent = "chat",
                    reply = "Gemini error (${resp.code}). API key ya network check karo."
                )
            }
            val text = extractModelText(raw)
            return parseAction(text, userText)
        }
    }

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
