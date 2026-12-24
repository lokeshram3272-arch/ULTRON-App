package com.ultron.app

import android.content.Context
import org.json.JSONArray

/**
 * Smart long-term memory: stores up to 30 user facts as a JSON array of strings
 * in SharedPreferences "ultron_memory" (key "facts").
 */
class UltronMemory(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun saveFact(fact: String): Boolean {
        val clean = fact.trim().replace(Regex("\\s+"), " ")
        if (clean.isBlank()) return false
        val updated = (getFacts().filterNot { it.equals(clean, ignoreCase = true) } + clean)
            .takeLast(MAX_FACTS)
        prefs.edit().putString(KEY_FACTS, JSONArray(updated).toString()).apply()
        return true
    }

    fun getFacts(): List<String> {
        val raw = prefs.getString(KEY_FACTS, "[]").orEmpty()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun clearFacts() {
        prefs.edit().remove(KEY_FACTS).apply()
    }

    fun factsSummary(): String = getFacts().joinToString("; ")

    companion object {
        const val PREFS = "ultron_memory"
        const val KEY_FACTS = "facts"
        const val MAX_FACTS = 30
    }
}
