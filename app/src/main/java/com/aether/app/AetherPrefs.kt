package com.aether.app

import android.content.Context

/**
 * SharedPreferences storage for Aether configuration, including the user's Gemini API key.
 */
object AetherPrefs {

    private const val PREFS_NAME = "aether_prefs"
    private const val KEY_GEMINI_API = "gemini_api_key"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getApiKey(context: Context): String =
        prefs(context).getString(KEY_GEMINI_API, "")?.trim().orEmpty()

    fun setApiKey(context: Context, key: String) {
        prefs(context).edit().putString(KEY_GEMINI_API, key.trim()).apply()
    }

    fun clearApiKey(context: Context) {
        prefs(context).edit().remove(KEY_GEMINI_API).apply()
    }

    fun hasApiKey(context: Context): Boolean = getApiKey(context).isNotBlank()

    fun maskedKey(context: Context): String {
        val key = getApiKey(context)
        if (key.isBlank()) return ""
        return if (key.length <= 8) {
            "••••${key.takeLast(2)}"
        } else {
            "${key.take(4)}••••${key.takeLast(4)}"
        }
    }
}
