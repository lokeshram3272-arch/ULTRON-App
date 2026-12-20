package com.ultron.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Shared command engine used by MainActivity and the background listening
 * service. Local commands work offline; anything else goes through Gemini.
 */
object UltronBrain {

    private data class AppInfo(val label: String, val packageName: String)

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Runs a command and speaks the final reply. Safe to call from the UI or
     * from the foreground service.
     */
    fun handle(
        context: Context,
        text: String,
        history: MutableList<Pair<String, String>>? = null,
        onLog: ((String) -> Unit)? = null,
        onStatus: ((String) -> Unit)? = null
    ) {
        val command = text.trim()
        if (command.isEmpty()) return
        val appContext = context.applicationContext

        log(onLog, "You: $command")
        status(onStatus, "Thinking...")

        val local = localIntent(command)
        if (local != null) {
            mainHandler.post {
                finish(appContext, local, command, history, onLog, onStatus)
            }
            return
        }

        thread {
            val action = try {
                val snapshot = history?.toList().orEmpty()
                GeminiClient.ask(
                    apiKey = Prefs.getApiKey(appContext),
                    userText = command,
                    history = snapshot,
                    onLog = { line -> log(onLog, line) },
                    memoryContext = "mode=" + Prefs.getMode(appContext) +
                        ". memory=" + Prefs.getMemory(appContext).take(600)
                )
            } catch (e: Exception) {
                UltronAction(intent = "chat", reply = "Error aaya: ${e.message?.take(120).orEmpty()}")
            }
            mainHandler.post {
                finish(appContext, action, command, history, onLog, onStatus)
            }
        }
    }

    private fun finish(
        context: Context,
        action: UltronAction,
        original: String,
        history: MutableList<Pair<String, String>>?,
        onLog: ((String) -> Unit)?,
        onStatus: ((String) -> Unit)?
    ) {
        val reply = try {
            executeAction(context, action, original, onLog, onStatus)
        } catch (e: Exception) {
            "Command chalane me error: ${e.message?.take(120).orEmpty()}"
        }
        val finalReply = reply.ifBlank { action.reply.ifBlank { "Done." } }

        if (history != null) {
            history.add("user" to original)
            history.add("model" to finalReply)
            while (history.size > 40) history.removeAt(0)
        }
        log(onLog, "Ultron: $finalReply")
        status(onStatus, "Ready")
        UltronTts.speak(finalReply)
    }

    // ---------- Local intents ----------
    private fun localIntent(text: String): UltronAction? {
        val t = text.lowercase(Locale.getDefault()).trim()
        if (t.isEmpty()) return null

        if (t.contains("female") && (t.contains("voice") || t.contains("awaaz") || t.contains("आवाज"))) {
            return UltronAction(intent = "voice_female", reply = "Theek hai, female voice on kar di.")
        }
        if (t.contains("male") && (t.contains("voice") || t.contains("awaaz") || t.contains("आवाज"))) {
            return UltronAction(intent = "voice_male", reply = "Theek hai, male voice on kar di.")
        }

        if (t.contains("youtube")) {
            if (t.contains("play") || t.contains("bajao") || t.contains("chalao") ||
                t.contains("pehla video") || t.contains("first video")
            ) {
                return UltronAction(
                    intent = "multi_step",
                    query = extractYoutubeQuery(text),
                    reply = "YouTube par search karke pehla video play kar raha hoon."
                )
            }
            if (t.contains("search") || t.contains("dikhao") || t.contains("khojo")) {
                return UltronAction(
                    intent = "youtube_search",
                    query = extractYoutubeQuery(text),
                    reply = "YouTube par search kar raha hoon."
                )
            }
            return UltronAction(intent = "open_app", app = "YouTube", reply = "YouTube khol raha hoon.")
        }

        if (t.contains("spotify")) {
            return UltronAction(
                intent = "spotify_search",
                query = extractSimpleQuery(text, "spotify"),
                reply = "Spotify par search kar raha hoon."
            )
        }

        if (t.startsWith("remember ") || t.startsWith("yaad rakho ") || t.contains("yaad rakh")) {
            val value = text.replace(Regex("^(remember|yaad rakho)\\s+", RegexOption.IGNORE_CASE), "").trim()
            return UltronAction(
                intent = "remember",
                memoryValue = value.ifEmpty { text },
                reply = "Yaad rakh liya."
            )
        }

        if (t.contains("serious") && t.contains("mode")) {
            return UltronAction(intent = "set_mode", mode = "serious", reply = "Serious mode on.")
        }
        if ((t.contains("friendly") && t.contains("mode")) || t.contains("dost mode")) {
            return UltronAction(intent = "set_mode", mode = "friendly", reply = "Friendly mode on.")
        }
        if (t.contains("normal mode")) {
            return UltronAction(intent = "set_mode", mode = "normal", reply = "Normal mode on.")
        }

        if ((t.contains("wifi") || t.contains("wi-fi")) && wantsSettings(t)) {
            return UltronAction(intent = "quick_settings", settingsPanel = "wifi", reply = "WiFi settings khol raha hoon.")
        }
        if (t.contains("bluetooth") && wantsSettings(t)) {
            return UltronAction(intent = "quick_settings", settingsPanel = "bluetooth", reply = "Bluetooth settings khol raha hoon.")
        }
        if ((t.contains("location") || t.contains("gps")) && wantsSettings(t)) {
            return UltronAction(intent = "quick_settings", settingsPanel = "location", reply = "Location settings khol raha hoon.")
        }
        if (t.contains("hotspot") && wantsSettings(t)) {
            return UltronAction(intent = "quick_settings", settingsPanel = "hotspot", reply = "Hotspot settings khol raha hoon.")
        }
        if (t.contains("airplane")) {
            return UltronAction(intent = "quick_settings", settingsPanel = "airplane", reply = "Airplane settings khol raha hoon.")
        }
        if (t.contains("accessibility") && wantsSettings(t)) {
            return UltronAction(intent = "quick_settings", settingsPanel = "accessibility", reply = "Accessibility settings khol raha hoon.")
        }

        if (t.contains("read screen") || t.contains("screen read") ||
            t.contains("kya dikh raha") || t.contains("screen par kya")
        ) {
            return UltronAction(intent = "read_screen", reply = "Screen read kar raha hoon.")
        }
        if (t.contains("first video") || t.contains("pehla video")) {
            return UltronAction(intent = "tap_node", query = "first video", reply = "Pehla video play kar raha hoon.")
        }
        if (t.startsWith("type ") || t.startsWith("likho ")) {
            val value = text.replace(Regex("^(type|likho)\\s+", RegexOption.IGNORE_CASE), "").trim()
            if (value.isNotEmpty()) return UltronAction(intent = "type_text", message = value, reply = "Text type kar raha hoon.")
        }

        if (isBackCommand(t)) {
            return UltronAction(intent = "back", reply = "Back ja raha hoon.")
        }
        if (isHomeCommand(t)) {
            return UltronAction(intent = "home", reply = "Home screen par ja raha hoon.")
        }
        if (t.contains("recent") || t.contains("recents") || t.contains("last apps")) {
            return UltronAction(intent = "recents", reply = "Recent apps khol raha hoon.")
        }
        if (t.contains("neeche scroll") || t.contains("niche scroll") || t == "scroll down" || t == "neeche") {
            return UltronAction(intent = "scroll", direction = "down", reply = "Neeche scroll kar raha hoon.")
        }
        if (t.contains("upar scroll") || t == "scroll up" || t == "upar") {
            return UltronAction(intent = "scroll", direction = "up", reply = "Upar scroll kar raha hoon.")
        }

        if (t.contains("torch") || t.contains("flashlight") || t.contains("flash")) {
            val on = t.contains("on") || t.contains("chalu") || t.contains("jala") || t.contains("on karo")
            return UltronAction(intent = "torch", on = on, reply = if (on) "Torch on kar raha hoon." else "Torch off kar raha hoon.")
        }

        if (t.contains("volume") || t.contains("awaz") || t.contains("आवाज़")) {
            return when {
                t.contains("mute") || t.contains("silent") ->
                    UltronAction(intent = "volume", volumeAction = "set", volumeLevel = 0, reply = "Mute kar raha hoon.")
                t.contains("max") || t.contains("full") ->
                    UltronAction(intent = "volume", volumeAction = "set", volumeLevel = 15, reply = "Volume full kar raha hoon.")
                t.contains("up") || t.contains("badha") || t.contains("zyada") ->
                    UltronAction(intent = "volume", volumeAction = "up", reply = "Volume badha raha hoon.")
                t.contains("down") || t.contains("kam") || t.contains("ghata") ->
                    UltronAction(intent = "volume", volumeAction = "down", reply = "Volume kam kar raha hoon.")
                else -> UltronAction(intent = "volume", volumeAction = "get", reply = "Volume check kar raha hoon.")
            }
        }

        if (t.contains("battery") || t.contains("charge")) {
            return UltronAction(intent = "battery", reply = "Battery status check kar raha hoon.")
        }
        if (t.contains("lock screen") || t.contains("phone lock") || t == "lock") {
            return UltronAction(intent = "lock_screen", reply = "Screen lock kar raha hoon.")
        }

        if (t.contains("whatsapp")) {
            val phone = Regex("(\\+?\\d[\\d\\s-]{8,}\\d)").find(text)?.groupValues?.get(1).orEmpty()
            val msg = Regex("(?:message|msg)\\s*[:\\-]\\s*(.+)$", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.get(1)?.trim().orEmpty()
            return UltronAction(intent = "whatsapp_msg", phone = phone, message = msg, reply = "WhatsApp khol raha hoon.")
        }

        if (t.contains("play store") || t.contains("playstore")) {
            val q = extractSimpleQuery(text, "play store").ifBlank { text }
            return if (t.contains("install") || t.contains("download")) {
                UltronAction(intent = "playstore_install", query = q, reply = "Play Store me search kar raha hoon.")
            } else {
                UltronAction(intent = "playstore_search", query = q, reply = "Play Store me search kar raha hoon.")
            }
        }

        if (t.contains("research") || t.contains("news") || t.contains("khabar") || t.contains("internet par")) {
            return UltronAction(intent = "web_research", query = text, reply = "Web results khol raha hoon.")
        }

        Regex("""(?:open|kholo|launch|chalao)\s+(.+)""").find(t)?.let { match ->
            val app = match.groupValues[1].trim()
            if (app.isNotEmpty()) {
                return UltronAction(intent = "open_app", app = app, reply = "$app khol raha hoon.")
            }
        }

        return null
    }

    private fun wantsSettings(t: String): Boolean {
        return t.contains("setting") || t.contains("kholo") || t.contains("open") || t.contains("karo")
    }

    private fun isHomeCommand(t: String): Boolean {
        return t == "home" || t.contains("go home") || t.contains("home jao") ||
            t.contains("home screen") || t.contains("home par jao") || t.contains("home pe jao") ||
            t.contains("ghar jao") || t.contains("ghar screen") || t.contains("main screen") ||
            t.contains("होम स्क्रीन") || t.contains("होम पर जाओ") || t.contains("होम जाओ")
    }

    private fun isBackCommand(t: String): Boolean {
        return t == "back" || t.contains("go back") || t.contains("back jao") ||
            t.contains("peeche") || t.contains("wapas") || t.contains("पीछे जाओ") || t.contains("पीछे")
    }

    // ---------- Action execution ----------
    private fun executeAction(
        context: Context,
        action: UltronAction,
        original: String,
        onLog: ((String) -> Unit)?,
        onStatus: ((String) -> Unit)?
    ): String {
        return when (action.intent.lowercase(Locale.getDefault())) {
            "voice_female" -> {
                UltronTts.setFemaleVoice(context, true)
                "Female voice active."
            }
            "voice_male" -> {
                UltronTts.setFemaleVoice(context, false)
                "Male voice active."
            }
            "open_app" -> openAnyApp(context, action.app.ifBlank { original })
            "youtube_search" -> {
                val q = action.query.ifBlank { extractYoutubeQuery(original) }
                if (wantsPlay(original)) openYouTubeAndPlay(context, q, onLog) else openYouTubeSearch(context, q)
            }
            "spotify_search" -> openSpotifySearch(context, action.query.ifBlank { original })
            "whatsapp_msg" -> openWhatsApp(context, action.phone, action.message)
            "playstore_search" -> openPlayStoreSearch(context, action.query.ifBlank { original })
            "playstore_install" -> openPlayStoreInstall(context, action.query.ifBlank { original }, onLog)
            "web_research" -> openWeb(context, action.query.ifBlank { original })
            "torch" -> toggleTorch(context, action.on ?: (original.contains("on", true) || original.contains("chalu", true)))
            "volume" -> handleVolume(context, action)
            "lock_screen" -> accessibilityAction("lock", onLog)
            "back" -> accessibilityAction("back", onLog)
            "home" -> accessibilityAction("home", onLog)
            "recents" -> accessibilityAction("recents", onLog)
            "read_screen" -> readScreen(onLog)
            "type_text" -> typeText(action.message.ifBlank { extractTypeText(original) }, onLog)
            "tap_node" -> tapNode(action.query.ifBlank { original }, onLog)
            "tap" -> tap(context, action.x, action.y, onLog)
            "scroll" -> scroll(action.direction.ifBlank { "down" }, onLog)
            "remember" -> remember(context, action.memoryValue, original)
            "set_mode" -> setMode(context, action.mode)
            "quick_settings" -> openSettingsPanel(context, action.settingsPanel)
            "battery" -> batteryStatus(context)
            "multi_step" -> runMultiStep(context, original, onLog, onStatus)
            "chat" -> action.reply.ifBlank { "Haan, main sun raha hoon." }
            else -> action.reply.ifBlank { "Command samajh nahi aaya." }
        }
    }

    private fun wantsPlay(text: String): Boolean {
        val t = text.lowercase(Locale.getDefault())
        return t.contains("play") || t.contains("bajao") || t.contains("chalao") ||
            t.contains("first video") || t.contains("pehla video") || t.contains("video")
    }

    // ---------- Installed apps ----------
    private fun indexedApps(context: Context): List<AppInfo> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0).mapNotNull { info ->
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            val pkg = info.activityInfo?.packageName?.trim().orEmpty()
            if (label.isEmpty() || pkg.isEmpty()) null else AppInfo(label, pkg)
        }.distinctBy { it.packageName }
    }

    private fun normalize(value: String): String {
        return value.lowercase(Locale.getDefault())
            .replace(Regex("[^a-z0-9\\u0900-\\u097F\\u0B80-\\u0BFF ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun fuzzyScore(query: String, candidate: String): Int {
        val q = normalize(query)
        val c = normalize(candidate)
        if (q.isEmpty() || c.isEmpty()) return 0
        if (q == c) return 100
        if (c.contains(q) || q.contains(c)) return 92
        val qTokens = q.split(" ").filter { it.length > 1 }.toSet()
        val cTokens = c.split(" ").filter { it.length > 1 }.toSet()
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0
        val inter = qTokens.intersect(cTokens).size
        val union = qTokens.union(cTokens).size
        val base = if (union == 0) 0 else inter * 100 / union
        return minOf(99, base + if (c.startsWith(q) || q.startsWith(c)) 15 else 0)
    }

    private fun findApp(context: Context, requested: String): AppInfo? {
        val q = requested.replace(Regex("""^(open|kholo|launch|chalao)\s+""", RegexOption.IGNORE_CASE), "").trim()
        if (q.isEmpty()) return null
        val aliases = mapOf(
            "yt" to "youtube", "you tube" to "youtube", "insta" to "instagram",
            "ig" to "instagram", "wp" to "whatsapp", "wa" to "whatsapp",
            "tg" to "telegram", "playstore" to "play store", "gpay" to "google pay",
            "maps" to "google maps"
        )
        val wanted = aliases[normalize(q)] ?: normalize(q)
        var best: AppInfo? = null
        var bestScore = 0
        for (app in indexedApps(context)) {
            val last = app.packageName.substringAfterLast('.')
            val score = maxOf(fuzzyScore(wanted, app.label), fuzzyScore(wanted, last))
            if (score > bestScore) {
                bestScore = score
                best = app
            }
        }
        return if (best != null && bestScore >= 40) best else null
    }

    private fun openAnyApp(context: Context, requested: String): String {
        val q = requested.replace(Regex("""^(open|kholo|launch|chalao)\s+""", RegexOption.IGNORE_CASE), "").trim()
        if (q.isEmpty()) return "Kaunsa app kholna hai?"
        if (UltronAccessibilityService.isBlockedPackage(q)) return "Sensitive app automation blocklist me hai."
        val app = findApp(context, q) ?: return "Mujhe '$q' app nahi mila."
        val launch = context.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return "${app.label} launch intent nahi mila."
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(launch)
            "${app.label} khol raha hoon."
        } catch (e: Exception) {
            "App open nahi ho paya: ${e.message?.take(100).orEmpty()}"
        }
    }

    // ---------- YouTube / web ----------
    private fun extractYoutubeQuery(text: String): String {
        val patterns = listOf(
            Regex("""(?i)(?:youtube\s+(?:pe|par|me|mein)?\s*)(.+?)(?:\s+(?:search|karo|kar do|dikhao|play|chalao|bajao|chala do|baja do))?$"""),
            Regex("""(?i)(?:search|play|chalao|bajao)\s+(.+?)\s+(?:on\s+youtube|youtube\s+par)$""")
        )
        for (pattern in patterns) {
            val match = pattern.find(text.trim())
            if (match != null) {
                val q = match.groupValues[1]
                    .replace(Regex("""(?i)\b(search|karo|kar do|dikhao|play|chalao|bajao|chala do|baja do|video|song|gaana)\b"""), " ")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                if (q.isNotEmpty() && !q.equals("youtube", true)) return q
            }
        }
        return text.replace(Regex("""(?i)youtube|search|karo|kar do|dikhao|play|chalao|bajao|pe|par|video"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun extractSimpleQuery(text: String, keyword: String): String {
        return text.replace(Regex("""(?i)${Regex.escape(keyword)}"""), " ")
            .replace(Regex("""(?i)\b(search|play|bajao|chalao|karo|kar do|dikhao|video|song|gaana)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun openYouTubeSearch(context: Context, rawQuery: String): String {
        val q = extractYoutubeQuery(rawQuery).ifBlank { rawQuery.trim() }
        if (q.isEmpty()) return "YouTube par kya search karna hai?"
        val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))
        val youtube = Intent(Intent.ACTION_VIEW, uri)
            .setPackage("com.google.android.youtube")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(youtube)
            "YouTube par '$q' search kar raha hoon."
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "YouTube browser me '$q' search kar raha hoon."
            } catch (e: Exception) {
                "YouTube open nahi ho paya: ${e.message?.take(100).orEmpty()}"
            }
        }
    }

    private fun openYouTubeAndPlay(
        context: Context,
        rawQuery: String,
        onLog: ((String) -> Unit)?
    ): String {
        val q = extractYoutubeQuery(rawQuery).ifBlank { rawQuery.trim() }
        if (q.isEmpty()) return "YouTube par kya chalana hai?"
        val opened = openYouTubeSearch(context, q)
        val svc = UltronAccessibilityService.instance
            ?: return "$opened Accessibility ON karo to pehla video auto-play kar dunga."
        thread {
            try {
                Thread.sleep(2200)
                var tapped = svc.clickNodeByText("first video", 0) || svc.clickNodeByText(q, 0)
                if (!tapped) {
                    val candidate = svc.snapshotElementsList(40).firstOrNull { element ->
                        element.clickable && element.centerY > 250 && element.label.isNotBlank() &&
                            !element.label.equals("search", true) &&
                            !element.label.equals("home", true) &&
                            !element.label.equals("shorts", true)
                    }
                    if (candidate != null) tapped = svc.tapNormalized(candidate.centerX, candidate.centerY).ok
                }
                val message = if (tapped) "'$q' ka pehla video play kar raha hoon."
                else "Search results khul gaye, pehla video auto-tap nahi hua."
                mainHandler.post {
                    log(onLog, "Ultron: $message")
                    UltronTts.speak(message)
                }
            } catch (_: Exception) {
            }
        }
        return "$opened Pehla video dhundh raha hoon."
    }

    private fun openSpotifySearch(context: Context, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "Spotify par kya play karna hai?"
        val deepLink = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(q)))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(deepLink)
            "Spotify par '$q' search kar raha hoon."
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/" + Uri.encode(q)))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                "Spotify web me khol raha hoon."
            } catch (e: Exception) {
                "Spotify open nahi ho paya: ${e.message?.take(100).orEmpty()}"
            }
        }
    }

    private fun openWhatsApp(context: Context, phone: String, message: String): String {
        val clean = phone.filter { it.isDigit() || it == '+' }.replace("+", "")
        val uri = if (clean.isNotEmpty()) {
            Uri.parse("https://api.whatsapp.com/send?phone=$clean&text=" + Uri.encode(message))
        } else {
            Uri.parse("https://api.whatsapp.com/send?text=" + Uri.encode(message))
        }
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .setPackage("com.whatsapp")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            if (clean.isNotEmpty()) "WhatsApp chat khol raha hoon." else "WhatsApp khol raha hoon."
        } catch (e: Exception) {
            "WhatsApp open nahi ho paya: ${e.message?.take(100).orEmpty()}"
        }
    }

    private fun openPlayStoreSearch(context: Context, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "Play Store par kya search karna hai?"
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=" + Uri.encode(q) + "&c=apps"))
            .setPackage("com.android.vending")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(market)
            "Play Store me '$q' search kar raha hoon."
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/search?q=" + Uri.encode(q) + "&c=apps"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                "Play Store web me khol raha hoon."
            } catch (e: Exception) {
                "Play Store open nahi ho paya: ${e.message?.take(100).orEmpty()}"
            }
        }
    }

    private fun openPlayStoreInstall(
        context: Context,
        query: String,
        onLog: ((String) -> Unit)?
    ): String {
        val opened = openPlayStoreSearch(context, query)
        val svc = UltronAccessibilityService.instance
            ?: return "$opened Install button dabane ke liye Accessibility ON karo."
        thread {
            try {
                Thread.sleep(1800)
                val tapped = svc.clickNodeByText("Install", 0) || svc.clickNodeByText("इंस्टॉल करें", 0)
                val message = if (tapped) "Install button daba diya." else "Install button nahi mila, confirm kar lo."
                mainHandler.post {
                    log(onLog, "Ultron: $message")
                    UltronTts.speak(message)
                }
            } catch (_: Exception) {
            }
        }
        return "$opened Install button dhoondh raha hoon."
    }

    private fun openWeb(context: Context, query: String): String {
        val q = query.trim()
        if (q.isEmpty()) return "Kya research karna hai?"
        return try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://duckduckgo.com/?q=" + Uri.encode(q)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            "Web results khol raha hoon."
        } catch (e: Exception) {
            "Browser open nahi ho paya: ${e.message?.take(100).orEmpty()}"
        }
    }

    // ---------- Device / accessibility ----------
    private fun toggleTorch(context: Context, on: Boolean): String {
        if (!context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_FLASH)) {
            return "Is device par torch nahi hai."
        }
        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
                ?: return "Camera manager unavailable."
            val cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return "Torch camera nahi mila."
            manager.setTorchMode(cameraId, on)
            if (on) "Torch on kar diya." else "Torch off kar diya."
        } catch (_: CameraAccessException) {
            "Torch control fail ho gaya."
        } catch (e: Exception) {
            "Torch error: ${e.message?.take(100).orEmpty()}"
        }
    }

    private fun handleVolume(context: Context, action: UltronAction): String {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return "Audio manager unavailable."
        val stream = AudioManager.STREAM_MUSIC
        val max = manager.getStreamMaxVolume(stream)
        return try {
            when (action.volumeAction.lowercase(Locale.getDefault())) {
                "up" -> {
                    manager.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    "Volume badha diya."
                }
                "down" -> {
                    manager.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    "Volume kam kar diya."
                }
                "set" -> {
                    val level = (action.volumeLevel ?: max / 2).coerceIn(0, max)
                    manager.setStreamVolume(stream, level, AudioManager.FLAG_SHOW_UI)
                    "Volume $level par set kar diya."
                }
                else -> "Volume ab ${manager.getStreamVolume(stream)} / $max hai."
            }
        } catch (e: Exception) {
            "Volume control fail: ${e.message?.take(100).orEmpty()}"
        }
    }

    private fun accessibilityAction(name: String, onLog: ((String) -> Unit)?): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service OFF. Settings me Ultron ON karo."
        val result = when (name) {
            "back" -> svc.performAndSnapshot("back") { svc.doBack() }
            "home" -> svc.performAndSnapshot("home") { svc.doHome() }
            "recents" -> svc.performAndSnapshot("recents") { svc.doRecents() }
            "lock" -> svc.performAndSnapshot("lock") { svc.doLockScreen() }
            else -> UltronAccessibilityService.ActionResult(false, "Unknown action: $name")
        }
        if (result.snapshot.isNotBlank()) log(onLog, result.snapshot)
        return result.message
    }

    private fun readScreen(onLog: ((String) -> Unit)?): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service OFF."
        val dump = svc.snapshotElements(40)
        log(onLog, dump)
        return "Screen read ho gaya."
    }

    private fun typeText(text: String, onLog: ((String) -> Unit)?): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service OFF."
        val ok = svc.doTypeText(text)
        log(onLog, svc.snapshotElements(25))
        return if (ok) "Text type kar diya." else "Focused input field nahi mila."
    }

    private fun tapNode(label: String, onLog: ((String) -> Unit)?): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service OFF."
        val ok = svc.clickNodeByText(label, 0)
        log(onLog, svc.snapshotElements(25))
        return if (ok) "'$label' par tap kar diya." else "'$label' screen par nahi mila."
    }

    private fun tap(context: Context, x: Int?, y: Int?, onLog: ((String) -> Unit)?): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service OFF."
        if (x == null || y == null) return "Tap ke liye x,y chahiye."
        val result = svc.performAndSnapshot("tap:$x,$y") { svc.doTapOrClick(x, y, "") }
        if (result.snapshot.isNotBlank()) log(onLog, result.snapshot)
        return result.message
    }

    private fun scroll(direction: String, onLog: ((String) -> Unit)?): String {
        val svc = UltronAccessibilityService.instance
            ?: return "Accessibility service OFF."
        val result = svc.performAndSnapshot("scroll:$direction") { svc.doScroll(direction) }
        if (result.snapshot.isNotBlank()) log(onLog, result.snapshot)
        return result.message
    }

    private fun remember(context: Context, value: String, original: String): String {
        val fact = value.ifBlank { original }
        Prefs.setMemory(context, fact)
        return "Yaad rakh liya: ${fact.take(120)}"
    }

    private fun setMode(context: Context, mode: String): String {
        val safe = if (mode in setOf("normal", "serious", "friendly")) mode else "normal"
        Prefs.setMode(context, safe)
        return "$safe mode on hai."
    }

    private fun openSettingsPanel(context: Context, panel: String): String {
        val action = when (panel.lowercase(Locale.getDefault())) {
            "wifi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "hotspot" -> Settings.ACTION_WIRELESS_SETTINGS
            "airplane" -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "display" -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" -> Settings.ACTION_SOUND_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "Settings khol raha hoon."
        } catch (e: Exception) {
            "Settings open nahi ho paye: ${e.message?.take(100).orEmpty()}"
        }
    }

    private fun batteryStatus(context: Context): String {
        val battery: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return if (percent >= 0) {
            "Battery $percent percent${if (plugged > 0) ", charging." else "."}"
        } else {
            "Battery status unavailable."
        }
    }

    private fun runMultiStep(
        context: Context,
        original: String,
        onLog: ((String) -> Unit)?,
        onStatus: ((String) -> Unit)?
    ): String {
        status(onStatus, "Agent step 1/2")
        val t = original.lowercase(Locale.getDefault())
        return when {
            t.contains("youtube") -> {
                val q = extractYoutubeQuery(original).ifBlank { original }
                openYouTubeAndPlay(context, q, onLog)
            }
            t.contains("spotify") -> {
                val q = extractSimpleQuery(original, "spotify")
                openSpotifySearch(context, q)
            }
            else -> "Is command ke liye step plan nahi mila."
        }
    }

    private fun extractTypeText(original: String): String {
        return original.replace(Regex("""^(type|likho)\s+""", RegexOption.IGNORE_CASE), "").trim()
    }

    private fun log(callback: ((String) -> Unit)?, line: String) {
        if (line.isBlank()) return
        try {
            callback?.invoke(line)
        } catch (_: Exception) {
        }
    }

    private fun status(callback: ((String) -> Unit)?, line: String) {
        try {
            callback?.invoke(line)
        } catch (_: Exception) {
        }
    }
}
