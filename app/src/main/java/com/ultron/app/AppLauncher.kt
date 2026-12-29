package com.ultron.app

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

/**
 * 1. AppLauncher - scans launchable installed apps and opens ANY app by name,
 * alias or package (e.g. "BGMI kholo", "WhatsApp open karo", "yt kholo").
 * Uses launcher intent query with Play-safe <queries> in the manifest.
 */
class AppLauncher(private val context: Context) {

    data class AppInfo(val name: String, val packageName: String)

    private val ALIASES = mapOf(
        "bgmi" to "battlegrounds",
        "pubg" to "battlegrounds",
        "battlegrounds mobile india" to "battlegrounds",
        "yt" to "youtube",
        "insta" to "instagram",
        "wp" to "whatsapp",
        "wa" to "whatsapp",
        "whats app" to "whatsapp",
        "whatsapp messenger" to "whatsapp",
        "fb" to "facebook",
        "phone pe" to "phonepe",
        "g pay" to "gpay",
        "google pay" to "gpay",
        "google maps" to "maps",
        // Hindi / Hinglish app names spoken via hi-IN SpeechRecognizer
        "इंस्टाग्राम" to "instagram",
        "इन्स्टाग्राम" to "instagram",
        "इंस्टा" to "instagram",
        "व्हाट्सएप" to "whatsapp",
        "व्हाट्सएप्प" to "whatsapp",
        "व्हाट्स अप" to "whatsapp",
        "यूट्यूब" to "youtube",
        "यू ट्यूब" to "youtube",
        "फेसबुक" to "facebook",
        "जीमेल" to "gmail",
        "गूगल मैप्स" to "maps",
        "कैमरा" to "camera",
        "फ़ोन" to "phone",
        "फोन" to "phone"
    )

    private val FILLER = Regex(
        "\\b(ko|ka|ki|ke|app|application|browser|mobile|game|the|please|zara|mujhe|mera|bhai|ultron|open|kholo|khol|karo|chalu|chalao|launch|start|do)\\b"
    )

    fun getAllInstalledApps(): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val apps = resolves
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
        if (apps.isNotEmpty()) return apps

        // Fallback: installed third-party apps exposing a launcher intent.
        return try {
            val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
            infos.filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
                .mapNotNull { info ->
                    pm.getLaunchIntentForPackage(info.packageName) ?: return@mapNotNull null
                    AppInfo(info.loadLabel(pm).toString(), info.packageName)
                }
                .distinctBy { it.packageName }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun cleanName(raw: String): String =
        raw.trim().lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\u0900-\\u097f ]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun candidates(raw: String): List<String> {
        val q = cleanName(raw)
        if (q.isEmpty()) return emptyList()
        val out = linkedSetOf<String>()
        fun add(term: String) {
            val t = term.trim()
            if (t.isNotBlank()) {
                out.add(t)
                out.add(t.replace(" ", ""))
            }
        }
        add(q)
        ALIASES[q]?.let { add(it) }
        val words = q.split(" ")
        val replaced = words.map { ALIASES[it] ?: it }.joinToString(" ")
        if (replaced != q) add(replaced)
        val stripped = FILLER.replace(replaced, " ").replace(Regex("\\s+"), " ").trim()
        if (stripped.isNotBlank()) add(stripped)
        return out.toList()
    }

    private fun matchScore(app: AppInfo, terms: List<String>): Int {
        val name = cleanName(app.name)
        val compact = name.replace(" ", "")
        val pkg = app.packageName.lowercase(Locale.ROOT)
        var best = 0
        for (t in terms) {
            best = maxOf(best, when {
                name == t || pkg == t -> 100
                compact == t -> 95
                name.startsWith(t) || compact.startsWith(t) -> 80
                name.contains(t) || compact.contains(t) -> 60
                pkg.contains(t) -> 40
                else -> 0
            })
        }
        return best
    }

    fun openApp(query: String): String {
        val raw = query.trim()
        if (raw.isEmpty()) return "App ka naam batao bhai."
        val terms = candidates(raw)
        if (terms.isEmpty()) return "App ka naam batao bhai."
        val matched = getAllInstalledApps()
            .map { it to matchScore(it, terms) }
            .filter { it.second >= 40 }
            .maxByOrNull { it.second }?.first
            ?: return "'$query' naam ka koi app phone me nahi mila."

        val launchIntent = context.packageManager.getLaunchIntentForPackage(matched.packageName)
            ?: return "${matched.name} ko open nahi kiya ja saka."
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            "Opening ${matched.name}..."
        } catch (e: Exception) {
            "${matched.name} open karte waqt error: ${e.message}"
        }
    }

    fun findApps(query: String): List<AppInfo> {
        val terms = candidates(query)
        if (terms.isEmpty()) return emptyList()
        return getAllInstalledApps().filter { matchScore(it, terms) >= 40 }
    }
}
