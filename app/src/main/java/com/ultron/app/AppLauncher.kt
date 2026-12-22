package com.ultron.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import java.util.Locale

/**
 * 1. AppLauncher - scans and opens any installed app by name or package.
 * Uses launcher intent query (Play-safe with <queries> in manifest).
 */
class AppLauncher(private val context: Context) {

    data class AppInfo(val name: String, val packageName: String)

    fun getAllInstalledApps(): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolves
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.packageName }
            .sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    fun openApp(query: String): String {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return "App ka naam batao bhai."
        val apps = getAllInstalledApps()
        val matched = apps.firstOrNull { it.name.lowercase(Locale.ROOT) == q }
            ?: apps.firstOrNull { it.name.lowercase(Locale.ROOT).contains(q) }
            ?: apps.firstOrNull { it.packageName.lowercase(Locale.ROOT).contains(q) }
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
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        return getAllInstalledApps().filter {
            it.name.lowercase(Locale.ROOT).contains(q) || it.packageName.lowercase(Locale.ROOT).contains(q)
        }
    }
}
