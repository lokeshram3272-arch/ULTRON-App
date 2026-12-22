package com.ultron.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 3. MemoryManager - local JSON/SharedPreferences memory for notes and user facts.
 */
class MemoryManager(context: Context) {

    data class MemoryItem(
        val key: String,
        val value: String,
        val createdAt: String
    )

    private val prefs = context.getSharedPreferences("ultron_memory", Context.MODE_PRIVATE)

    fun remember(key: String, value: String): String {
        val k = key.trim()
        val v = value.trim()
        if (k.isEmpty() || v.isEmpty()) return "Key aur value dono chahiye."
        val items = loadAll().toMutableList()
        val now = nowIso()
        val idx = items.indexOfFirst { it.key.equals(k, ignoreCase = true) }
        if (idx >= 0) items[idx] = MemoryItem(k, v, now) else items.add(MemoryItem(k, v, now))
        saveAll(items)
        return "Yaad rakh liya: $k = $v"
    }

    fun recall(key: String): String {
        val k = key.trim()
        if (k.isEmpty()) return "Kya yaad karna hai?"
        val items = loadAll()
        val exact = items.firstOrNull { it.key.equals(k, ignoreCase = true) }
        if (exact != null) return "${exact.key}: ${exact.value}"
        val matches = items.filter { it.key.contains(k, ignoreCase = true) || it.value.contains(k, ignoreCase = true) }
        if (matches.isEmpty()) return "'$k' ke liye koi memory nahi mili."
        return matches.joinToString("\n") { "${it.key}: ${it.value}" }
    }

    fun forget(key: String): String {
        val k = key.trim()
        val items = loadAll().toMutableList()
        val removed = items.removeAll { it.key.equals(k, ignoreCase = true) }
        saveAll(items)
        return if (removed) "Bhool gaya: $k" else "'$k' naam ki memory nahi thi."
    }

    fun listKeys(): List<String> = loadAll().map { it.key }

    fun listAll(): List<MemoryItem> = loadAll()

    fun clearAll(): String {
        prefs.edit().remove("items").apply()
        return "Saari memory clear."
    }

    private fun loadAll(): List<MemoryItem> {
        val raw = prefs.getString("items", "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                MemoryItem(
                    key = o.optString("key"),
                    value = o.optString("value"),
                    createdAt = o.optString("createdAt")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAll(items: List<MemoryItem>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().apply {
                put("key", it.key)
                put("value", it.value)
                put("createdAt", it.createdAt)
            })
        }
        prefs.edit().putString("items", arr.toString()).apply()
    }

    private fun nowIso(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
