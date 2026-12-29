package com.ultron.app

import android.content.Context

/**
 * Single source of truth for all API keys.
 * MainActivity, CommandRouter and UltronVoiceService MUST read through this object
 * so the key dialog and Whisper STT can never disagree.
 */
object ApiKeys {
    const val FILE = "ultron_prefs"
    const val KEY_GEMINI = "gemini_api_key"
    const val KEY_GROQ = "groq_api_key"
    const val KEY_GROK = "grok_api_key"
    const val KEY_MISTRAL = "mistral_api_key"
    const val KEY_GITHUB = "github_token"

    // Older builds used different prefs files / key names; migrate them once on read.
    private val LEGACY_FILES = arrayOf("ultron_api_keys", "ultron_keys", "api_keys", "ultron_settings")
    private val LEGACY_GROQ_KEYS = arrayOf("groq_api_key", "groq_key", "gsk_key")
    private val LEGACY_GEMINI_KEYS = arrayOf("gemini_api_key", "api_key", "gemini_key")
    private val LEGACY_GROK_KEYS = arrayOf("grok_api_key", "grok_key", "xai_key")
    private val LEGACY_MISTRAL_KEYS = arrayOf("mistral_api_key", "mistral_key")

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private fun read(context: Context, key: String, legacyKeys: Array<String>): String {
        val current = prefs(context).getString(key, "")?.trim().orEmpty()
        if (current.isNotBlank()) return current
        for (file in LEGACY_FILES) {
            val p = context.getSharedPreferences(file, Context.MODE_PRIVATE)
            for (legacy in legacyKeys) {
                val found = p.getString(legacy, "")?.trim().orEmpty()
                if (found.isNotBlank()) {
                    prefs(context).edit().putString(key, found).apply()
                    return found
                }
            }
        }
        return ""
    }

    private fun write(context: Context, key: String, value: String) {
        prefs(context).edit().putString(key, value.trim()).apply()
    }

    fun getGroqKey(context: Context): String = read(context, KEY_GROQ, LEGACY_GROQ_KEYS)
    fun setGroqKey(context: Context, value: String) = write(context, KEY_GROQ, value)

    fun getGeminiKey(context: Context): String = read(context, KEY_GEMINI, LEGACY_GEMINI_KEYS)
    fun setGeminiKey(context: Context, value: String) = write(context, KEY_GEMINI, value)

    fun getGrokKey(context: Context): String = read(context, KEY_GROK, LEGACY_GROK_KEYS)
    fun setGrokKey(context: Context, value: String) = write(context, KEY_GROK, value)

    fun getMistralKey(context: Context): String = read(context, KEY_MISTRAL, LEGACY_MISTRAL_KEYS)
    fun setMistralKey(context: Context, value: String) = write(context, KEY_MISTRAL, value)

    fun getGitHubToken(context: Context): String = read(context, KEY_GITHUB, arrayOf("github_token", "gh_token"))
    fun setGitHubToken(context: Context, value: String) = write(context, KEY_GITHUB, value)
}
