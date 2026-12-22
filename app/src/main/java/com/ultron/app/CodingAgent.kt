package com.ultron.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * 10. CodingAgent - Gemini API coding assistant interface.
 * Network call; run off the main thread.
 */
class CodingAgent(
    private var apiKeyProvider: () -> String? = { null }
) {

    data class CodeRequest(
        val prompt: String,
        val language: String? = null,
        val systemHint: String = "You are Ultron coding assistant. Give concise, correct code."
    )

    fun setApiKeyProvider(provider: () -> String?) {
        apiKeyProvider = provider
    }

    fun isConfigured(): Boolean = !apiKeyProvider().isNullOrBlank()

    /**
     * Calls Gemini generateContent (REST). Blocking: call from background thread.
     */
    fun generate(request: CodeRequest): Result<String> {
        val key = apiKeyProvider()?.trim().orEmpty()
        if (key.isEmpty()) return Result.failure(IllegalStateException("Gemini API key set nahi hai."))
        if (request.prompt.isBlank()) return Result.failure(IllegalArgumentException("Prompt empty hai."))

        return try {
            val model = "gemini-1.5-flash"
            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$key"
            val userText = buildString {
                if (!request.language.isNullOrBlank()) append("Language: ${request.language}\n")
                append(request.prompt)
            }
            val body = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", request.systemHint)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", userText)))
                }))
            }

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20000
                readTimeout = 30000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream.bufferedReader().use(BufferedReader::readText)
            conn.disconnect()

            if (code !in 200..299) {
                return Result.failure(RuntimeException("Gemini error $code: ${response.take(300)}"))
            }
            val text = parseText(response)
            if (text.isBlank()) Result.failure(RuntimeException("Gemini se empty response aaya."))
            else Result.success(text)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseText(json: String): String {
        val root = JSONObject(json)
        val candidates = root.optJSONArray("candidates") ?: return ""
        val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val t = parts.optJSONObject(i)?.optString("text").orEmpty()
            if (t.isNotEmpty()) sb.append(t)
        }
        return sb.toString().trim()
    }
}
