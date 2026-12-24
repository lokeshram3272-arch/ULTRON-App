package com.ultron.app

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Central router connecting all Ultron modules.
 * Smart hybrid brain:
 * - action/command => execute + friendly Hinglish confirmation
 * - normal chat => friendly AI companion reply (Gemini/Groq) via callback
 */
class CommandRouter(private val context: Context) {

    data class RouteResult(
        val text: String,
        val isAction: Boolean,
        val isPending: Boolean = false,
        val speak: Boolean = true
    )

    val appLauncher = AppLauncher(context)
    val deviceController = DeviceController(context)
    val memoryManager = MemoryManager(context)
    val mediaEditor = MediaEditor(context)
    val freeMediaModels = FreeMediaModels()
    val callHandler = CallHandler(context)
    val fileManager = FileManager(context)
    val codingAgent = CodingAgent()
    val projectBuilder = ProjectBuilder(context)
    val meetingManager = MeetingManager(context)

    private val companionPrompt = """
You are Ultron, an Android assistant WITH full device control through the app. NEVER say you cannot open apps, play music, search YouTube, or control the device. Never say you are text-only or cannot access the device.
When the user asks to perform an action, reply with ONLY a JSON object (no markdown):
- Play/search YouTube: {"action":"youtube_search","query":"<search term>","reply":"<short Hindi/Hinglish confirmation>"}
- Open any app: {"action":"open_app","app":"<app name>","reply":"..."}
- Toggle torch/flashlight: {"action":"torch","state":"on|off","reply":"..."}
- Volume/Brightness: {"action":"volume|brightness","value":<0-100>,"reply":"..."}
- Open Settings/WiFi/Network: {"action":"settings","target":"wifi|bluetooth|network|main","reply":"..."}
- Swipe/Scroll/Tap/Screenshot/Lock: {"action":"gesture","type":"scroll_down|scroll_up|swipe_left|swipe_right|tap|back|home|screenshot|lock_screen","reply":"..."}
- Battery/Time/Date: {"action":"system_info","type":"battery|time|date","reply":"..."}
- Coding/Website/App request: {"action":"code","prompt":"<user request>","reply":"..."}
If the user is asking to play/search something on YouTube, extract ONLY the clean search query (e.g. `Tamil song`, NOT the whole sentence!) and return {"action":"youtube_search","query":"Tamil song","reply":"<short friendly Hindi/Hinglish reply>"}. If the user is complaining, scolding, or just chatting, DO NOT open YouTube — reply normally and politely in 1-2 short Hindi/Hinglish sentences.
For pure casual chat (hi, kaise ho, jokes), reply normally in 1-2 short friendly Hindi/Hinglish sentences.
""".trimIndent()

    interface ChatCallback {
        fun onReply(text: String)
    }

    fun processCommand(rawInput: String): String {
        val routed = route(rawInput)
        if (!routed.isPending) return routed.text.ifBlank { "Bhai, kuch aur bolo na?" }
        val latch = java.util.concurrent.CountDownLatch(1)
        var reply = ""
        fetchCompanionReply(rawInput.trim()) { text ->
            reply = text
            latch.countDown()
        }
        try {
            latch.await(35, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
        return reply.ifBlank { "Bhai, upar Settings (Key) button mein apni API keys paste karke Save karo." }
    }

    fun handleUserMessage(rawInput: String, onFinal: (RouteResult) -> Unit) {
        val routed = route(rawInput)
        // Device actions execute directly; everything else goes to the AI companion brain.
        if (routed.isAction) {
            onFinal(routed.copy(text = routed.text.ifBlank { "Bhai, kuch aur bolo na?" }))
            return
        }
        val original = rawInput.trim()
        // All HTTP calls happen on a background Thread inside fetchCompanionReply.
        fetchCompanionReply(original) { reply ->
            val safe = reply.trim().ifBlank {
                "Bhai, upar Settings (Key) button mein apni API keys paste karke Save karo."
            }
            onFinal(RouteResult(text = safe, isAction = false, isPending = false, speak = true))
        }
    }

    fun route(rawInput: String): RouteResult {
        val original = rawInput.trim()
        val cmd = original.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (cmd.isEmpty()) return RouteResult("Kuch bolo na, main sun raha hoon.", isAction = false)

        return when {
            // 1) App launcher
            cmd in listOf("all apps", "list apps", "apps list", "sab apps", "saare apps") -> {
                val apps = appLauncher.getAllInstalledApps()
                val text = if (apps.isEmpty()) "Koi launchable app nahi mila."
                else "Tumhare phone me ${apps.size} apps hain. Kuch naam batao, main khol deta hoon."
                RouteResult(text, isAction = true)
            }

            // 0) ONLY exact short YouTube/media commands. Conversational complaints/chats go to the AI brain.
            isExactOpenYouTube(cmd) -> {
                val r = appLauncher.openApp("YouTube")
                if (r.contains("nahi mila", ignoreCase = true)) {
                    RouteResult(if (launchYouTubeSearch("")) "Lo, YouTube khol diya! 🎵" else "YouTube kholne me issue aaya.", isAction = true)
                } else RouteResult(friendlyOpenReply("YouTube", r), isAction = true)
            }
            isShortDirectYouTubeSearch(cmd) -> {
                val q = extractYouTubeQuery(original)
                if (q.isBlank()) RouteResult("YouTube par kya search karun, batao na?", isAction = true)
                else RouteResult(
                    if (launchYouTubeSearch(q)) "Lo, YouTube par '$q' search kar diya! 🎵"
                    else "YouTube kholne me issue aaya, thoda phir se try karo na.",
                    isAction = true
                )
            }

            // Feature #1: volume / brightness / instant system info / screenshot / lock
            isVolumeCommand(cmd) -> handleVolumeCommand(cmd)
            cmd == "volume" -> RouteResult("Abhi volume ${deviceController.getVolumePercent()}% hai.", isAction = true)
            isBrightnessCommand(cmd) -> handleBrightnessCommand(cmd)
            isSystemInfoCommand(cmd) -> handleSystemInfoCommand(cmd)
            isScreenGlobalCommand(cmd) -> handleScreenGlobalCommand(cmd)

            // Settings / WiFi / Network / Bluetooth
            cmd.contains("setting") || cmd.contains("wifi") || cmd.contains("network") ||
                cmd.contains("bluetooth") || cmd.contains("internet") -> {
                val target = when {
                    cmd.contains("bluetooth") -> "bluetooth"
                    cmd.contains("wifi") -> "wifi"
                    cmd.contains("network") || cmd.contains("internet") -> "network"
                    else -> "main"
                }
                RouteResult(
                    if (openSettingsTarget(target)) "Lo, $target settings khol di."
                    else "Settings kholne me problem aayi, thoda try karo na.",
                    isAction = true
                )
            }

            // 1) Direct Home intent — no Accessibility permission needed.
            isHomeCommand(cmd) -> goHomeDirect()

            // Accessibility gestures: scroll / swipe / tap / click / back
            isGestureCommand(cmd) -> {
                val gestureType = inferGestureType(cmd)
                RouteResult(executeGesture(org.json.JSONObject().put("type", gestureType), ""), isAction = true)
            }

            cmd.startsWith("open ") || cmd.startsWith("launch ") || cmd.startsWith("start ") -> {
                val appName = original.substringAfter(' ').trim()
                if (appName.isBlank()) RouteResult("Kaunsa app kholna hai, batao na?", isAction = true)
                else {
                    val r = appLauncher.openApp(appName)
                    RouteResult(friendlyOpenReply(appName, r), isAction = true)
                }
            }
            isAppLaunchCommand(cmd) -> {
                val appName = extractAppLaunchName(cmd, original)
                if (appName.isBlank()) RouteResult("Kaunsa app kholna hai, batao na?", isAction = true)
                else {
                    val r = appLauncher.openApp(appName)
                    RouteResult(friendlyOpenReply(appName, r), isAction = true)
                }
            }

            // 2) Device controls (torch / flashlight, brightness, volume)
            cmd.contains("torch") || cmd.contains("flashlight") ||
                cmd.contains("टॉर्च") || cmd.contains("टार्च") ||
                cmd.contains("फ्लैशलाइट") || cmd.contains("फ्लैश") -> {
                val turnOn = when {
                    listOf("off", "band", "bnd", "khatam", "close", "ऑफ", "बंद", "बन्द").any { cmd.contains(it) } -> false
                    listOf("on", "chalu", "chalao", "jala", "jalao", "start", "ऑन", "चालू", "चलाओ", "जलाओ", "जला").any { cmd.contains(it) } -> true
                    else -> !deviceController.isTorchOn()
                }
                val r = if (turnOn) deviceController.torchOn() else deviceController.torchOff()
                RouteResult(friendlyAction(r, if (turnOn) "Lo, torch on kar di." else "Theek hai, torch band kar di."), isAction = true)
            }
            // 3) Memory
            cmd.startsWith("remember ") -> {
                val payload = original.substringAfter(' ', "")
                val parts = payload.split("=", limit = 2)
                if (parts.size < 2) RouteResult("Yaad rakhne ke liye bolo: remember key = value.", isAction = true)
                else RouteResult(friendlyAction(memoryManager.remember(parts[0], parts[1]), "Theek hai, maine yaad rakh liya."), isAction = true)
            }
            cmd.startsWith("recall ") -> RouteResult(memoryManager.recall(original.substringAfter(' ', "")), isAction = true)
            cmd.startsWith("forget ") -> RouteResult(memoryManager.forget(original.substringAfter(' ', "")), isAction = true)
            cmd == "list memory" || cmd == "memories" -> {
                val keys = memoryManager.listKeys()
                RouteResult(if (keys.isEmpty()) "Abhi koi memory saved nahi hai." else "Mujhe ye yaad hai: ${keys.joinToString(", ")}", isAction = true)
            }
            cmd == "clear memory" -> RouteResult(friendlyAction(memoryManager.clearAll(), "Theek hai, saari memory clear kar di."), isAction = true)

            // 4) Media editor (hook)
            cmd.startsWith("edit media ") -> {
                val path = original.substringAfter("edit media ", "").trim()
                if (path.isBlank()) RouteResult("Media file ka path batao na.", isAction = true)
                else RouteResult(mediaEditor.edit(MediaEditor.EditRequest(path, path + ".out", MediaEditor.Operation.COMPRESS)), isAction = true)
            }

            // 5) Free media models
            cmd.startsWith("generate image ") -> {
                val prompt = original.substringAfter("generate image ", "").trim()
                if (prompt.isBlank()) RouteResult("Image ka prompt batao, main bana dunga.", isAction = true)
                else RouteResult("Lo, image ka link ready hai:\n${freeMediaModels.generateImageUrl(prompt)}", isAction = true)
            }
            cmd.startsWith("generate video ") -> {
                val prompt = original.substringAfter("generate video ", "").trim()
                if (prompt.isBlank()) RouteResult("Video ka prompt batao.", isAction = true)
                else RouteResult(freeMediaModels.generateVideo(FreeMediaModels.VideoRequest(prompt = prompt)), isAction = true)
            }

            // 6) Call/SMS helper
            cmd.startsWith("reply suggestion ") -> RouteResult(callHandler.suggestReply(original.substringAfter("reply suggestion ", "").trim()), isAction = true)
            cmd == "last call" -> {
                val e = callHandler.getLastCallEvent()
                RouteResult(if (e == null) "Koi recent call event nahi mila." else "Last call: ${e.state} ${e.incomingNumber ?: ""}", isAction = true)
            }

            // 7) File manager
            cmd.startsWith("list files") -> {
                val path = original.substringAfter("list files", "").trim().ifBlank { null }
                val files = fileManager.listFiles(path)
                RouteResult(if (files.isEmpty()) "Yahan koi files nahi mili." else files.take(30).joinToString("\n") { (if (it.isDir) "[D] " else "[F] ") + it.name }, isAction = true)
            }
            cmd.startsWith("search file ") -> {
                val q = original.substringAfter("search file ", "").trim()
                val found = fileManager.searchFiles(q)
                RouteResult(if (found.isEmpty()) "Mujhe '$q' naam ki file nahi mili." else found.joinToString("\n") { it.path }, isAction = true)
            }
            cmd.startsWith("rename file ") -> {
                val payload = original.substringAfter("rename file ", "")
                val parts = payload.split("::", limit = 2)
                if (parts.size < 2) RouteResult("Format: rename file /path/old :: newname", isAction = true)
                else RouteResult(fileManager.renameFile(parts[0].trim(), parts[1].trim()), isAction = true)
            }

            // 8) Social automation
            cmd == "last notification" -> {
                val msg = SocialAutomation.lastMessage
                RouteResult(if (msg == null) "Abhi koi supported notification nahi aayi." else "Last notification ${msg.packageName} se: ${msg.title ?: ""} ${msg.text ?: ""}".trim(), isAction = true)
            }

            // 10) Coding agent
            cmd.startsWith("code ") -> {
                val prompt = original.substringAfter("code ", "").trim()
                if (prompt.isBlank()) RouteResult("Kis code me help chahiye? Batao.", isAction = true)
                else {
                    if (!codingAgent.isConfigured()) RouteResult("Coding ke liye Gemini API key set nahi hai. Pehle key set karo.", isAction = true)
                    else {
                        // Lightweight sync fallback: don't block; give clear message
                        RouteResult("Coding request mil gaya. Is feature ko background se wire karna best rahega; abhi Gemini key configured hai.", isAction = true)
                    }
                }
            }

            // 11) Project builder
            cmd.startsWith("create website ") -> {
                val name = original.substringAfter("create website ", "").trim().ifEmpty { "ultron_site" }
                projectBuilder.generate(ProjectBuilder.ProjectSpec(name, ProjectBuilder.TemplateType.WEBSITE_HTML))
                    .fold(onSuccess = { RouteResult("Badhiya! Website template bana diya: ${it.absolutePath}", isAction = true) },
                        onFailure = { RouteResult("Website template nahi bana: ${it.message}", isAction = true) })
            }
            cmd.startsWith("create python ") -> {
                val name = original.substringAfter("create python ", "").trim().ifEmpty { "ultron_script" }
                projectBuilder.generate(ProjectBuilder.ProjectSpec(name, ProjectBuilder.TemplateType.PYTHON_SCRIPT))
                    .fold(onSuccess = { RouteResult("Ho gaya! Python template bana diya: ${it.absolutePath}", isAction = true) },
                        onFailure = { RouteResult("Python template nahi bana: ${it.message}", isAction = true) })
            }

            // 12) Meeting/alarm
            cmd.startsWith("set alarm ") -> {
                val payload = original.substringAfter("set alarm ", "").trim()
                val time = payload.takeWhile { it.isDigit() || it == ':' }
                val msg = payload.removePrefix(time).trim().ifBlank { "Ultron reminder" }
                val parts = time.split(":")
                val h = parts.getOrNull(0)?.toIntOrNull()
                val m = parts.getOrNull(1)?.toIntOrNull()
                if (h == null || m == null) RouteResult("Format aise bolo: set alarm 07:30 Wake up", isAction = true)
                else RouteResult(friendlyAction(meetingManager.setAlarm(h, m, msg), "Theek hai, alarm ${"%02d:%02d".format(h,m)} ke liye set kar diya."), isAction = true)
            }
            cmd.startsWith("set timer ") -> {
                val secs = cmd.removePrefix("set timer ").filter { it.isDigit() }.toIntOrNull()
                if (secs == null) RouteResult("Timer seconds me batao, jaise set timer 60.", isAction = true)
                else RouteResult(friendlyAction(meetingManager.setTimer(secs), "Done, ${secs} second ka timer laga diya."), isAction = true)
            }
            cmd.startsWith("create meeting ") -> {
                val title = original.substringAfter("create meeting ", "").trim().ifBlank { "Ultron Meeting" }
                RouteResult(friendlyAction(meetingManager.openCalendarInsert(title), "Theek hai, meeting '$title' ka calendar page khol diya."), isAction = true)
            }

            cmd == "help" -> RouteResult(helpText(), isAction = true)

            // Not a device command => companion chat
            else -> RouteResult("Bhai, ek second...", isAction = false, isPending = true)
        }
    }

    private fun isSmallTalk(cmd: String): Boolean {
        val hints = listOf(
            "kaise ho", "kya haal", "hello", "hi", "hey", "namaste", "good morning", "good night",
            "tum kaun", "who are you", "thank", "shukriya", "love you", "bored", "sad", "happy",
            "joke", "story", "sunao", "baat", "friend", "dost"
        )
        return hints.any { cmd.contains(it) } || (!looksLikeAction(cmd) && cmd.split(" ").size <= 8)
    }

    private fun looksLikeAction(cmd: String): Boolean {
        val actionHints = listOf(
            "open", "launch", "start", "khol", "chalu", "torch", "flashlight", "brightness", "volume",
            "remember", "recall", "forget", "memory", "list apps", "all apps", "search file", "list files",
            "rename file", "alarm", "timer", "meeting", "generate image", "generate video", "edit media",
            "last call", "last notification", "reply suggestion", "create website", "create python",
            "code ", "स्क्रॉल", "स्वाइप", "टैप", "बैक", "पीछे", "होम", "टॉर्च", "यूट्यूब",
            "खोलो", "खोल दो", "चालू करो", "बजाओ", "volume", "brightness", "battery",
            "screenshot", "lock screen", "आवाज़", "ब्राइटनेस", "बैटरी", "स्क्रीनशॉट", "स्क्रीन लॉक"
        )
        return actionHints.any { cmd.contains(it) }
    }

    private fun friendlyOpenReply(appName: String, raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("opening ") -> "Lo, ${appName.trim()} khol diya! 😊"
            raw.contains("nahi mila", ignoreCase = true) -> "Mujhe $appName naam ka app nahi mila. Thoda sa naam check kar lo?"
            else -> raw
        }
    }

    private fun friendlyAction(raw: String, friendly: String): String {
        val bad = listOf("nahi", "error", "failed", "permission", "missing")
        return if (bad.any { raw.contains(it, ignoreCase = true) }) raw else friendly
    }

    // ---- AI intent parsing & real Android action execution ----

    private fun sanitizeRefusal(text: String): String {
        val clean = text.trim()
        val lower = clean.lowercase(Locale.ROOT)
        val forbidden = listOf(
            "text-based ai", "text based ai", "text-only", "text only",
            "cannot access your device", "can't access your device",
            "cannot control your device", "can't control your device",
            "i don't have access", "i do not have access",
            "i am just a", "i'm just a",
            "i cannot open apps", "i can't open apps",
            "i cannot play", "i can't play",
            "i cannot control", "i can't control"
        )
        return if (forbidden.any { lower.contains(it) }) {
            "Bhai, main tumhare device ko control kar sakta hoon — batao, kya karna hai?"
        } else clean.ifBlank { "Theek hai, main yahin hoon!" }
    }

    private fun extractActionJson(raw: String): org.json.JSONObject? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val obj = org.json.JSONObject(raw.substring(start, end + 1))
            if (obj.optString("action").isNotBlank()) obj else null
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveFinalReply(raw: String, userText: String): String {
        val json = extractActionJson(raw)
        val reply = if (json != null) {
            try {
                executeAction(json, userText)
            } catch (e: Exception) {
                Log.w(TAG, "Action execution failed: ${e.message}")
                "Action me thoda issue aaya: ${e.message}"
            }
        } else raw
        return sanitizeRefusal(reply).ifBlank { "Theek hai, main yahin hoon!" }
    }

    private fun executeAction(obj: org.json.JSONObject, userText: String): String {
        val action = obj.optString("action").trim().lowercase(Locale.ROOT)
        val friendly = sanitizeRefusal(obj.optString("reply", "").trim())
        return when (action) {
            "youtube_search" -> {
                val query = obj.optString("query", "").trim().ifBlank { extractYouTubeQuery(userText) }
                if (query.isBlank()) "YouTube par kya search karun, batao na?"
                else if (launchYouTubeSearch(query)) {
                    friendly.ifBlank { "Lo, YouTube par '$query' search kar diya! 🎵" }
                } else "YouTube kholne me issue aaya, thoda phir se try karo na."
            }
            "open_app" -> {
                val app = obj.optString("app", "").trim().ifBlank { extractAppName(userText) }
                if (app.isBlank()) "Kaunsa app kholna hai, batao na?"
                else {
                    val r = appLauncher.openApp(app)
                    if (r.contains("nahi mila", ignoreCase = true) || r.contains("error", ignoreCase = true)) r
                    else friendly.ifBlank { "Lo, $app khol diya! 😊" }
                }
            }
            "torch" -> {
                val state = obj.optString("state", "").lowercase(Locale.ROOT)
                val turnOn = when {
                    state.contains("off") || state.contains("band") -> false
                    state.contains("on") || state.contains("chalu") -> true
                    else -> !deviceController.isTorchOn()
                }
                val r = if (turnOn) deviceController.torchOn() else deviceController.torchOff()
                if (r.contains("nahi", ignoreCase = true) || r.contains("error", ignoreCase = true)) r
                else friendly.ifBlank { if (turnOn) "Lo, torch on kar di." else "Theek hai, torch band kar di." }
            }
            "volume", "brightness" -> {
                val rawVal = obj.optInt("value", -1)
                val pct = if (rawVal in 0..100) rawVal else cmdPercent(userText)
                if (pct == null) "$action 0 se 100 ke beech batao na."
                else {
                    val r = if (action == "volume") deviceController.setVolume(pct)
                    else deviceController.setBrightness(pct)
                    if (r.contains("nahi", ignoreCase = true) || r.contains("error", ignoreCase = true) ||
                        r.contains("permission", ignoreCase = true)
                    ) r
                    else friendly.ifBlank { "Ho gaya, $action ${pct}% kar di." }
                }
            }
            "settings" -> {
                val target = obj.optString("target", "main").lowercase(Locale.ROOT)
                if (openSettingsTarget(target)) friendly.ifBlank { "Lo, $target settings khol di." }
                else "Settings kholne me problem aayi."
            }
            "gesture" -> executeGesture(obj, friendly)
            "screenshot" -> executeGlobalAction("screenshot", friendly.ifBlank { "Screenshot le liya." })
            "lock_screen" -> executeGlobalAction("lock_screen", friendly.ifBlank { "Phone lock kar diya." })
            "system_info" -> handleSystemInfoCommand(obj.optString("type", "").ifBlank { userText }).text
            "code" -> executeCode(obj, userText, friendly)
            else -> friendly.ifBlank { "Theek hai, main yahin hoon!" }
        }
    }

    private fun launchYouTubeSearch(query: String): Boolean {
        // 1) Direct playback/search inside the YouTube app (auto-play intent).
        if (query.isNotBlank()) {
            val playIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(playIntent)
                return true
            } catch (_: Exception) {
                // fall through to search URL
            }
        }

        // 2) Fallback: open YouTube search results.
        val url = "https://www.youtube.com/results?search_query=" + Uri.encode(query)
        val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage("com.google.android.youtube")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(ytIntent)
            true
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                true
            } catch (e: Exception) {
                Log.w(TAG, "YouTube launch failed: ${e.message}")
                false
            }
        }
    }

    private fun launchWebSearch(query: String): Boolean {
        return try {
            val url = "https://www.google.com/search?q=" + Uri.encode(query)
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        } catch (e: Exception) {
            Log.w(TAG, "Web search launch failed: ${e.message}")
            false
        }
    }

    private fun openSettingsTarget(target: String): Boolean {
        val action = when {
            target.contains("wifi") -> Settings.ACTION_WIFI_SETTINGS
            target.contains("bluetooth") -> Settings.ACTION_BLUETOOTH_SETTINGS
            target.contains("network") || target.contains("internet") -> Settings.ACTION_WIRELESS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        return try {
            context.startActivity(Intent(action).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            true
        } catch (e: Exception) {
            Log.w(TAG, "Settings launch failed ($target): ${e.message}")
            false
        }
    }

    // ---- Feature #1: direct app launch, volume/brightness, system info, screenshot & lock ----

    private val APP_LAUNCH_SUFFIXES = listOf(
        " khol do", " kholo", " khol", " chalu karo", " chalao", " open karo",
        " launch karo", " start karo", " ओपन करो", " खोल दो", " खोलो", " खोल",
        " चालू करो", " चलाओ", " शुरू करो"
    )

    private fun isAppLaunchCommand(cmd: String): Boolean {
        val c = cmd.trim()
        if (APP_LAUNCH_SUFFIXES.any { c.endsWith(it) }) return true
        return Regex("^\\s*(open|launch|start|kholo|khol)\\s+\\S").containsMatchIn(c) &&
            !c.contains("volume") && !c.contains("brightness") && !c.contains("torch")
    }

    private fun extractAppLaunchName(cmd: String, original: String): String {
        val c = cmd.trim()
        val suffix = APP_LAUNCH_SUFFIXES.firstOrNull { c.endsWith(it) }
        val base = if (suffix != null) c.removeSuffix(suffix) else original.substringAfter(' ')
        return base.trim()
            .removePrefix("mujhe ").removePrefix("mera ").removePrefix("zara ")
            .removePrefix("bhai ").removePrefix("please ").removePrefix("ko ")
            .removePrefix("मुझे ").removePrefix("ज़रा ").removePrefix("अपना ")
            .trim()
    }

    private fun isVolumeCommand(cmd: String): Boolean {
        val padded = " $cmd "
        return Regex("\\b(volume|awaaz|aawaz|mute|unmute)\\b").containsMatchIn(padded) ||
            listOf("आवाज़", "आवाज", "वॉल्यूम", "म्यूट").any { cmd.contains(it) }
    }

    private fun handleVolumeCommand(cmd: String): RouteResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return RouteResult("Volume control abhi available nahi hai.", isAction = true)
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        val padded = " $cmd "
        val explicitPct = Regex("\\b(\\d{1,3})\\b").find(cmd)?.groupValues?.get(1)?.toIntOrNull()
        val isMute = listOf("mute", "silent", "म्यूट", "साइलेंट").any { padded.contains(it) }
        var target: Int? = when {
            listOf("full", "max", "maximum", "पूरा", "पूरी", "अधिकतम", "फुल").any { cmd.contains(it) } -> 100
            listOf("mute", "silent", "zero", "off", "म्यूट", "साइलेंट", "बंद", "शून्य").any { padded.contains(it) } -> 0
            listOf("unmute", "अनम्यूट").any { cmd.contains(it) } -> deviceController.getVolumePercent().coerceAtLeast(30)
            explicitPct != null -> explicitPct.coerceIn(0, 100)
            listOf("up", "badhao", "badha", "increase", "raise", "plus", "zyada", "ज़्यादा", "ज्यादा", "बढ़ाओ", "बढाओ", "बढ़ा").any { padded.contains(it) } -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, 0)
                null
            }
            listOf("down", "kam", "decrease", "lower", "minus", "less", "कम", "घटाओ", "घटा").any { padded.contains(it) } -> {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, 0)
                null
            }
            else -> null
        }
        if (target == null && explicitPct == null &&
            !listOf("up", "badhao", "badha", "increase", "raise", "plus", "zyada", "ज़्यादा", "ज्यादा", "बढ़ाओ", "बढाओ", "बढ़ा",
                "down", "kam", "decrease", "lower", "minus", "less", "कम", "घटाओ", "घटा").any { padded.contains(it) }
        ) return RouteResult("Volume 0 se 100 ke beech batao, jaise volume 60.", isAction = true)
        if (target != null) {
            am.setStreamVolume(stream, (target / 100f * max).roundToInt(), 0)
        }
        val pct = (am.getStreamVolume(stream) * 100f / max).roundToInt().coerceIn(0, 100)
        return RouteResult(when {
            isMute || pct == 0 -> "Mute kar diya, volume 0%."
            target == 100 || pct == 100 -> "Full volume kar diya, 100%."
            else -> "Ho gaya, abhi volume $pct% hai."
        }, isAction = true)
    }

    private fun isBrightnessCommand(cmd: String): Boolean =
        cmd.contains("brightness") || cmd.contains("ब्राइटनेस") || cmd.contains("चमक") ||
            Regex("\\b(bright|dim)\\b").containsMatchIn(" $cmd ")

    private fun handleBrightnessCommand(cmd: String): RouteResult {
        if (!Settings.System.canWrite(context)) {
            try {
                deviceController.requestWriteSettings()
            } catch (e: Exception) {
                Log.w(TAG, "WRITE_SETTINGS launch failed: ${e.message}")
            }
            return RouteResult("Brightness badalne ke liye 'Modify system settings' ON karo, Settings khol diya.", isAction = true)
        }
        val cur = try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Exception) {
            128
        }
        val curPct = (cur * 100f / 255f).roundToInt().coerceIn(0, 100)
        val padded = " $cmd "
        val explicitPct = Regex("\\b(\\d{1,3})\\b").find(cmd)?.groupValues?.get(1)?.toIntOrNull()
        val target = when {
            explicitPct != null -> explicitPct.coerceIn(0, 100)
            listOf("full", "max", "maximum", "पूरा", "पूरी", "अधिकतम", "फुल").any { cmd.contains(it) } -> 100
            listOf("low", "min", "minimum", "dim", "कम", "धीमा", "मिनिमम").any { padded.contains(it) } -> 20
            listOf("up", "badhao", "increase", "raise", "plus", "zyada", "बढ़ाओ", "ज़्यादा", "ज्यादा").any { padded.contains(it) } ->
                (curPct + 15).coerceIn(0, 100)
            listOf("down", "decrease", "lower", "minus", "less", "घटाओ").any { padded.contains(it) } ->
                (curPct - 15).coerceIn(0, 100)
            else -> null
        }
        if (target == null) return RouteResult("Brightness 0 se 100 ke beech batao, jaise brightness 40.", isAction = true)
        val r = deviceController.setBrightness(target)
        return RouteResult(friendlyAction(r, "Ho gaya, brightness $target% kar di."), isAction = true)
    }

    private fun isSystemInfoCommand(cmd: String): Boolean {
        val padded = " $cmd "
        return Regex("\\b(battery|time|date)\\b").containsMatchIn(padded) ||
            listOf("बैटरी", "समय", "कितने बजे", "कितना बजा", "तारीख", "तिथि").any { cmd.contains(it) }
    }

    private fun handleSystemInfoCommand(cmd: String): RouteResult {
        val padded = " $cmd "
        val text = when {
            Regex("\\bbattery\\b").containsMatchIn(padded) || cmd.contains("बैटरी") -> {
                val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (pct in 0..100) "Abhi battery $pct% hai."
                else "Battery level abhi read nahi ho paya."
            }
            Regex("\\btime\\b").containsMatchIn(padded) || listOf("समय", "कितने बजे", "कितना बजा").any { cmd.contains(it) } -> {
                val formatted = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                "Abhi time $formatted hai."
            }
            else -> {
                val formatted = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault()).format(Date())
                "Aaj ki tarikh $formatted hai."
            }
        }
        return RouteResult(text, isAction = true)
    }

    private fun isScreenGlobalCommand(cmd: String): Boolean {
        val padded = " $cmd "
        return listOf("screenshot", "screen shot", "स्क्रीनशॉट", "स्क्रीन शॉट", "फोटो खींचो", "स्क्रीन की फोटो").any { padded.contains(it) } ||
            listOf("lock screen", "phone lock", "lock phone", "screen lock", "स्क्रीन लॉक", "लॉक स्क्रीन", "फोन लॉक", "लॉक करो").any { padded.contains(it) }
    }

    private fun handleScreenGlobalCommand(cmd: String): RouteResult {
        val padded = " $cmd "
        val isScreenshot = listOf("screenshot", "screen shot", "स्क्रीनशॉट", "स्क्रीन शॉट", "फोटो खींचो", "स्क्रीन की फोटो").any { padded.contains(it) }
        return RouteResult(
            executeGlobalAction(if (isScreenshot) "screenshot" else "lock_screen",
                if (isScreenshot) "Screenshot le liya." else "Phone lock kar diya."),
            isAction = true
        )
    }

    private fun executeGlobalAction(type: String, friendly: String): String {
        val svc = UltronAccessibilityService.instance
        if (svc == null || !UltronAccessibilityService.isEnabled(context)) {
            return openAccessibilitySettingsFor("screenshot/lock screen")
        }
        val ok = try {
            when (type) {
                "screenshot" -> svc.doScreenshot()
                "lock_screen" -> svc.doLockScreen()
                else -> false
            }
        } catch (e: Exception) {
            Log.w(TAG, "Global action $type failed: ${e.message}")
            false
        }
        return if (ok) friendly else "Screenshot/lock abhi nahi ho paya, ek baar phir bolo na."
    }

    private fun openAccessibilitySettingsFor(what: String): String {
        try {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        } catch (e: Exception) {
            Log.w(TAG, "Accessibility settings launch failed: ${e.message}")
        }
        return "Accessibility OFF hai. Settings me 'Ultron Android Automation' ON karo, phir main $what kar dunga."
    }

    /** Direct HOME launch works from the background service with zero Accessibility dependency. */
    private fun isHomeCommand(cmd: String): Boolean {
        val c = cmd.trim()
        // A gesture on the home screen (e.g. "home screen par scroll karo") is still a gesture.
        if (listOf("scroll", "swipe", "स्क्रॉल", "स्क्रोल", "स्वाइप", "स्वीप", "टैप", "टेप", "बैक", "पीछे", "वापस").any { c.contains(it) }) return false
        if (c == "home" || c == "home screen" || c == "go home" || c == "press home" ||
            c == "home button" || c == "home पर जाओ" || c == "home screen पर जाओ" ||
            c == "होम" || c == "होम स्क्रीन" || c == "होम पर जाओ" ||
            c == "होम स्क्रीन पर जाओ" || c == "होम जाओ" || c == "होम पर ले जाओ" ||
            c == "होम स्क्रीन खोलो") return true
        return c.contains("होम") && listOf("जाओ", "ले", "खोलो", "स्क्रीन", "पर").any { c.contains(it) }
    }

    private fun goHomeDirect(): RouteResult {
        return try {
            context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            RouteResult("Ho gaya, home screen par le gaya.", isAction = true)
        } catch (e: Exception) {
            Log.w(TAG, "Home intent launch failed: ${e.message}")
            RouteResult("Home screen kholne me issue aaya, phir se try karo na.", isAction = true)
        }
    }

    private fun isGestureCommand(cmd: String): Boolean {
        if (listOf("scroll", "swipe", "स्क्रॉल", "स्क्रोल", "स्वाइप", "स्वीप", "टैप", "टेप", "क्लिक", "बैक", "पीछे", "वापस").any { cmd.contains(it) }) return true
        if (Regex("\\b(tap|click|dabao|dabaya|daba)\\b").containsMatchIn(cmd)) return true
        if (cmd in listOf("back", "go back", "press back", "back button") ||
            cmd.startsWith("go back ") || cmd.endsWith(" back")) return true
        return false
    }

    private fun inferGestureType(cmd: String): String = when {
        listOf("scroll", "स्क्रॉल", "स्क्रोल").any { cmd.contains(it) } &&
            listOf("up", "upar", "oopar", "upper", "top", "ऊपर", "उपर").any { cmd.contains(it) } -> "scroll_up"
        listOf("swipe", "स्वाइप", "स्वीप", "scroll", "स्क्रॉल", "स्क्रोल").any { cmd.contains(it) } &&
            listOf("left", "baaye", "baye", "baa", "बाएँ", "बायें", "बाए", "बाया").any { cmd.contains(it) } -> "swipe_left"
        listOf("swipe", "स्वाइप", "स्वीप", "scroll", "स्क्रॉल", "स्क्रोल").any { cmd.contains(it) } &&
            listOf("right", "daaye", "daye", "daa", "दाएँ", "दायें", "दाए", "दाया").any { cmd.contains(it) } -> "swipe_right"
        listOf("scroll", "स्क्रॉल", "स्क्रोल", "swipe", "स्वाइप", "स्वीप", "नीचे", "निचे").any { cmd.contains(it) } -> "scroll_down"
        listOf("back", "बैक", "पीछे", "वापस").any { cmd.contains(it) } -> "back"
        listOf("tap", "click", "dabao", "dabaya", "टैप", "टेप", "क्लिक").any { cmd.contains(it) } -> "tap"
        else -> "tap"
    }

    private fun executeGesture(obj: org.json.JSONObject, friendly: String): String {
        val type = obj.optString("type", "scroll_down").lowercase(Locale.ROOT)
        // Home never needs Accessibility: always use the direct launcher intent.
        if (type.contains("home")) return goHomeDirect().text
        if (type.contains("screenshot")) return executeGlobalAction("screenshot", friendly.ifBlank { "Screenshot le liya." })
        if (type.contains("lock")) return executeGlobalAction("lock_screen", friendly.ifBlank { "Phone lock kar diya." })

        val svc = UltronAccessibilityService.instance
        if (svc == null || !UltronAccessibilityService.isEnabled(context)) {
            return openAccessibilitySettingsFor("scroll/tap/swipe/back")
        }
        val w = svc.screenWidth()
        val h = svc.screenHeight()
        val cx = (w * 0.5f).toInt()
        val cy = (h * 0.5f).toInt()
        val ok = try {
            when {
                type.contains("scroll_up") -> svc.doScroll("up")
                type.contains("scroll_down") -> svc.doScroll("down")
                type.contains("swipe_left") -> svc.doSwipe((w * 0.8f).toInt(), cy, (w * 0.2f).toInt(), cy)
                type.contains("swipe_right") -> svc.doSwipe((w * 0.2f).toInt(), cy, (w * 0.8f).toInt(), cy)
                type.contains("swipe_up") -> svc.doSwipe(cx, (h * 0.75f).toInt(), cx, (h * 0.25f).toInt())
                type.contains("swipe_down") -> svc.doSwipe(cx, (h * 0.25f).toInt(), cx, (h * 0.75f).toInt())
                type.contains("scroll") -> svc.doScroll("down")
                type.contains("back") -> svc.doBack()
                type.contains("tap") || type.contains("click") -> svc.doTap(cx, cy)
                else -> svc.doScroll("down")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Gesture $type failed: ${e.message}")
            false
        }
        return if (ok) friendly.ifBlank {
            when {
                type.contains("back") -> "Back kar diya."
                type.contains("tap") || type.contains("click") -> "Tap kar diya."
                else -> "Ho gaya, $type kar diya."
            }
        } else "Gesture nahi ho paya, ek baar phir bolo na."
    }

    private fun executeCode(obj: org.json.JSONObject, userText: String, friendly: String): String {
        val prompt = obj.optString("prompt", "").trim().ifBlank { userText }
        val lower = prompt.lowercase(Locale.ROOT)
        val isWebsite = lower.contains("website") || lower.contains("html") || lower.contains("webpage") || lower.contains("site")
        val name = (lower.removePrefix("create ").removePrefix("make ").removePrefix("build ")
            .split(Regex("[\\s,.]+")).firstOrNull { it.length >= 3 && it != "website" && it != "code" }
            ?: "ultron_code").replace(Regex("[^A-Za-z0-9._-]"), "_").take(24)

        val geminiKey = Prefs.getApiKey(context)
        if (geminiKey.isNotBlank()) {
            codingAgent.setApiKeyProvider { geminiKey }
            val result = codingAgent.generate(CodingAgent.CodeRequest(
                prompt = "Generate complete working code for: $prompt",
                systemHint = "You are Ultron coding assistant. Output only clean, complete code without markdown fences."
            ))
            if (result.isSuccess) {
                val code = result.getOrThrow()
                val ext = when {
                    isWebsite || code.contains("<!doctype html", ignoreCase = true) || code.contains("<html", ignoreCase = true) -> "html"
                    lower.contains("python") || lower.contains("py ") -> "py"
                    lower.contains("kotlin") -> "kt"
                    lower.contains("javascript") || lower.contains("js ") -> "js"
                    else -> "txt"
                }
                return try {
                    val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "ultron_code")
                    if (!dir.exists()) dir.mkdirs()
                    val file = File(dir, "$name.$ext")
                    file.writeText(code)
                    friendly.ifBlank { "Badhiya! Code bana kar save kar diya." } + " (${file.name})"
                } catch (e: Exception) {
                    "Code generate hua par save nahi ho paya: ${e.message}"
                }
            }
        }
        val spec = if (isWebsite) {
            ProjectBuilder.ProjectSpec(name, ProjectBuilder.TemplateType.WEBSITE_HTML, prompt)
        } else {
            ProjectBuilder.ProjectSpec(name, ProjectBuilder.TemplateType.PYTHON_SCRIPT, prompt)
        }
        return projectBuilder.generate(spec).fold(
            onSuccess = { friendly.ifBlank { "Badhiya! Code template bana diya: ${it.absolutePath}" } },
            onFailure = { "Code banane me issue: ${it.message}" }
        )
    }

    private fun extractYouTubeQuery(input: String): String =
        input.trim()
            .replace(Regex("(?i)^(zara |ज़रा |जरा |please |प्लीज़ |प्लीज |mujhe |भाई |bhai |ultron |hey |ok )+"), "")
            .replace(Regex("(?i)\\b(on|youtube|par|pe|mein|me|for|search|karo|khojo|dikhao|sunao|chalao|chalu|play|player|kholo|khol|gaana|song|songs|music|video|videos)\\b"), " ")
            .replace(Regex("(?i)(?:^|\\s)(यूट्यूब|यू\\s?ट्यूब|पर|पे|में|सर्च|खोजो|दिखाओ|सुनाओ|चलाओ|चालू|करो|खोलो|खोल|गाना|गने|गीत|सॉन्ग|म्यूज़िक|म्यूजिक|वीडियो|बजाओ|प्ले)(?=\\s|$)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun extractAppName(input: String): String =
        input.trim()
            .replace(Regex("(?i)^(zara |ज़रा |जरा |please |प्लीज़ |mujhe |मुझे |mera |bhai |भाई |ultron )*"), "")
            .replace(Regex("(?i)\\b(khol do|kholo|khol|open|launch|start|chalu karo|chalao|karo)\\b"), " ")
            .replace(Regex("(?i)(?:^|\\s)(खोल\\s?दो|खोलो|खोल|चालू\\s?करो|चलाओ|करो|ओपन)(?=\\s|$)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun isExactOpenYouTube(cmd: String): Boolean {
        val c = cmd.trim()
        val exact = setOf(
            "youtube", "open youtube", "launch youtube", "start youtube",
            "youtube open", "youtube kholo", "youtube khol do", "youtube chalu karo",
            "youtube app kholo", "youtube app khol do",
            "यूट्यूब", "यू ट्यूब", "यूट्यूब खोलो", "यूट्यूब खोल दो", "यूट्यूब चालू करो",
            "यूट्यूब चलाओ", "यूट्यूब खोल", "यूट्यूब ओपन", "यूट्यूब app खोलो",
            "youtube खोलो", "youtube खोल दो"
        )
        return c in exact
    }

    private fun isShortDirectYouTubeSearch(cmd: String): Boolean {
        val c = cmd.trim()
        if (isExactOpenYouTube(c)) return false
        val words = c.split(Regex("\\s+")).filter { it.isNotBlank() }
        // Keep local matching only for exact/very short commands (max 4 words) with explicit media intent.
        if (words.size > 4) return false
        val conversational = listOf(
            "bola", "boli", "kya", "maine", "tera", "tere", "teri", "kyu", "kyun", "kyon",
            "q", "na", "nahi", "mat", "galat", "kyunki", "jab", "phir", "fir", "lekin",
            "but", "why", "you", "your", "scroll", "dabao", "dabaya", "kaise", "dikha",
            "स्क्रॉल", "नीचे", "ऊपर", "स्वाइप", "टैप", "बैक", "पीछे", "होम", "क्यों", "क्या"
        )
        if (words.any { it in conversational }) return false
        val explicit = listOf(
            "play", "search", "gaana", "gana", "song", "music", "video",
            "गाना", "गने", "गीत", "वीडियो", "सॉन्ग", "म्यूज़िक", "म्यूजिक",
            "बजाओ", "सुनाओ", "दिखाओ", "खोजो", "सर्च", "चलाओ", "प्ले"
        )
        val hasExplicit = words.any { it in explicit }
        if (!hasExplicit) return false
        val hasYoutube = words.any { it == "youtube" || it == "yt" || it == "यूट्यूब" }
        // "play <song>" / "search <thing>" (short) or "play X on youtube" (short)
        return !c.contains("youtube", ignoreCase = true) && !c.contains("यूट्यूब") ||
            hasYoutube || c.startsWith("play ") || c.startsWith("search ") || c.startsWith("प्ले ")
    }

    private fun cmdPercent(input: String): Int? {
        val digits = input.filter { it.isDigit() }
        return digits.toIntOrNull()?.takeIf { it in 0..100 }
    }

    fun helpText(): String = """
Main tumhari dost bhi hoon aur assistant bhi.
Commands:
- open <app> / <app> kholo
- torch on/off, brightness 40, volume 60
- set alarm 07:30, set timer 60, create meeting <title>
- remember key = value / recall key / list memory
- list files / search file <name>
- generate image <prompt>

Aur normal baat bhi kar sakte ho, main friendly Hinglish me reply karungi.
""".trimIndent()

    companion object {
        private const val TAG = "UltronBrain"
        // In-memory discovered model caches, keyed by API key.
        private val groqModelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
        private val geminiModelCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    }

    private data class Provider(
        val name: String,
        val key: String,
        val endpoint: String,
        val model: String,
        val isGemini: Boolean = false,
        val silentOnQuota: Boolean = false
    )

    private data class HttpReply(val code: Int, val body: String)
    private data class ProviderResult(
        val success: Boolean,
        val text: String? = null,
        val error: String? = null
    )

    private fun activeProviders(): List<Provider> {
        val list = mutableListOf<Provider>()
        ApiKeys.getGroqKey(context).takeIf { it.isNotBlank() }?.let { key ->
            list.add(Provider(
                name = "Groq",
                key = key,
                endpoint = "https://api.groq.com/openai/v1/chat/completions",
                model = groqModelCache[key] ?: "llama-3.3-70b-versatile"
            ))
        }
        Prefs.getApiKey(context).takeIf { it.isNotBlank() }?.let { key ->
            list.add(Provider(
                name = "Gemini",
                key = key,
                endpoint = "https://generativelanguage.googleapis.com/v1beta/models",
                model = geminiModelCache[key] ?: "gemini-2.5-flash",
                isGemini = true
            ))
        }
        Prefs.getMistralApiKey(context).takeIf { it.isNotBlank() }?.let { key ->
            list.add(Provider(
                name = "Mistral",
                key = key,
                endpoint = "https://api.mistral.ai/v1/chat/completions",
                model = "mistral-small-latest",
                silentOnQuota = true
            ))
        }
        Prefs.getGrokApiKey(context).takeIf { it.isNotBlank() }?.let { key ->
            list.add(Provider(
                name = "Grok",
                key = key,
                endpoint = "https://api.x.ai/v1/chat/completions",
                model = "grok-beta"
            ))
        }
        return list
    }

    private fun fetchCompanionReply(userText: String, onReply: (String) -> Unit) {
        val providers = activeProviders()
        if (providers.isEmpty()) {
            onReply("Bhai, upar Settings (Key) button mein apni API keys paste karke Save karo.")
            return
        }
        // Never on the Main thread: NetworkOnMainThreadException would otherwise be swallowed.
        Thread {
            val failures = mutableListOf<String>()
            var reply: String? = null
            try {
                for (provider in providers) {
                    try {
                        val result = callProvider(provider, userText) { discovered ->
                            if (provider.name == "Groq") groqModelCache[provider.key] = discovered
                            else if (provider.name == "Gemini") geminiModelCache[provider.key] = discovered
                        }
                        val text = result.text?.trim().orEmpty()
                        if (result.success && text.isNotEmpty()) {
                            // Execute any AI-returned JSON action; show/speak ONLY the friendly reply.
                            reply = resolveFinalReply(text, userText)
                            break
                        }
                        val err = result.error ?: "empty"
                        val quietSkip = provider.silentOnQuota && (err == "HTTP 402" || err == "HTTP 404")
                        if (!quietSkip) failures.add("${provider.name}: $err")
                    } catch (e: Exception) {
                        failures.add("${provider.name}: ${e.message ?: "error"}")
                    }
                }
            } catch (e: Exception) {
                failures.add("Brain: ${e.message ?: "error"}")
            }
            val finalReply = reply?.trim()?.takeIf { it.isNotEmpty() }
                ?: ("Keys fail ho gayi — " + failures.joinToString(" | ").ifBlank { "all providers unavailable" })
            onReply(finalReply.ifBlank { "Bhai, abhi reply nahi aa paya. Phir se bolo na?" })
        }.start()
    }

    private fun callProvider(
        provider: Provider,
        userText: String,
        onModelDiscovered: (String) -> Unit
    ): ProviderResult {
        return try {
            var model = provider.model
            var attempt = 0
            while (attempt < 2) {
                attempt++
                val endpoint = if (provider.isGemini) {
                    "${provider.endpoint}/$model:generateContent?key=${provider.key}"
                } else provider.endpoint

                val body = if (provider.isGemini) buildGeminiBody(userText) else buildOpenAiBody(model, userText)
                val res = postJson(endpoint, body.toString(), provider.key, bearer = !provider.isGemini)

                if (res.code !in 200..299) {
                    // Auto-model discovery on HTTP 404 for Groq and Gemini.
                    if (res.code == 404 && attempt == 1 &&
                        (provider.name == "Groq" || provider.name == "Gemini")
                    ) {
                        val discovered = if (provider.name == "Groq") {
                            discoverGroqModel(provider.key)
                        } else {
                            discoverGeminiModel(provider.key)
                        }
                        if (!discovered.isNullOrBlank() && discovered != model) {
                            Log.i(TAG, "${provider.name} retrying with discovered model: $discovered")
                            model = discovered
                            onModelDiscovered(discovered)
                            continue
                        }
                    }
                    return ProviderResult(false, error = "HTTP ${res.code}")
                }

                val text = if (provider.isGemini) parseGeminiReply(res.body) else parseOpenAiReply(res.body)
                return if (text.isEmpty()) {
                    ProviderResult(false, error = "empty response")
                } else {
                    ProviderResult(true, text)
                }
            }
            ProviderResult(false, error = "HTTP 404 (no working model)")
        } catch (e: java.net.SocketTimeoutException) {
            ProviderResult(false, error = "timeout")
        } catch (e: Exception) {
            ProviderResult(false, error = e.message ?: "network error")
        }
    }

    private fun buildGeminiBody(userText: String) = org.json.JSONObject().apply {
        put("systemInstruction", org.json.JSONObject().apply {
            put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", companionPrompt)))
        })
        put("contents", org.json.JSONArray().put(org.json.JSONObject().apply {
            put("role", "user")
            put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", userText)))
        }))
        put("generationConfig", org.json.JSONObject().apply {
            put("temperature", 0.8)
            put("maxOutputTokens", 180)
        })
    }

    private fun buildOpenAiBody(model: String, userText: String) = org.json.JSONObject().apply {
        put("model", model)
        put("messages", org.json.JSONArray().apply {
            put(org.json.JSONObject().apply {
                put("role", "system")
                put("content", companionPrompt)
            })
            put(org.json.JSONObject().apply {
                put("role", "user")
                put("content", userText)
            })
        })
        put("temperature", 0.8)
        put("max_tokens", 180)
    }

    private fun parseGeminiReply(raw: String): String =
        org.json.JSONObject(raw).optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text", "")
            ?.trim().orEmpty()

    private fun parseOpenAiReply(raw: String): String =
        org.json.JSONObject(raw).optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "")
            ?.trim().orEmpty()

    private fun postJson(endpoint: String, json: String, apiKey: String, bearer: Boolean): HttpReply {
        val conn = (java.net.URL(endpoint).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (bearer) setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            return readReply(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun getJson(endpoint: String, apiKey: String, bearer: Boolean): HttpReply {
        val conn = (java.net.URL(endpoint).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 12000
            readTimeout = 15000
            if (bearer) setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            return readReply(conn)
        } finally {
            conn.disconnect()
        }
    }

    private fun readReply(conn: java.net.HttpURLConnection): HttpReply {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        return HttpReply(code, raw)
    }

    private fun discoverGroqModel(apiKey: String): String? {
        return try {
            val res = getJson("https://api.groq.com/openai/v1/models", apiKey, bearer = true)
            if (res.code !in 200..299) return null
            val arr = org.json.JSONObject(res.body).optJSONArray("data") ?: return null
            val excluded = listOf("whisper", "tts", "guard", "embedding", "playai")
            val preferred = listOf("llama", "qwen", "gemma", "mixtral")
            var firstChatModel: String? = null
            var preferredModel: String? = null
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.has("active") && !obj.optBoolean("active", true)) continue
                val id = obj.optString("id", "").trim()
                if (id.isEmpty()) continue
                val low = id.lowercase(Locale.ROOT)
                if (excluded.any { low.contains(it) }) continue
                if (firstChatModel == null) firstChatModel = id
                if (preferred.any { low.contains(it) }) {
                    preferredModel = id
                    break
                }
            }
            val found = preferredModel ?: firstChatModel
            Log.i(TAG, "Groq model discovered: $found")
            found
        } catch (e: Exception) {
            Log.w(TAG, "Groq model discovery failed: ${e.message}")
            null
        }
    }

    private fun discoverGeminiModel(apiKey: String): String? {
        return try {
            val res = getJson(
                "https://generativelanguage.googleapis.com/v1beta/models?key=$apiKey",
                apiKey,
                bearer = false
            )
            if (res.code !in 200..299) return null
            val arr = org.json.JSONObject(res.body).optJSONArray("models") ?: return null
            val excluded = listOf("embedding", "tts", "imagen", "veo", "image")
            var bestName: String? = null
            var bestScore = Int.MIN_VALUE
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
                var supports = false
                for (m in 0 until methods.length()) {
                    if (methods.optString(m) == "generateContent") {
                        supports = true
                        break
                    }
                }
                if (!supports) continue
                val id = obj.optString("name", "").trim().removePrefix("models/")
                if (id.isEmpty()) continue
                val low = id.lowercase(Locale.ROOT)
                if (excluded.any { low.contains(it) }) continue
                var score = 0
                if (low.contains("flash")) score += 60
                if (low.contains("2.5")) score += 30
                else if (low.contains("2.0")) score += 15
                if (low.contains("preview")) score -= 10
                if (low.contains("pro")) score += 5
                if (score > bestScore) {
                    bestScore = score
                    bestName = id
                }
            }
            Log.i(TAG, "Gemini model discovered: $bestName")
            bestName
        } catch (e: Exception) {
            Log.w(TAG, "Gemini model discovery failed: ${e.message}")
            null
        }
    }
}
