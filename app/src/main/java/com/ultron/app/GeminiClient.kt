package com.ultron.app

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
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
    val mode: String = "",
    val memoryKey: String = "",
    val memoryValue: String = "",
    val steps: String = "",
    val settingsPanel: String = "",
    val reply: String = ""
)

object GeminiClient {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private const val API_BASE = "https://generativelanguage.googleapis.com"

    /**
     * gemini-2.0-flash was shut down on 2026-06-01 (that produced HTTP 404).
     * Ordered list of currently active models: cheap/fast first, then stronger
     * Flash models, then legacy 2.5 IDs that may still work for existing keys.
     */
    private val PREFERRED_MODELS = arrayOf(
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

    /** Last model that worked; avoids re-probing on every command. */
    @Volatile
    private var workingModel: String? = null

    private val systemPrompt = """
You are Ultron, a smart Android voice assistant.
Understand mixed Hindi/Marathi/English (Hinglish) commands naturally. Reply in the same style as the user. Default to conversational Hinglish/Hindi when unclear.
Respect the saved MEMORY and MODE given in context: serious means short, crisp and professional; friendly means warm and casual.
Keep replies short and voice-friendly (1-2 sentences).

Return ONLY valid JSON with this schema:
{
  "intent": "open_app|youtube_search|spotify_search|whatsapp_msg|playstore_search|playstore_install|web_research|torch|volume|battery|lock_screen|back|home|recents|read_screen|type_text|tap_node|tap|scroll|remember|set_mode|quick_settings|multi_step|chat",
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
  "mode": "serious|friendly|normal or empty",
  "memory_key": "key for remember else empty",
  "memory_value": "fact to remember else empty",
  "settings_panel": "wifi|bluetooth|data|location|hotspot|airplane|display|sound|accessibility|settings else empty",
  "steps": "JSON array string of ordered actions for multi_step, each with the same fields else empty",
  "reply": "short spoken reply for the user"
}

Rules:
- Open/launch any installed app => intent open_app and set app.
- "YouTube pe ... search/play" => youtube_search with query.
- "Spotify pe ... search/play" => spotify_search with query.
- WhatsApp message/open chat => whatsapp_msg with phone/message when available.
- Torch/flashlight on/off => torch with on.
- Volume up/down/set/mute/max => volume.
- Lock screen => lock_screen. Back/home/recents => back/home/recents.
- Read screen / what is on screen / kya dikh raha => read_screen.
- Type text into focused field / YouTube search box => type_text, put text in message.
- "first video play karo" / tap a named on-screen item => tap_node, put label in query.
- Tap/click coordinates => tap with x,y.
- Scroll up/down/left/right (neeche/upar scroll karo) => scroll with direction.
- "yaad rakho / remember" => remember with memory_value (and memory_key when clear).
- "serious mode / friendly mode / normal mode" => set_mode with mode.
- "wifi/bluetooth/data/location/hotspot/airplane settings kholo" => quick_settings with settings_panel.
- Multi-action command (e.g. "Spotify par Man of Steel bajao") => multi_step with steps as a JSON array string of actions (spotify_search then tap_node with the song name).
- Normal question/chat => chat with helpful reply.
- No markdown. JSON only.
""".trimIndent()

    /**
     * onLog is called with the exact HTTP status + raw error body so MainActivity
     * can show it in the UI response log.
     */
    fun ask(
        apiKey: String,
        userText: String,
        history: List<Pair<String, String>>,
        onLog: ((String) -> Unit)? = null,
        memoryContext: String = ""
    ): UltronAction {
        if (apiKey.isEmpty()) {
            return UltronAction(
                intent = "chat",
                reply = "Gemini API key missing hai. Settings me API key save karo."
            )
        }

        val contents = JSONArray()
        val recent = history.takeLast(6)
        for (turn in recent) {
            val part = JSONObject().put("text", turn.second)
            val parts = JSONArray().put(part)
            contents.put(JSONObject().put("role", turn.first).put("parts", parts))
        }
        val packedText = if (memoryContext.isEmpty()) userText else "[CONTEXT]\n$memoryContext\n[/CONTEXT]\nUser: $userText"
        val userPart = JSONObject().put("text", packedText)
        val userParts = JSONArray().put(userPart)
        contents.put(JSONObject().put("role", "user").put("parts", userParts))

        val promptPart = JSONObject().put("text", systemPrompt)
        val promptParts = JSONArray().put(promptPart)
        val generationConfig = JSONObject()
            .put("maxOutputTokens", 512)
            .put("responseMimeType", "application/json")
        // temperature/top_p/top_k are deprecated on Gemini 3.x/4.x (HTTP 400 risk).
        val bodyJson = JSONObject()
            .put("system_instruction", JSONObject().put("parts", promptParts))
            .put("contents", contents)
            .put("generationConfig", generationConfig)
            .toString()
            .toRequestBody(JSON_MEDIA)

        val models = candidateModels(apiKey, onLog)
        var success: UltronAction? = null
        var lastCode = 0
        var lastBody = ""
        var lastModel = ""
        val encodedKey = URLEncoder.encode(apiKey, "UTF-8")

        for (model in models) {
            val url = API_BASE + "/v1beta/models/" + model + ":generateContent?key=" + encodedKey
            val request = Request.Builder().url(url).post(bodyJson).build()
            var response: Response? = null
            try {
                response = client.newCall(request).execute()
                val rawBody = response.body?.string() ?: ""
                val code = response.code
                if (code >= 200 && code < 300) {
                    val modelText = extractModelText(rawBody)
                    if (modelText.isNotEmpty()) {
                        workingModel = model
                        logLine(onLog, "[Gemini] OK via " + model)
                        success = parseAction(modelText)
                        break
                    }
                }
                lastCode = code
                lastBody = rawBody
                lastModel = model
                logLine(
                    onLog,
                    "[Gemini] FAILED model=" + model + " HTTP " + code +
                        ": " + errorDetail(rawBody) + " | body: " + clip(rawBody, 500)
                )
                if (looksLikeKeyProblem(rawBody)) {
                    break
                }
            } catch (e: Exception) {
                lastBody = e.message ?: ""
                logLine(onLog, "[Gemini] network error for " + model + ": " + lastBody)
            } finally {
                if (response != null) {
                    try {
                        response.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }

        val ok = success
        if (ok != null) {
            return ok
        }
        val detail = errorDetail(lastBody)
        return UltronAction(
            intent = "chat",
            reply = "Gemini failed (model=" + lastModel + ", HTTP " + lastCode +
                "): " + detail + ". Body: " + clip(lastBody, 300)
        )
    }

    /** Ask v1beta/models which models this key can actually use, then merge with preferences. */
    private fun candidateModels(apiKey: String, onLog: ((String) -> Unit)?): List<String> {
        val found = ArrayList<String>()
        var response: Response? = null
        try {
            val encodedKey = URLEncoder.encode(apiKey, "UTF-8")
            val url = API_BASE + "/v1beta/models?key=" + encodedKey + "&pageSize=100"
            val request = Request.Builder().url(url).get().build()
            response = client.newCall(request).execute()
            val rawBody = response.body?.string() ?: ""
            val code = response.code
            if (code < 200 || code >= 300) {
                logLine(onLog, "[Gemini] models.list HTTP " + code + ": " + clip(rawBody, 300))
            } else {
                val root = JSONObject(rawBody)
                val arr = root.optJSONArray("models")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val rawName = obj.optString("name") ?: ""
                        val name = rawName.removePrefix("models/")
                        if (name.isEmpty()) {
                            continue
                        }
                        val methods = obj.optJSONArray("supportedGenerationMethods")
                        var canGenerate = true
                        if (methods != null) {
                            canGenerate = false
                            for (j in 0 until methods.length()) {
                                if ("generateContent" == methods.optString(j)) {
                                    canGenerate = true
                                    break
                                }
                            }
                        }
                        if (canGenerate && !found.contains(name)) {
                            found.add(name)
                        }
                    }
                }
                logLine(onLog, "[Gemini] models.list: " + found.size + " generateContent models")
            }
        } catch (e: Exception) {
            logLine(onLog, "[Gemini] models.list error: " + (e.message ?: ""))
        } finally {
            if (response != null) {
                try {
                    response.close()
                } catch (_: Exception) {
                }
            }
        }

        val result = LinkedHashSet<String>()
        val remembered = workingModel
        if (remembered != null && remembered.isNotEmpty()) {
            result.add(remembered)
        }
        for (model in PREFERRED_MODELS) {
            result.add(model)
        }
        for (model in found) {
            if (isPreferred(model) || model.contains("flash", true) || model.contains("gemini-4", true)) {
                result.add(model)
            }
        }
        return ArrayList(result)
    }

    private fun isPreferred(name: String): Boolean {
        for (model in PREFERRED_MODELS) {
            if (model == name) {
                return true
            }
        }
        return false
    }

    private fun logLine(onLog: ((String) -> Unit)?, line: String) {
        if (onLog != null) {
            try {
                onLog(line)
            } catch (_: Exception) {
            }
        }
    }

    private fun looksLikeKeyProblem(raw: String): Boolean {
        val msg = errorDetail(raw).lowercase()
        return msg.contains("api key") || msg.contains("api_key") ||
            msg.contains("permission") || msg.contains("credential") ||
            msg.contains("quota") || msg.contains("not enabled")
    }

    private fun errorDetail(raw: String): String {
        if (raw.isEmpty()) {
            return "empty error body"
        }
        return try {
            val root = JSONObject(raw)
            val err = root.optJSONObject("error")
            if (err != null) {
                val msg = err.optString("message") ?: ""
                if (msg.isNotEmpty()) {
                    return clip(msg, 220)
                }
            }
            clip(raw, 220)
        } catch (_: Exception) {
            clip(raw, 220)
        }
    }

    private fun clip(text: String, max: Int): String {
        return text.replace('\n', ' ').trim().take(max)
    }

    private fun extractModelText(raw: String): String {
        return try {
            val root = JSONObject(raw)
            val candidates = root.optJSONArray("candidates") ?: return ""
            if (candidates.length() == 0) {
                return ""
            }
            val first = candidates.optJSONObject(0) ?: return ""
            val content = first.optJSONObject("content") ?: return ""
            val parts = content.optJSONArray("parts") ?: return ""
            val builder = StringBuilder()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i)
                if (part != null) {
                    val text = part.optString("text") ?: ""
                    if (text.isNotEmpty()) {
                        builder.append(text)
                    }
                }
            }
            builder.toString().trim()
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseAction(text: String): UltronAction {
        val jsonText = extractJsonObject(text)
        if (jsonText.isEmpty()) {
            return UltronAction(intent = "chat", reply = text.ifEmpty { "Samajh nahi aaya, dobara bolo." })
        }
        return try {
            val o = JSONObject(jsonText)
            UltronAction(
                intent = valueOr(o, "intent", "chat"),
                app = valueOr(o, "app", ""),
                query = valueOr(o, "query", ""),
                phone = valueOr(o, "phone", ""),
                message = valueOr(o, "message", ""),
                on = if (o.isNull("on")) null else o.optBoolean("on"),
                volumeAction = valueOr(o, "volume_action", ""),
                volumeLevel = if (o.isNull("volume_level")) null else o.optInt("volume_level"),
                direction = valueOr(o, "direction", ""),
                x = if (o.isNull("x")) null else o.optInt("x"),
                y = if (o.isNull("y")) null else o.optInt("y"),
                mode = valueOr(o, "mode", ""),
                memoryKey = valueOr(o, "memory_key", ""),
                memoryValue = valueOr(o, "memory_value", ""),
                steps = if (o.isNull("steps")) "" else {
                    val stepsVal = o.opt("steps")
                    if (stepsVal is org.json.JSONArray) stepsVal.toString() else valueOr(o, "steps", "")
                },
                settingsPanel = valueOr(o, "settings_panel", ""),
                reply = valueOr(o, "reply", "Theek hai.")
            )
        } catch (_: Exception) {
            UltronAction(intent = "chat", reply = "Response parse nahi hua: " + clip(text, 200))
        }
    }

    private fun valueOr(o: JSONObject, key: String, fallback: String): String {
        val v = o.optString(key) ?: ""
        return if (v.isEmpty()) fallback else v
    }

    private fun extractJsonObject(text: String): String {
        val trimmed = text.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return trimmed
        }
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        return if (start >= 0 && end > start) trimmed.substring(start, end + 1) else ""
    }
}
