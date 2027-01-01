package com.aether.app

import android.content.Context

/**
 * Permanent SharedPreferences storage for Aether API keys and voice settings.
 * Supports one-time seeding from MainActivity default constants without overwriting user edits.
 */
object AetherPrefs {

    private const val PREFS_NAME = "aether_prefs"
    private const val KEY_GEMINI_API = "gemini_api_key"
    private const val KEY_ELEVENLABS_API = "elevenlabs_api_key"
    private const val KEY_VOICE_ID = "elevenlabs_voice_id"

    private const val KEY_SEEDED_GEMINI = "seeded_default_gemini"
    private const val KEY_SEEDED_ELEVEN = "seeded_default_eleven"
    private const val KEY_SEEDED_VOICE = "seeded_default_voice"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Persists non-placeholder default constants into SharedPreferences once per default value
     * so pre-filled build constants work immediately without repeated prompts on app restart.
     */
    fun seedDefaultsIfProvided(
        context: Context,
        defaultGeminiKey: String,
        defaultElevenLabsKey: String,
        defaultVoiceId: String
    ) {
        val p = prefs(context)
        val editor = p.edit()
        var changed = false

        changed = seedSingle(p, editor, KEY_GEMINI_API, KEY_SEEDED_GEMINI, defaultGeminiKey) || changed
        changed = seedSingle(p, editor, KEY_ELEVENLABS_API, KEY_SEEDED_ELEVEN, defaultElevenLabsKey) || changed
        changed = seedSingle(p, editor, KEY_VOICE_ID, KEY_SEEDED_VOICE, defaultVoiceId) || changed

        if (changed) {
            editor.commit()
        }
    }

    private fun seedSingle(
        prefs: android.content.SharedPreferences,
        editor: android.content.SharedPreferences.Editor,
        valueKey: String,
        seededKey: String,
        candidateDefault: String
    ): Boolean {
        val clean = sanitize(candidateDefault)
        if (clean.isBlank()) return false

        val lastSeeded = prefs.getString(seededKey, "").orEmpty()
        val currentStored = prefs.getString(valueKey, "").orEmpty()
        if (clean != lastSeeded || (currentStored.isBlank() && lastSeeded.isBlank())) {
            editor.putString(valueKey, clean)
            editor.putString(seededKey, clean)
            return true
        }
        return false
    }

    private fun sanitize(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("PASTE_", ignoreCase = true)) "" else trimmed
    }

    fun getGeminiKey(context: Context): String =
        prefs(context).getString(KEY_GEMINI_API, "")?.trim().orEmpty()

    fun getElevenLabsKey(context: Context): String =
        prefs(context).getString(KEY_ELEVENLABS_API, "")?.trim().orEmpty()

    fun getVoiceId(context: Context): String =
        prefs(context).getString(KEY_VOICE_ID, "")?.trim().orEmpty()

    fun saveAll(context: Context, geminiKey: String, elevenLabsKey: String, voiceId: String) {
        prefs(context).edit()
            .putString(KEY_GEMINI_API, sanitize(geminiKey))
            .putString(KEY_ELEVENLABS_API, sanitize(elevenLabsKey))
            .putString(KEY_VOICE_ID, sanitize(voiceId))
            .commit()
    }

    fun clearAll(context: Context) {
        prefs(context).edit()
            .remove(KEY_GEMINI_API)
            .remove(KEY_ELEVENLABS_API)
            .remove(KEY_VOICE_ID)
            .commit()
    }

    fun hasGeminiKey(context: Context): Boolean = getGeminiKey(context).isNotBlank()

    fun hasElevenLabsConfig(context: Context): Boolean =
        getElevenLabsKey(context).isNotBlank() && getVoiceId(context).isNotBlank()

    fun maskValue(value: String): String {
        val clean = value.trim()
        if (clean.isBlank()) return "Not set"
        return if (clean.length <= 8) {
            "••••${clean.takeLast(2)}"
        } else {
            "${clean.take(4)}••••${clean.takeLast(4)}"
        }
    }
}
