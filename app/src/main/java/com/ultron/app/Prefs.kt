package com.ultron.app

import android.content.Context

object Prefs {
    private const val FILE = ApiKeys.FILE
    private const val KEY_VOICE_FEMALE = "voice_female"
    private const val KEY_MEMORY = "ultron_memory"
    private const val KEY_MODE = "ultron_mode"
    private const val KEY_WAKE_WORD = "wake_word_enabled"
    private const val KEY_AUTO_ANSWER = "auto_answer_calls"
    private const val KEY_AUTO_REPLY = "auto_reply_enabled"
    private const val KEY_AUTO_REPLY_MSG = "auto_reply_message"
    private const val KEY_CALL_GREETING = "call_greeting_message"
    private const val KEY_OVERLAY_BOOT = "overlay_boot_enabled"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun getApiKey(context: Context): String = ApiKeys.getGeminiKey(context)

    fun setApiKey(context: Context, value: String) = ApiKeys.setGeminiKey(context, value)

    /** Alias used by smart parser. */
    fun setGeminiKey(context: Context, value: String) = ApiKeys.setGeminiKey(context, value)

    fun getGroqApiKey(context: Context): String = ApiKeys.getGroqKey(context)

    fun setGroqApiKey(context: Context, value: String) = ApiKeys.setGroqKey(context, value)

    fun getGrokApiKey(context: Context): String = ApiKeys.getGrokKey(context)

    fun setGrokApiKey(context: Context, value: String) = ApiKeys.setGrokKey(context, value)

    fun getMistralApiKey(context: Context): String = ApiKeys.getMistralKey(context)

    fun setMistralApiKey(context: Context, value: String) = ApiKeys.setMistralKey(context, value)

    fun getGitHubToken(context: Context): String = ApiKeys.getGitHubToken(context)

    fun setGitHubToken(context: Context, value: String) = ApiKeys.setGitHubToken(context, value)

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

    /** Optional wake-word gate for background voice; OFF by default to preserve existing behavior. */
    fun isWakeWordEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WAKE_WORD, false)

    fun setWakeWordEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WAKE_WORD, enabled).apply()
    }

    fun isAutoAnswerEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_ANSWER, false)

    fun setAutoAnswerEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_ANSWER, enabled).apply()
    }

    fun isAutoReplyEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_REPLY, false)

    fun setAutoReplyEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_REPLY, enabled).apply()
    }

    fun getAutoReplyMessage(context: Context): String =
        prefs(context).getString(KEY_AUTO_REPLY_MSG, "")?.trim().orEmpty()
            .ifBlank { "Abhi busy hoon, Ultron assistant reply kar raha hai — thodi der me baat karte hain." }

    fun setAutoReplyMessage(context: Context, msg: String) {
        val clean = msg.trim().take(300)
        if (clean.isNotEmpty()) prefs(context).edit().putString(KEY_AUTO_REPLY_MSG, clean).apply()
    }

    fun getCallGreeting(context: Context): String =
        prefs(context).getString(KEY_CALL_GREETING, "")?.trim().orEmpty()
            .ifBlank { "Hello, main Ultron bol raha hoon. Boliye, kya message dena hai?" }

    fun setCallGreeting(context: Context, msg: String) {
        val clean = msg.trim().take(300)
        if (clean.isNotEmpty()) prefs(context).edit().putString(KEY_CALL_GREETING, clean).apply()
    }

    fun isOverlayBootEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OVERLAY_BOOT, false)

    fun setOverlayBootEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_OVERLAY_BOOT, enabled).apply()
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
        val mistral: String?,
        val github: String? = null
    ) {
        fun toStatusLine(): String {
            val parts = mutableListOf<String>()
            gemini?.let { parts.add("Gemini (${mask(it)})") }
            groq?.let { parts.add("Groq (${mask(it)})") }
            grok?.let { parts.add("Grok (${mask(it)})") }
            mistral?.let { parts.add("Mistral (${mask(it)})") }
            github?.let { parts.add("GitHub (${mask(it)})") }
            return if (parts.isEmpty()) "Saved: none" else "Saved: " + parts.joinToString(", ")
        }
    }

    fun savedKeysSummary(context: Context): SavedKeysSummary = SavedKeysSummary(
        gemini = getApiKey(context).ifBlank { null },
        groq = getGroqApiKey(context).ifBlank { null },
        grok = getGrokApiKey(context).ifBlank { null },
        mistral = getMistralApiKey(context).ifBlank { null },
        github = getGitHubToken(context).ifBlank { null }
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
                token.startsWith("ghp_", ignoreCase = true) || token.startsWith("github_pat_", ignoreCase = true) ->
                    setGitHubToken(context, token)
                token.startsWith("AQ") || token.startsWith("AIza") || token.startsWith("AI") ->
                    setGeminiKey(context, token)
                token.length >= 32 -> setMistralApiKey(context, token)
            }
        }
        return savedKeysSummary(context)
    }
}
