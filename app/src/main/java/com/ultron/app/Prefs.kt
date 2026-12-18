package com.ultron.app

import android.content.Context

object Prefs {
    private const val FILE = "ultron_prefs"
    private const val KEY_API = "gemini_api_key"
    private const val KEY_VOICE_FEMALE = "voice_female"
    private const val KEY_MEMORY = "ultron_memory"
    private const val KEY_MODE = "ultron_mode"
    private const val KEY_TTS_CLOUD_KEY = "tts_cloud_key"
    private const val KEY_TTS_CLOUD_PROVIDER = "tts_cloud_provider" // none|openai|elevenlabs|gemini

    fun getApiKey(context: Context): String {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_API, "")?.trim().orEmpty()
    }

    fun setApiKey(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_API, value.trim()).apply()
    }

    fun isFemaleVoice(context: Context): Boolean {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_VOICE_FEMALE, false)
    }

    fun setFemaleVoice(context: Context, female: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_VOICE_FEMALE, female).apply()
    }

    fun getMemory(context: Context): String {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_MEMORY, "")?.trim().orEmpty()
    }

    fun setMemory(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_MEMORY, value.trim().take(2000)).apply()
    }

    fun getMode(context: Context): String {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_MODE, "normal")?.trim().orEmpty().ifEmpty { "normal" }
    }

    fun setMode(context: Context, mode: String) {
        val safe = if (mode in arrayOf("normal", "serious", "friendly")) mode else "normal"
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_MODE, safe).apply()
    }

    fun getTtsCloudKey(context: Context): String {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_TTS_CLOUD_KEY, "")?.trim().orEmpty()
    }

    fun setTtsCloudKey(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_TTS_CLOUD_KEY, value.trim()).apply()
    }

    fun getTtsCloudProvider(context: Context): String {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_TTS_CLOUD_PROVIDER, "none")?.trim().orEmpty().ifEmpty { "none" }
    }

    fun setTtsCloudProvider(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().putString(KEY_TTS_CLOUD_PROVIDER, value.trim().ifEmpty { "none" }).apply()
    }
}
