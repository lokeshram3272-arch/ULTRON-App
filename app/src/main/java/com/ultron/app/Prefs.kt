package com.ultron.app

import android.content.Context

object Prefs {
    private const val FILE = "ultron_prefs"
    private const val KEY_API = "gemini_api_key"
    private const val KEY_GROQ_API = "groq_api_key"
    private const val KEY_GROK_API = "grok_api_key"
    private const val KEY_MISTRAL_API = "mistral_api_key"
    private const val KEY_VOICE_FEMALE = "voice_female"
    private const val KEY_MEMORY = "ultron_memory"
    private const val KEY_MODE = "ultron_mode"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getApiKey(context: Context): String =
        prefs(context).getString(KEY_API, "")?.trim().orEmpty()

    fun setApiKey(context: Context, value: String) {
        prefs(context).edit().putString(KEY_API, value.trim()).apply()
    }

    /** Alias used by smart parser. */
    fun setGeminiKey(context: Context, value: String) = setApiKey(context, value)

    fun getGroqApiKey(context: Context): String =
        prefs(context).getString(KEY_GROQ_API, "")?.trim().orEmpty()

    fun setGroqApiKey(context: Context, value: String) {
        prefs(context).edit().putString(KEY_GROQ_API, value.trim()).apply()
    }

    fun getGrokApiKey(context: Context): String =
        prefs(context).getString(KEY_GROK_API, "")?.trim().orEmpty()

    fun setGrokApiKey(context: Context, value: String) {
        prefs(context).edit().putString(KEY_GROK_API, value.trim()).apply()
    }

    fun getMistralApiKey(context: Context): String =
        prefs(context).getString(KEY_MISTRAL_API, "")?.trim().orEmpty()

    fun setMistralApiKey(context: Context, value: String) {
        prefs(context).edit().putString(KEY_MISTRAL_API, value.trim()).apply()
    }

    fun isFemaleVoice(context: Context): Boolean =
        prefs(context).getBoolean(KEY_VOICE_FEMALE, false)

    fun setFemaleVoice(context: Context, female: Boolean) {
        prefs(context).edit().putBoolean(KEY_VOICE_FEMALE, female).apply()
    }

    fun getMemory(context: Context): String =
        prefs(context).getString(KEY_MEMORY, "")?.trim().orEmpty()

    fun setMemory(context: Context, value: String) {
        prefs(context).edit().putString(KEY_MEMORY, value.trim().take(2000)).apply()
    }

    fun getMode(context: Context): String =
        prefs(context).getString(KEY_MODE, "normal")?.trim().orEmpty().ifEmpty { "normal" }

    fun setMode(context: Context, mode: String) {
        val safe = if (mode in arrayOf("normal", "serious", "friendly")) mode else "normal"
        prefs(context).edit().putString(KEY_MODE, safe).apply()
    }

    data class SavedKeysSummary(
        val gemini: String?,
        val groq: String?,
        val grok: String?,
        val mistral: String?
    ) {
        fun toStatusLine(): String {
            val parts = mutableListOf<String>()
            gemini?.let { parts.add("Gemini (${mask(it)})") }
            groq?.let { parts.add("Groq (${mask(it)})") }
            grok?.let { parts.add("Grok (${mask(it)})") }
            mistral?.let { parts.add("Mistral (${mask(it)})") }
            return if (parts.isEmpty()) "Saved: none" else "Saved: " + parts.joinToString(", ")
        }
    }

    fun savedKeysSummary(context: Context): SavedKeysSummary = SavedKeysSummary(
        gemini = getApiKey(context).ifBlank { null },
        groq = getGroqApiKey(context).ifBlank { null },
        grok = getGrokApiKey(context).ifBlank { null },
        mistral = getMistralApiKey(context).ifBlank { null }
    )

    private fun mask(key: String): String =
        if (key.length <= 8) "${key.take(3)}..." else "${key.take(6)}...${key.takeLast(3)}"

    /**
     * Smart single-box parser: splits by whitespace, commas, newlines; detects keys by prefix.
     * Accepts BOTH AQ... and AIza.../AI... for Gemini; never rejects AQ keys.
     */
    fun parseAndSaveKeys(context: Context, raw: String): SavedKeysSummary {
        val tokens = raw.split(Regex("[\\s,;]+")).map { it.trim() }.filter { it.isNotEmpty() }
        for (token in tokens) {
            when {
                token.startsWith("gsk_", ignoreCase = true) -> setGroqApiKey(context, token)
                token.startsWith("xai-", ignoreCase = true) -> setGrokApiKey(context, token)
                token.startsWith("AQ") || token.startsWith("AIza") || token.startsWith("AI") ->
                    setGeminiKey(context, token)
                token.length >= 32 -> setMistralApiKey(context, token)
            }
        }
        return savedKeysSummary(context)
    }
}
