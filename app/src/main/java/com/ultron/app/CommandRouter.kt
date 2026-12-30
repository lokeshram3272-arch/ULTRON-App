package com.ultron.app

import android.Manifest
import android.app.SearchManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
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
        val speak: Boolean = true,
        val isCodeRequest: Boolean = false,
        val isScreenReadRequest: Boolean = false,
        val isNewsRequest: Boolean = false,
        val isComplexRequest: Boolean = false
    )

    val appLauncher = AppLauncher(context)
    val deviceController = DeviceController(context)
    val memoryManager = MemoryManager(context)
    val ultronMemory = UltronMemory(context)
    private val notesPrefs = context.getSharedPreferences("ultron_notes", Context.MODE_PRIVATE)
    private val shortcutPrefs = context.getSharedPreferences("ultron_shortcuts", Context.MODE_PRIVATE)
    private var shortcutDepth = 0
    val mediaEditor = MediaEditor(context)
    val freeMediaModels = FreeMediaModels()
    val callHandler = CallHandler(context)
    val fileManager = FileManager(context)
    val codingAgent = CodingAgent().apply {
        setApiKeyProvider { Prefs.getApiKey(context) }
    }
    val projectBuilder = ProjectBuilder(context)
    val meetingManager = MeetingManager(context)

    private val companionPromptBase = """
You are Ultron, an Android assistant WITH full device control through the app. NEVER say you cannot open apps, play music, search YouTube, or control the device. Never say you are text-only or cannot access the device.
When the user asks to perform an action, reply with ONLY a JSON object (no markdown):
- Play/search YouTube: {"action":"youtube_search","query":"<search term>","reply":"<short Hindi/Hinglish confirmation>"}
- Open any app: {"action":"open_app","app":"<app name>","reply":"..."}
- Toggle torch/flashlight: {"action":"torch","state":"on|off","reply":"..."}
- Volume/Brightness: {"action":"volume|brightness","value":<0-100>,"reply":"..."}
- Open Settings/WiFi/Network: {"action":"settings","target":"wifi|bluetooth|network|main","reply":"..."}
- Swipe/Scroll/Tap/Screenshot/Lock: {"action":"gesture","type":"scroll_down|scroll_up|swipe_left|swipe_right|tap|back|home|screenshot|lock_screen","reply":"..."}
- Battery/Time/Date: {"action":"system_info","type":"battery|time|date","reply":"..."}
- Alarm/Timer: {"action":"alarm","hour":6,"minute":30,"message":"...","reply":"..."} or {"action":"timer","seconds":300,"reply":"..."}
- Call: {"action":"call","number":"<phone digits or contact name>","reply":"..."}
- SMS: {"action":"sms","phone":"<digits or contact name>","message":"<text>","reply":"..."}
- WhatsApp message: {"action":"whatsapp","phone":"<digits with country code>","message":"<text>","reply":"..."}
- Call/Reply Automation: {"action":"auto_mode","target":"auto_answer|auto_reply","state":"on|off","reply":"..."}
- Media play/pause/next/previous: {"action":"media","control":"play|pause|next|previous","reply":"..."}
- Coding/Website/App request: {"action":"code","prompt":"<user request>","reply":"..."}
If the user is asking to play/search something on YouTube, extract ONLY the clean search query (e.g. `Tamil song`, NOT the whole sentence!) and return {"action":"youtube_search","query":"Tamil song","reply":"<short friendly Hindi/Hinglish reply>"}. If the user is complaining, scolding, or just chatting, DO NOT open YouTube — reply normally and politely in 1-2 short Hindi/Hinglish sentences.
NEVER invent or guess live news, breaking headlines, weather, sports scores, or unknown real-time facts. If live data is unavailable, honestly say you do not have live data right now.
For pure casual chat (hi, kaise ho, jokes), reply normally in 1-2 short friendly Hindi/Hinglish sentences.
""".trimIndent()

    private val complexActionPrompt = """
You are Ultron, an Android assistant WITH full device control. The user gave a complex or multi-step command.
Reply with ONLY a JSON array of actions in the exact order to execute (no markdown, no explanation, no extra text).
Allowed actions:
- {"action":"gesture","type":"home"} (go to home screen)
- {"action":"open_app","app":"<app name>"}
- {"action":"youtube_search","query":"<clean search term>"}
- {"action":"torch","state":"on|off"}
- {"action":"volume|brightness","value":<0-100>}
- {"action":"settings","target":"wifi|bluetooth|network|main"}
- {"action":"gesture","type":"scroll_down|scroll_up|swipe_left|swipe_right|tap|back|home|screenshot|lock_screen"}
- {"action":"system_info","type":"battery|time|date"}
- {"action":"alarm","hour":6,"minute":30,"message":"..."} or {"action":"timer","seconds":300}
- {"action":"call","number":"<phone digits or contact name>"}
- {"action":"sms","phone":"<digits or contact name>","message":"<text>"}
- {"action":"whatsapp","phone":"<digits with country code>","message":"<text>"}
- {"action":"media","control":"play|pause|next|previous"}
- {"action":"code","prompt":"<user request>"}
Each action may include an optional "reply" field with a short friendly Hindi/Hinglish confirmation.
Example for "किधर होम स्क्रीन पर जाकर इंस्टाग्राम ओपन करो":
[{"action":"gesture","type":"home"},{"action":"open_app","app":"instagram","reply":"Lo, home screen se Instagram khol diya! 😊"}]
Return ONLY the JSON array.
""".trimIndent()

    private fun systemPrompt(): String {
        val facts = ultronMemory.getFacts()
        return if (facts.isEmpty()) companionPromptBase
        else "$companionPromptBase\n\nUser facts to remember: ${facts.joinToString("; ")}"
    }

    interface ChatCallback {
        fun onReply(text: String)
    }

    fun processCommand(rawInput: String): String {
        val routed = route(rawInput)
        if (routed.isCodeRequest) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var reply = ""
            handleCodingRequest(rawInput.trim()) { reply = it.text; latch.countDown() }
            try {
                latch.await(45, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
            return reply.ifBlank { "Code banane me issue aaya, phir se try karo na." }
        }
        if (routed.isScreenReadRequest) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var reply = ""
            handleReadScreen { reply = it.text; latch.countDown() }
            try {
                latch.await(35, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
            return reply.ifBlank { "Screen par abhi koi text nahi mila." }
        }
        if (routed.isNewsRequest) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var reply = ""
            handleNewsRequest(rawInput.trim()) { reply = it.text; latch.countDown() }
            try {
                latch.await(35, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
            return reply.ifBlank { "Live news abhi load nahi ho payi, internet check karke phir bolo." }
        }
        if (routed.isComplexRequest) {
            val latch = java.util.concurrent.CountDownLatch(1)
            var reply = ""
            handleComplexRequest(rawInput.trim()) { reply = it.text; latch.countDown() }
            try {
                latch.await(45, java.util.concurrent.TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
            }
            return reply.ifBlank { "Steps complete karne me issue aaya, phir se try karo na." }
        }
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
        if (routed.isCodeRequest) {
            handleCodingRequest(rawInput.trim(), onFinal)
            return
        }
        if (routed.isScreenReadRequest) {
            handleReadScreen(onFinal)
            return
        }
        if (routed.isNewsRequest) {
            handleNewsRequest(rawInput.trim(), onFinal)
            return
        }
        if (routed.isComplexRequest) {
            handleComplexRequest(rawInput.trim(), onFinal)
            return
        }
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

        // User-defined fixed shortcuts run first; recursion guard prevents loops.
        if (shortcutDepth == 0) {
            val mapped = matchedShortcutAction(cmd)
            if (mapped != null) {
                shortcutDepth++
                try {
                    return route(mapped)
                } finally {
                    shortcutDepth--
                }
            }
        }

        return when {
            // Custom fixed command shortcuts (voice/chat management)
            cmd.startsWith("shortcut add ") -> handleShortcutAdd(original)
            cmd == "shortcut list" || cmd == "shortcuts" || cmd == "list shortcuts" -> handleShortcutList()
            cmd.startsWith("shortcut delete ") || cmd.startsWith("shortcut remove ") -> handleShortcutDelete(original)

            // Feature #5: floating overlay bubble toggle
            isOverlayOnCommand(cmd) -> handleOverlayOn()
            isOverlayOffCommand(cmd) -> handleOverlayOff()
            isCameraVisionCommand(cmd) -> handleCameraVisionLaunch(original)
            isVoiceCallScreenCommand(cmd) -> handleVoiceCallScreenLaunch()

            // Call Auto-Attend & SMS/Social Auto-Reply toggles
            isAutoAnswerToggleCommand(cmd) -> handleAutoAnswerToggle(cmd)
            isAutoReplyToggleCommand(cmd) -> handleAutoReplyToggle(cmd)
            isSetAutoReplyMessageCommand(cmd) -> handleSetAutoReplyMessage(original)
            isSetCallGreetingCommand(cmd) -> handleSetCallGreeting(original)

            // Feature #4: wake word toggle + combo routines
            isWakeWordOnCommand(cmd) -> {
                Prefs.setWakeWordEnabled(context, true)
                RouteResult("Wake word ON! Ab main sirf 'Ultron' bulaoge to sununga.", isAction = true)
            }
            isWakeWordOffCommand(cmd) -> {
                Prefs.setWakeWordEnabled(context, false)
                RouteResult("Wake word OFF! Ab main normal mode me sun raha hoon.", isAction = true)
            }
            isGamingModeCommand(cmd) -> handleGamingMode()
            isGoodNightCommand(cmd) -> handleGoodNight()

            // Feature #3: smart memory, quick notes, local coding agent
            isSmartMemorySaveCommand(cmd) -> handleSmartMemorySave(original)
            isMemoryListCommand(cmd) -> handleSmartMemoryList()
            isMemoryClearCommand(cmd) -> {
                ultronMemory.clearFacts()
                RouteResult("Theek hai, saari yaad clear kar di.", isAction = true)
            }
            isNoteSaveCommand(cmd) -> handleNoteSave(original)
            isNoteListCommand(cmd) -> handleNoteList()
            isNoteClearCommand(cmd) -> {
                clearNotes()
                RouteResult("Theek hai, saare notes clear kar diye.", isAction = true)
            }
            isCodingRequestCommand(cmd) -> RouteResult("", isAction = false, isPending = true, isCodeRequest = true)

            // Complex/multi-step sentences: Gemini plans a JSON action array, executed in order.
            isComplexMultiStepCommand(cmd, original) -> RouteResult("", isAction = false, isPending = true, isComplexRequest = true)

            // Permission-first reply: send only after explicit user confirmation.
            UltronNotificationService.pendingReply != null && isReplyConfirmationCommand(cmd) -> handleConfirmedReply()

            // Power menu + Instagram Reels / YouTube Shorts combos
            isPowerMenuCommand(cmd) -> handlePowerMenu()
            isInstagramReelsCommand(cmd) -> handleOpenAndTapCombo("Instagram", "Reels")
            isYouTubeShortsCommand(cmd) -> handleOpenAndTapCombo("YouTube", "Shorts")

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
            isMediaControlCommand(cmd) -> handleMediaControl(cmd)

            // Live news & explicit Google search (before settings/call heuristics)
            isGoogleSearchCommand(cmd) -> handleGoogleSearchCommand(original)
            isNewsCommand(cmd) -> RouteResult("", isAction = false, isPending = true, isNewsRequest = true)

            // Settings / WiFi / Network / Bluetooth (only explicit open/toggle commands)
            isOpenSettingsCommand(cmd) -> {
                val target = when {
                    cmd.contains("bluetooth") || cmd.contains("ब्लूटूथ") -> "bluetooth"
                    cmd.contains("wifi") || cmd.contains("वाईफाई") || cmd.contains("वाई-फाई") -> "wifi"
                    cmd.contains("network") || cmd.contains("internet") || cmd.contains("नेटवर्क") -> "network"
                    else -> "main"
                }
                RouteResult(
                    if (openSettingsTarget(target)) "Lo, $target settings khol di."
                    else "Settings kholne me problem aayi, thoda try karo na.",
                    isAction = true
                )
            }

            // Feature #4: auto-tap by text + screen reader (before generic center-tap gestures)
            isReadScreenCommand(cmd) -> RouteResult("", isAction = false, isPending = true, isScreenReadRequest = true)
            isAutoTapCommand(cmd) -> handleAutoTap(cmd, original)

            // Accessibility gestures: scroll / swipe / tap / click / back
            isGestureCommand(cmd) -> {
                val gestureType = inferGestureType(cmd)
                RouteResult(executeGesture(org.json.JSONObject().put("type", gestureType), ""), isAction = true)
            }

            // Specific app-launch intents ALWAYS win over generic home shortcuts.
            isHomeWithAppLaunch(cmd, original) -> handleHomeThenApp(extractAppNameFromCompound(original))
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

            // 1) Direct Home intent — only when no specific app/gesture was requested.
            isHomeCommand(cmd) -> goHomeDirect()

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

            // 6) Call/SMS helper + quick call + SMS + WhatsApp direct message
            cmd == "last call" -> {
                val e = callHandler.getLastCallEvent()
                RouteResult(if (e == null) "Koi recent call event nahi mila." else "Last call: ${e.state} ${e.incomingNumber ?: ""}", isAction = true)
            }
            cmd.startsWith("reply suggestion ") -> RouteResult(callHandler.suggestReply(original.substringAfter("reply suggestion ", "").trim()), isAction = true)
            isSmsCommand(cmd) -> handleSmsCommand(original)
            isWhatsAppMessageCommand(cmd) -> handleWhatsAppMessage(original)
            isCallCommand(cmd) -> handleCallCommand(cmd, original)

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

            // 10) Coding agent (raw code generated + saved to Downloads/Ultron)
            cmd.startsWith("code ") -> {
                if (original.substringAfter("code ", "").trim().isBlank())
                    RouteResult("Kis code me help chahiye? Batao.", isAction = true)
                else RouteResult("", isAction = false, isPending = true, isCodeRequest = true)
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
            cmd.startsWith("push project ") -> handlePushProjectCommand(original)

            // 12) Meeting/alarm/timer (Hindi + Hinglish + English)
            isAlarmCommand(cmd) || isTimerCommand(cmd) -> handleAlarmOrTimer(cmd, original)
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
            "screenshot", "lock screen", "आवाज़", "ब्राइटनेस", "बैटरी", "स्क्रीनशॉट", "स्क्रीन लॉक",
            "call ", "whatsapp", "pause", "next song", "previous song", "कॉल", "व्हाट्सएप", "अलार्म", "टाइमर",
            "yaad rakh", "kya yaad", "my memories", "memory clear", "note save", "save note", "show notes",
            "mere notes", "notes clear", "website bana", "script bana", "code likho", "याद रख", "नोट", "वेबसाइट",
            "wake word", "gaming mode", "good night", "read screen", "dabao", "गेमिंग मोड", "गुड नाइट", "स्क्रीन पढ़ो", "दबाओ",
            "overlay", "bubble", "ओवरले", "बबल", "taaza khabar", "taza khabar", "latest news", "ताज़ा ख़बर", "ताजा खबर",
            "समाचार", "न्यूज़", "google search", "गूगल सर्च", "sms", "एसएमएस", "auto answer", "auto reply",
            "ऑटो रिप्लाई", "कॉल अटेंड", "camera", "कैमरा", "फेस"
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
            "alarm" -> {
                val h = obj.optInt("hour", -1)
                val m = obj.optInt("minute", 0)
                if (h !in 0..23 || m !in 0..59) "Alarm ka time batao na."
                else {
                    val label = obj.optString("message", "Ultron alarm").ifBlank { "Ultron alarm" }
                    val r = meetingManager.setAlarm(h, m, label)
                    friendlyAction(r, friendly.ifBlank { "Theek hai, ${"%02d:%02d".format(h, m)} par alarm laga diya." })
                }
            }
            "timer" -> {
                val secs = obj.optInt("seconds", obj.optInt("value", -1))
                if (secs < 1) "Timer ka time seconds me batao na."
                else friendlyAction(
                    meetingManager.setTimer(secs, obj.optString("message", "Ultron timer").ifBlank { "Ultron timer" }),
                    friendly.ifBlank { "Done, $secs second ka timer laga diya." }
                )
            }
            "call" -> {
                val target = obj.optString("number", "").ifBlank { obj.optString("name", "") }
                if (target.isBlank()) "Kisko call karna hai, batao na?"
                else handleCallCommand("call $target", "call $target").text
            }
            "sms" -> {
                val msg = obj.optString("message", "").ifBlank { "Hi" }
                val rawPhone = obj.optString("phone", "").trim()
                val contactName = obj.optString("name", "").trim()
                val resolvedPhone = rawPhone.ifBlank {
                    if (contactName.isNotBlank()) lookupContactNumber(contactName).orEmpty() else ""
                }
                if (resolvedPhone.isBlank()) "SMS ke liye number ya sahi contact name batao."
                else callHandler.sendSms(resolvedPhone, msg)
            }
            "auto_mode" -> {
                val target = obj.optString("target", "").lowercase(Locale.ROOT)
                val enable = obj.optString("state", "on").lowercase(Locale.ROOT) !in setOf("off", "false", "band")
                when (target) {
                    "auto_answer" -> handleAutoAnswerToggle(if (enable) "auto answer on" else "auto answer off").text
                    "auto_reply" -> handleAutoReplyToggle(if (enable) "auto reply on" else "auto reply off").text
                    else -> friendly.ifBlank { "Mode update ho gaya." }
                }
            }
            "whatsapp" -> {
                val msg = obj.optString("message", "").ifBlank { "Hi" }
                val rawPhone = obj.optString("phone", "").trim()
                val contactName = obj.optString("name", "").trim()
                val resolvedPhone = rawPhone.ifBlank {
                    if (contactName.isNotBlank()) lookupContactNumber(contactName).orEmpty() else ""
                }
                launchWhatsAppMessage(resolvedPhone, msg, contactName).text
            }
            "media" -> handleMediaControl(obj.optString("control", "play_pause")).text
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

    // ---- Feature #2: alarm/timer, quick call, WhatsApp message, media playback ----

    private val NUMBER_WORDS = mapOf(
        "ek" to 1, "एक" to 1, "do" to 2, "दो" to 2, "teen" to 3, "तीन" to 3,
        "char" to 4, "चार" to 4, "paanch" to 5, "पाँच" to 5, "पांच" to 5, "five" to 5,
        "chhe" to 6, "छह" to 6, "six" to 6, "saat" to 7, "सात" to 7, "seven" to 7,
        "aath" to 8, "आठ" to 8, "eight" to 8, "nau" to 9, "नौ" to 9, "nine" to 9,
        "das" to 10, "दस" to 10, "ten" to 10, "pandrah" to 15, "पंद्रह" to 15,
        "bees" to 20, "बीस" to 20, "twenty" to 20, "tis" to 30, "तीस" to 30,
        "thirty" to 30, "chalis" to 40, "चालीस" to 40, "forty" to 40,
        "pachas" to 50, "पचास" to 50, "fifty" to 50, "sixty" to 60, "साठ" to 60
    )

    private fun normalizeDigits(raw: String): String {
        var s = raw.map { ch ->
            if (ch in '\u0966'..'\u096F') ('0'.code + (ch - '\u0966')).toChar() else ch
        }.joinToString("")
        val pattern = Regex(
            "(?<![a-z0-9])(" + NUMBER_WORDS.keys.joinToString("|") + ")(?![a-z0-9])",
            RegexOption.IGNORE_CASE
        )
        s = pattern.replace(s) { m -> NUMBER_WORDS[m.value.lowercase(Locale.ROOT)]?.toString() ?: m.value }
        return s.replace(Regex("\\s+"), " ")
    }

    private fun isAlarmCommand(cmd: String): Boolean =
        cmd.contains("alarm") || cmd.contains("अलार्म") ||
            Regex("\\b(baje|bajne|o'clock)\\b").containsMatchIn(" $cmd ") || cmd.contains("बजे")

    private fun isTimerCommand(cmd: String): Boolean =
        cmd.contains("timer") || cmd.contains("टाइमर") || cmd.contains("टैमर")

    private fun handleAlarmOrTimer(cmd: String, original: String): RouteResult =
        if (isTimerCommand(cmd)) handleTimerCommand(original) else handleAlarmCommand(original)

    private fun handleTimerCommand(original: String): RouteResult {
        val norm = normalizeDigits(original)
        val padded = " $norm "
        val unitSeconds = when {
            listOf("hour", "hours", "घंटा", "घंटे").any { padded.contains(it) } -> 3600
            listOf("minute", "minutes", "min", "mins", "मिनट", "मिनटों", "मिन्ट").any { padded.contains(it) } -> 60
            else -> 1
        }
        val unitName = if (unitSeconds == 3600) "hour" else if (unitSeconds == 60) "minute" else "second"
        val num = Regex("(\\d{1,4})").find(norm)?.groupValues?.get(1)?.toIntOrNull()
        val secs = if (num == null) null else (num * unitSeconds).coerceIn(1, 86400)
        if (secs == null || num == null) {
            return RouteResult("Timer ka time batao, jaise '10 minute ka timer lagao'.", isAction = true)
        }
        val label = norm
            .replace(Regex("(?i)\\b(set|timer|for|lagao|laga|karo|minute|minutes|min|mins|second|seconds|sec|hour|hours)\\b"), " ")
            .replace(Regex("(टाइमर|लगाओ|लगाना|करो|मिनट|मिनटों|मिन्ट|सेकंड|सेकंड्स|घंटा|घंटे|का|के|की)"), " ")
            .replace(Regex("\\d+"), " ")
            .replace(Regex("\\s+"), " ").trim()
            .ifBlank { "Ultron timer" }
        val friendly = "Done, $num $unitName${if (num > 1) "s" else ""} ka timer laga diya."
        return RouteResult(friendlyAction(meetingManager.setTimer(secs, label), friendly), isAction = true)
    }

    private fun handleAlarmCommand(original: String): RouteResult {
        val norm = normalizeDigits(original)
        val padded = " $norm "
        val amPm = Regex("\\b(am|pm)\\b", RegexOption.IGNORE_CASE).find(norm)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
        val evening = listOf("pm", "रात", "शाम", "साँध्य", "सांध्य", "evening", "night").any { padded.contains(it) }
        val morning = listOf("am", "सुबह", "subah", "morning").any { padded.contains(it) }

        var hour: Int? = null
        var minute = 0
        var timeToken = ""
        val colon = Regex("(\\d{1,2})\\s*[:.]\\s*(\\d{2})").find(norm)
        val baje = Regex("(\\d{1,2})\\s*(?:baje|बजे|बजता|o'clock)", RegexOption.IGNORE_CASE).find(norm)
        if (colon != null) {
            hour = colon.groupValues[1].toIntOrNull()
            minute = colon.groupValues[2].toIntOrNull() ?: 0
            timeToken = colon.value
        } else if (baje != null) {
            hour = baje.groupValues[1].toIntOrNull()
            timeToken = baje.value
            val extraMin = Regex("(?:baje|बजे)\\s*(\\d{1,2})\\s*(?:minute|min|मिनट|मिन्ट)", RegexOption.IGNORE_CASE).find(norm)
            if (extraMin != null) minute = extraMin.groupValues[1].toIntOrNull() ?: 0
        } else {
            val bare = Regex("(?:alarm|अलार्म|set|for)\\s*(?:for\\s*)?(\\d{1,2})\\b", RegexOption.IGNORE_CASE).find(norm)
            hour = bare?.groupValues?.get(1)?.toIntOrNull()
            if (bare != null) timeToken = bare.value
        }
        if (hour == null || hour !in 0..23 || minute !in 0..59) {
            return RouteResult("Alarm ka time batao, jaise 'subah 6 baje ka alarm lagao'.", isAction = true)
        }
        if (hour in 1..11 && (amPm == "pm" || (amPm == null && evening))) hour += 12
        if (hour == 12 && (amPm == "am" || (amPm == null && morning))) hour = 0

        val label = (if (timeToken.isNotBlank()) norm.substringAfter(timeToken, "") else "")
            .replace(Regex("(?i)\\b(ka|ke|ki|alarm|lagao|laga|karo|set|for|baje|am|pm)\\b"), " ")
            .replace(Regex("(अलार्म|लगाओ|लगाना|करो|बजे|का|के|की|सुबह|रात|शाम|समय)"), " ")
            .replace(Regex("\\s+"), " ").trim()
            .ifBlank { "Ultron alarm" }
        val raw = meetingManager.setAlarm(hour, minute, label)
        return RouteResult(friendlyAction(raw, "Theek hai, ${"%02d:%02d".format(hour, minute)} par alarm laga diya."), isAction = true)
    }

    private fun isCallCommand(cmd: String): Boolean {
        val c = cmd.trim()
        val padded = " $c "
        val hasQuestionWords = listOf(
            "kya", "kyu", "kyun", "kyon", "kaise", "permission", "setting", "issue", "problem",
            "क्या", "क्यों", "कैसे", "परमिशन", "दिक्कत", "समस्या"
        ).any { padded.contains(" $it ") || c.contains(it) }
        val hasPhoneDigits = extractPhoneNumber(normalizeDigits(c)) != null
        val explicitVerb = listOf(
            "call karo", "call lagao", "call karna", "call karke", "dial ", "make a call",
            "कॉल करो", "कॉल लगाओ", "कॉल कर", "कॉल लगाना", "फोन करो", "फोन लगाओ", "फ़ोन करो", "फ़ोन लगाओ"
        ).any { c.contains(it) }
        val prefixMatch = Regex("^\\s*(call|dial|कॉल|फोन|फ़ोन)\\b").containsMatchIn(c)
        val suffixMatch = Regex("\\b(call|dial)\\s*$").containsMatchIn(c) ||
            listOf(" को कॉल", " को फोन", " को फ़ोन", " पर कॉल").any { c.contains(it) }
        if (explicitVerb || hasPhoneDigits && (padded.contains(" call ") || c.contains("कॉल") || c.contains("फोन") || c.contains("फ़ोन"))) {
            return true
        }
        return !hasQuestionWords && (prefixMatch || suffixMatch)
    }

    private fun handleCallCommand(cmd: String, original: String): RouteResult {
        val norm = normalizeDigits(original)
        val phone = extractPhoneNumber(norm)
        if (phone != null) {
            return launchDialer(phone, "Lo, $phone ka dialer khol diya — call button dabao.")
        }
        val name = original
            .replace(Regex("(?i)\\b(call|karo|lagao|laga|to|dial|phone|please|mujhe|ko|par|pe)\\b"), " ")
            .replace(Regex("(?<![\\u0900-\\u097F])(कॉल|क़ॉल|फोन|फ़ोन|करो|लगाओ|लगाना|को|पर|पे|मुझे|प्लीज़|प्लीज)(?![\\u0900-\\u097F])"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val number = if (name.isNotBlank()) lookupContactNumber(name) else null
        return if (number != null) {
            launchDialer(number, "Lo, $name ($number) ka dialer khol diya — call button dabao.")
        } else {
            RouteResult("Number ya contact ka naam nahi mila. Sahi number ya contact name batao, main dialer khol dunga.", isAction = true)
        }
    }

    private fun launchDialer(number: String, @Suppress("UNUSED_PARAMETER") reply: String): RouteResult {
        val clean = number.filter { it.isDigit() || it == '+' }
        if (clean.isBlank()) return RouteResult("Number ya contact ka naam nahi mila.", isAction = true)
        return RouteResult(callHandler.placeCall(clean), isAction = true)
    }

    private fun isSmsCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        val hasSms = listOf(" sms ", " एसएमएस ", " text message ").any { c.contains(it) } ||
            cmd.startsWith("sms ") || cmd.startsWith("send sms ")
        val hasSend = listOf("bhejo", "bhej", "send", "karo", "भेजो", "भेज", "करो").any { cmd.contains(it) }
        val isToggle = cmd.contains("reply on") || cmd.contains("reply off") ||
            cmd.contains("रिप्लाई ऑन") || cmd.contains("रिप्लाई ऑफ")
        return hasSms && hasSend && !isToggle
    }

    private fun handleSmsCommand(original: String): RouteResult {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return RouteResult("SMS bhejne ke liye SEND_SMS permission chahiye — screen par CALL/REPLY chip ya App Settings me allow karo.", isAction = true)
        }
        val stripped = original
            .replace(Regex("(?i)\\b(send|sms|text|message|msg|bhejo|bhej|karo|kar|to|ko|par|pe)\\b"), " ")
            .replace(Regex("(?<![\\u0900-\\u097F])(एसएमएस|मैसेज|संदेश|भेजो|भेज|करो|को|पर|पे)(?![\\u0900-\\u097F])"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val norm = normalizeDigits(stripped)
        var phone = extractPhoneNumber(norm)
        var msg = stripped.replace(Regex("(?:\\+?\\d[\\d\\s\\-()]{6,22})"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (phone == null && msg.isNotBlank()) {
            val words = msg.split(" ").filter { it.isNotBlank() }
            if (words.isNotEmpty()) {
                val found = lookupContactNumber(words.first())
                if (found != null) {
                    phone = found
                    msg = words.drop(1).joinToString(" ").trim()
                }
            }
        }
        if (phone.isNullOrBlank()) return RouteResult("SMS kisko bhejna hai? Number ya contact name ke saath message bolo.", isAction = true)
        if (msg.isBlank()) return RouteResult("SMS me kya likhna hai, message bhi batao na.", isAction = true)
        return RouteResult(callHandler.sendSms(phone, msg), isAction = true)
    }

    private fun isAutoAnswerToggleCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "auto answer", "call attend", "auto attend", "call auto", "auto call",
            "कॉल ऑटो", "ऑटो अटेंड", "कॉल उठाना", "ऑटो कॉल"
        ).any { c.contains(it) } && listOf("on", "off", "enable", "disable", "ऑन", "ऑफ", "ऑफ़", "चालू", "बंद").any { c.contains(it) }
    }

    private fun handleAutoAnswerToggle(cmd: String): RouteResult {
        val off = listOf("off", "disable", "band", "ऑफ", "ऑफ़", "बंद").any { " $cmd ".contains(it) }
        Prefs.setAutoAnswerEnabled(context, !off)
        if (off) return RouteResult("Call auto-attend OFF kar diya.", isAction = true)
        val hasAns = ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) == PackageManager.PERMISSION_GRANTED
        val hasState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        return if (hasAns && hasState) {
            RouteResult("Call Screening (CALL AUTO) ON! Incoming call par greeting bolega, caller ka message sun kar summary bataega.", isAction = true)
        } else {
            RouteResult("Call auto-attend ON kar diya, par ANSWER_PHONE_CALLS / READ_PHONE_STATE permission chahiye — screen par CALL chip dabao.", isAction = true)
        }
    }

    private fun isAutoReplyToggleCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "auto reply", "sms reply", "ऑटो रिप्लाई", "एसएमएस रिप्लाई", "मैसेज रिप्लाई"
        ).any { c.contains(it) } && listOf("on", "off", "enable", "disable", "ऑन", "ऑफ़", "ऑफ", "चालू", "बंद").any { c.contains(it) }
    }

    private fun handleAutoReplyToggle(cmd: String): RouteResult {
        val off = listOf("off", "disable", "band", "ऑफ", "ऑफ़", "बंद").any { " $cmd ".contains(it) }
        Prefs.setAutoReplyEnabled(context, !off)
        if (off) return RouteResult("Auto-reply (SMS/Social) OFF kar diya.", isAction = true)
        val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        val nlEnabled = try {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                .orEmpty().contains(context.packageName, ignoreCase = true)
        } catch (_: Exception) { false }
        val notes = mutableListOf<String>()
        if (!hasSms) notes.add("SEND_SMS allow karo (REPLY chip)")
        if (!nlEnabled) notes.add("NL ON karo (Notification Access)")
        return if (notes.isEmpty()) {
            RouteResult("Auto-reply ON! Normal DM aane par pehle permission lunga, phir Gemini se reply bhejunga.", isAction = true)
        } else {
            RouteResult("Auto-reply ON kar diya. Poori tarah chalne ke liye: ${notes.joinToString(" aur ")}.", isAction = true)
        }
    }

    private fun isReplyConfirmationCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "haan bhej do", "हाँ भेज दो", "हां भेज दो", "han bhej do",
            "yes send", "reply kar do", "haan reply kar do"
        ).any { c.contains(it) }
    }

    /** Generates a short friendly Hinglish reply via Gemini/providers and sends ONLY after user confirmation. */
    private fun handleConfirmedReply(): RouteResult {
        val pending = UltronNotificationService.pendingReply
            ?: return RouteResult("Abhi koi pending reply nahi hai.", isAction = true)
        val prompt = "You are Ultron replying to a direct message on ${pending.packageName}. " +
            "${pending.senderName} wrote: \"${pending.messageText}\". " +
            "Write ONE short, friendly, natural Hinglish reply (max 15 words). " +
            "No quotes, no markdown, no explanation."
        val latch = java.util.concurrent.CountDownLatch(1)
        var generated = ""
        Thread {
            for (provider in activeProviders()) {
                try {
                    val res = callProvider(
                        provider,
                        prompt,
                        codeMode = true,
                        codeSystem = "You write short friendly Hinglish chat replies only."
                    )
                    val text = res.text?.trim().orEmpty()
                    if (res.success && text.isNotEmpty()) {
                        generated = sanitizeRefusal(text).replace(Regex("^[\"']|[\"']$"), "").trim()
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Reply generation failed (${provider.name}): ${e.message}")
                }
            }
            latch.countDown()
        }.start()
        try {
            latch.await(20, java.util.concurrent.TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
        }
        val reply = generated.ifBlank { "Theek hai bhai, thodi der baat karte hain! 😊" }
        val sent = UltronNotificationService.sendPendingReply(reply)
        return RouteResult(
            if (sent) "Theek hai, ${pending.senderName} ko reply bhej diya: '$reply'"
            else "Reply bhejne me issue aaya — notification action abhi available nahi hai.",
            isAction = true
        )
    }

    private fun isPowerMenuCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "power menu", "power button", "phone band karne ka option",
            "पावर मेन्यू", "पावर बटन", "फ़ोन बंद करने का ऑप्शन", "फोन बंद करने का ऑप्शन"
        ).any { c.contains(it) }
    }

    private fun handlePowerMenu(): RouteResult {
        val svc = requireAccessibilityService("power menu")
            ?: return RouteResult(accessibilityUnavailableMessage("power menu"), isAction = true)
        val ok = try { svc.doPowerDialog() } catch (e: Exception) {
            Log.w(TAG, "Power dialog failed: ${e.message}")
            false
        }
        return RouteResult(
            if (ok) "Lo, power menu khol diya." else "Power menu abhi nahi khul paya, phir se try karo na.",
            isAction = true
        )
    }

    private fun isInstagramReelsCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "instagram reels", "insta reels", "instagram khol kar reels",
            "instagram kholo reels", "इंस्टाग्राम रील्स"
        ).any { c.contains(it) }
    }

    private fun isYouTubeShortsCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "youtube shorts", "yt shorts", "youtube khol kar shorts",
            "यूट्यूब शॉर्ट्स"
        ).any { c.contains(it) }
    }

    private fun handleOpenAndTapCombo(appQuery: String, tabText: String): RouteResult {
        val svc = requireAccessibilityService("$tabText kholne ke liye")
            ?: return RouteResult(accessibilityUnavailableMessage("$tabText kholne ke liye"), isAction = true)
        val opened = appLauncher.openApp(appQuery)
        if (opened.contains("nahi mila", ignoreCase = true) || opened.contains("error", ignoreCase = true)) {
            return RouteResult(opened, isAction = true)
        }
        Thread {
            try { Thread.sleep(1800L) } catch (_: InterruptedException) { return@Thread }
            val ok = try { svc.clickNodeByText(tabText) } catch (e: Exception) {
                Log.w(TAG, "Combo tap '$tabText' failed: ${e.message}")
                false
            }
            Log.i(TAG, "Combo $appQuery -> $tabText click: $ok")
        }.start()
        return RouteResult("Lo, $appQuery khol kar $tabText par ja raha hoon.", isAction = true)
    }

    private fun isSetAutoReplyMessageCommand(cmd: String): Boolean =
        cmd.startsWith("set auto reply ") || cmd.startsWith("auto reply message ")

    private fun handleSetAutoReplyMessage(original: String): RouteResult {
        val msg = original.substringAfter("reply ", "").trim()
        if (msg.isBlank()) return RouteResult("Auto-reply ka message text batao na.", isAction = true)
        Prefs.setAutoReplyMessage(context, msg)
        return RouteResult("Auto-reply message save ho gaya: $msg", isAction = true)
    }

    private fun isSetCallGreetingCommand(cmd: String): Boolean =
        cmd.startsWith("set call greeting ") || cmd.startsWith("call greeting ")

    private fun handleSetCallGreeting(original: String): RouteResult {
        val msg = original.substringAfter("greeting ", "").trim()
        if (msg.isBlank()) return RouteResult("Call greeting ka text batao na.", isAction = true)
        Prefs.setCallGreeting(context, msg)
        return RouteResult("Call greeting save ho gaya: $msg", isAction = true)
    }

    private fun isCameraVisionCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "camera dekho", "camera kholo", "mera face dekho", "face dekho", "take photo",
            "photo dekho", "कैमरा खोलो", "कैमरा देखो", "मेरा चेहरा देखो", "चेहरा देखो", "फोटो देखो"
        ).any { c.contains(it) }
    }

    private fun handleCameraVisionLaunch(original: String): RouteResult {
        return try {
            context.startActivity(Intent(context, MainActivity::class.java).apply {
                putExtra("extra_open_camera", true)
                putExtra("extra_camera_prompt", original)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
            RouteResult("Camera khol raha hoon — photo click karo, main dekh kar bataunga.", isAction = true)
        } catch (e: Exception) {
            RouteResult("Camera screen open nahi ho payi: ${e.message}", isAction = true)
        }
    }

    private fun isVoiceCallScreenCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf("voice call screen", "call orb", "वॉइस कॉल स्क्रीन").any { c.contains(it) }
    }

    private fun handleVoiceCallScreenLaunch(): RouteResult {
        return try {
            context.startActivity(Intent(context, VoiceCallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
            RouteResult("Voice call screen khol di.", isAction = true)
        } catch (e: Exception) {
            RouteResult("Voice call screen open nahi ho payi: ${e.message}", isAction = true)
        }
    }

    private fun handlePushProjectCommand(original: String): RouteResult {
        val body = original.substringAfter("push project ", "").trim()
        val parts = body.split(Regex("\\s+to\\s+", RegexOption.IGNORE_CASE), limit = 2)
        if (parts.size < 2) return RouteResult("Format: push project <name> to <owner/repo>", isAction = true)
        val projectName = parts[0].trim()
        val repo = parts[1].trim()
        val root = File(context.getExternalFilesDir(null) ?: context.filesDir, "projects/$projectName")
        if (!root.exists()) return RouteResult("Project '$projectName' nahi mila.", isAction = true)
        val res = projectBuilder.pushToGitHub(
            root,
            ProjectBuilder.GitHubPushConfig(repoFullName = repo) { Prefs.getGitHubToken(context) }
        )
        return RouteResult(res, isAction = true)
    }

    private fun extractPhoneNumber(input: String): String? {
        for (m in Regex("(?:\\+?\\d[\\d\\s\\-()]{6,22})").findAll(input)) {
            val digits = m.value.filter { it.isDigit() }
            if (digits.length in 7..15) return digits
        }
        return null
    }

    private fun lookupContactNumber(name: String): String? {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$name%"),
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.filter { it.isDigit() || it == '+' }?.ifBlank { null }
                else null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Contact lookup failed: ${e.message}")
            null
        }
    }

    private fun isWhatsAppMessageCommand(cmd: String): Boolean {
        val hasApp = listOf("whatsapp", "व्हाट्सएप", "वाट्सएप", "वाट्सऐप", "wp").any { cmd.contains(it) }
        if (!hasApp) return false
        val hasSend = listOf(
            "message", "msg", "bhejo", "भेजो", "send", "भेज", "text", "karo", "करो", "bolo", "बोलो", "likho", "लिखो"
        ).any { cmd.contains(it) }
        val hasQuestion = listOf("kya", "kyu", "kaise", "permission", "क्या", "क्यों", "कैसे").any { " $cmd ".contains(" $it ") }
        return hasSend && !hasQuestion
    }

    private fun handleWhatsAppMessage(original: String): RouteResult {
        val stripped = original
            .replace(Regex("(?i)\\b(send|whatsapp|wp|par|to|pe|per|mein|me|ko|message|msg|bhejo|bhej|text|kar|karo|lagao|bolo)\\b"), " ")
            .replace(Regex("(?<![\\u0900-\\u097F])(व्हाट्सएप|वाट्सएप|वाट्सऐप|को|मैसेज|संदेश|भेजो|भेज|करो|करें|बोलो|पर|पे|में|मे|सीधा)(?![\\u0900-\\u097F])"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val norm = normalizeDigits(stripped)
        var phoneRaw = extractPhoneNumber(norm)
        var contactName = ""
        var msg = stripped.replace(Regex("(?:\\+?\\d[\\d\\s\\-()]{6,22})"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (phoneRaw == null && msg.isNotBlank()) {
            val words = msg.split(" ").filter { it.isNotBlank() }
            if (words.isNotEmpty()) {
                val firstFound = lookupContactNumber(words.first())
                if (firstFound != null) {
                    phoneRaw = firstFound
                    contactName = words.first()
                    msg = words.drop(1).joinToString(" ").trim()
                }
            }
        }
        return launchWhatsAppMessage(phoneRaw.orEmpty(), msg.ifBlank { "Hi" }, contactName)
    }

    private fun launchWhatsAppMessage(phone: String, message: String, contactName: String): RouteResult {
        var number = phone.filter { it.isDigit() }
        if (number.length == 10) number = "91$number"
        val url = if (number.isNotBlank())
            "https://api.whatsapp.com/send?phone=$number&text=${Uri.encode(message)}"
        else "https://api.whatsapp.com/send?text=${Uri.encode(message)}"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "WhatsApp package launch failed, retrying chooser: ${e.message}")
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
                true
            } catch (e2: Exception) {
                Log.w(TAG, "WhatsApp launch failed: ${e2.message}")
                false
            }
        }
        val who = contactName.ifBlank { number }
        if (ok && number.isNotBlank() && UltronAccessibilityService.instance != null) {
            Handler(Looper.getMainLooper()).postDelayed({
                try {
                    UltronAccessibilityService.instance?.clickWhatsAppSendButton()
                } catch (e: Exception) {
                    Log.w(TAG, "WhatsApp auto-send tap failed: ${e.message}")
                }
            }, 1600L)
        }
        val autoSendReady = ok && number.isNotBlank() && UltronAccessibilityService.instance != null
        val reply = when {
            number.isNotBlank() && autoSendReady -> "Lo, WhatsApp par $who ko message khol diya aur Send daba raha hoon."
            number.isNotBlank() -> "Lo, WhatsApp par $who ko message ready hai — bhejne ke liye tap karo."
            else -> "Number nahi mila, WhatsApp me contact select karke message bhejo."
        }
        return if (ok) RouteResult(reply, isAction = true)
        else RouteResult("WhatsApp kholne me issue aaya, phir se try karo na.", isAction = true)
    }

    private fun isMediaControlCommand(cmd: String): Boolean {
        val c = cmd.trim()
        return c in setOf(
            "play", "pause", "resume", "next", "previous", "play music", "pause music",
            "gaana roko", "gaana chalu karo", "gaana play karo", "gaana pause karo", "gaana badlo",
            "song roko", "pause song", "pause video",
            "next song", "next track", "agla gaana", "agla song",
            "previous song", "previous track", "pichla gaana", "pichla song",
            "गाना रोको", "गाना चालू करो", "गाना बजाओ", "अगला गाना", "पिछला गाना",
            "अगला सॉन्ग", "पिछला सॉन्ग", "सॉन्ग रोको"
        )
    }

    private fun handleMediaControl(cmd: String): RouteResult {
        val c = cmd.trim()
        val keyCode = when {
            listOf("next", "agla", "अगला").any { c.contains(it) } -> KeyEvent.KEYCODE_MEDIA_NEXT
            listOf("previous", "pichla", "पिछला").any { c.contains(it) } -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            val msg = when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> "Agla gaana laga diya."
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "Pichla gaana laga diya."
                else -> if (listOf("pause", "roko", "रोको").any { c.contains(it) }) "Gaana pause kar diya."
                else "Play kar diya."
            }
            RouteResult(msg, isAction = true)
        } catch (e: Exception) {
            Log.w(TAG, "Media key dispatch failed: ${e.message}")
            RouteResult("Media control abhi nahi ho paya, phir se try karo na.", isAction = true)
        }
    }

    // ---- Feature #5: floating overlay bubble toggle ----

    private fun isOverlayOnCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "overlay on", "floating button on", "bubble on", "floating bubble on",
            "ओवरले ऑन", "फ़्लोटिंग बटन ऑन", "फ्लोटिंग बटन ऑन", "बबल ऑन"
        ).any { c.contains(it) }
    }

    private fun isOverlayOffCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "overlay off", "floating button off", "bubble off", "floating bubble off",
            "ओवरले ऑफ", "ओवरले ऑफ़", "फ़्लोटिंग बटन ऑफ", "फ्लोटिंग बटन ऑफ", "बबल ऑफ"
        ).any { c.contains(it) }
    }

    private fun handleOverlayOn(): RouteResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                )
            } catch (e: Exception) {
                Log.w(TAG, "Overlay settings launch failed: ${e.message}")
            }
            return RouteResult(
                "Display over other apps permission ON karo. Phir main floating bubble dikha dunga.",
                isAction = true
            )
        }
        return try {
            Prefs.setOverlayBootEnabled(context, true)
            ContextCompat.startForegroundService(context, Intent(context, UltronOverlayService::class.java))
            RouteResult("Floating Ultron bubble ON! Kisi bhi app par tap karke bulao.", isAction = true)
        } catch (e: Exception) {
            Log.w(TAG, "Overlay start failed: ${e.message}")
            RouteResult("Overlay start nahi ho paya: ${e.message}", isAction = true)
        }
    }

    private fun handleOverlayOff(): RouteResult {
        return try {
            Prefs.setOverlayBootEnabled(context, false)
            context.stopService(Intent(context, UltronOverlayService::class.java))
            RouteResult("Floating bubble OFF kar diya.", isAction = true)
        } catch (e: Exception) {
            Log.w(TAG, "Overlay stop failed: ${e.message}")
            RouteResult("Overlay band nahi ho paya: ${e.message}", isAction = true)
        }
    }

    // ---- Feature #4: wake word toggles, auto-tap by text, screen reader, combo routines ----

    private fun isWakeWordOnCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "wake word on", "wake word enable", "enable wake word", "sirf ultron par suno",
            "सिर्फ अल्ट्रॉन पर सुनो", "वेक वर्ड ऑन", "वेक वर्ड चालू"
        ).any { c.contains(it) }
    }

    private fun isWakeWordOffCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "wake word off", "wake word disable", "disable wake word", "normal mode",
            "सामान्य मोड", "नॉर्मल मोड", "वेक वर्ड ऑफ", "वेक वर्ड बंद"
        ).any { c.contains(it) }
    }

    private fun isGamingModeCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return c.contains("gaming mode") || c.contains("गेमिंग मोड")
    }

    private fun handleGamingMode(): RouteResult {
        deviceController.setVolume(85)
        if (Settings.System.canWrite(context)) {
            try {
                Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                Settings.System.putInt(
                    context.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    (0.85f * 255).toInt()
                )
            } catch (e: Exception) {
                Log.w(TAG, "Gaming mode brightness failed: ${e.message}")
            }
        }
        val launched = try {
            val intent = context.packageManager.getLaunchIntentForPackage("com.pubg.imobile")
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else false
        } catch (e: Exception) {
            Log.w(TAG, "BGMI direct launch failed: ${e.message}")
            false
        }
        if (!launched) appLauncher.openApp("battlegrounds")
        return RouteResult("Gaming mode ON! BGMI khol raha hoon.", isAction = true)
    }

    private fun isGoodNightCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return c.contains("good night") || c.contains("गुड नाइट") || c.contains("गुडनाइट") ||
            c.contains("शुभ रात्रि") || c.contains("shubh ratri")
    }

    private fun handleGoodNight(): RouteResult {
        deviceController.torchOff()
        deviceController.setVolume(15)
        return RouteResult("Good night bhai, rest karo!", isAction = true)
    }

    private fun extractAutoTapTarget(cmd: String, original: String): String? {
        val c = cmd.trim()
        val orig = original.trim()
        if (c.startsWith("click ") || c.startsWith("tap ")) {
            return orig.substringAfter(' ').trim()
                .replace(Regex("(?i)\\s*(button|बटन|par|pe|per|pai|dabao|kar|karo|click|tap| करो| दबाओ)\\s*$"), "")
                .replace(Regex("(बटन|पर|पे|करो|दबाओ|दबाइए)\\s*$"), " ")
                .replace(Regex("\\s+"), " ").trim().ifBlank { null }
        }
        val suffixes = listOf(" dabao", " दबाओ", " dabayen", " दबाइए", " dabao na", " click karo", " tap karo")
        for (s in suffixes) {
            if (c.endsWith(s)) {
                return orig.removeSuffix(s).trim()
                    .replace(Regex("(?i)^(zara |ज़रा |जरा |please |प्लीज़ |प्लीज )+"), "")
                    .replace(Regex("\\s+(button|बटन)$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\s+"), " ").trim().ifBlank { null }
            }
        }
        return null
    }

    private fun isAutoTapCommand(cmd: String): Boolean = extractAutoTapTarget(cmd, cmd) != null

    private fun handleAutoTap(cmd: String, original: String): RouteResult {
        val target = extractAutoTapTarget(cmd, original) ?: return RouteResult("Kya dabana hai, batao na?", isAction = true)
        val svc = requireAccessibilityService("text par tap")
            ?: return RouteResult(accessibilityUnavailableMessage("text par tap"), isAction = true)
        val ok = try { svc.clickNodeByText(target) } catch (e: Exception) {
            Log.w(TAG, "Auto-tap by text failed: ${e.message}")
            false
        }
        return RouteResult(
            if (ok) "Lo, '$target' par tap kar diya."
            else "'$target' wala button screen par nahi mila, phir se try karo na.",
            isAction = true
        )
    }

    private fun isReadScreenCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "read screen", "screen padho", "screen padho na", "screen read karo", "screen reader",
            "kya screen par hai", "screen par kya hai",
            "स्क्रीन पढ़ो", "स्क्रीन पढ़िए", "स्क्रीन पढ़ना", "स्क्रीन पर क्या है", "स्क्रीन रीड"
        ).any { c.contains(it) }
    }

    private fun handleReadScreen(onFinal: (RouteResult) -> Unit) {
        val svc = requireAccessibilityService("screen read")
        if (svc == null) {
            onFinal(RouteResult(accessibilityUnavailableMessage("screen read"), isAction = true))
            return
        }
        val text = try { svc.readScreenText() } catch (e: Exception) {
            Log.w(TAG, "Screen read failed: ${e.message}")
            ""
        }
        if (text.isBlank()) {
            onFinal(RouteResult("Screen par abhi koi text nahi mila.", isAction = true))
            return
        }
        if (text.length <= 220) {
            onFinal(RouteResult(text, isAction = true))
            return
        }
        fetchCompanionReply("Summarize this phone screen in 2 short Hinglish lines only, no extra text:\n\n$text") { summary ->
            val safe = summary.trim().ifBlank { text.take(220) }
            onFinal(RouteResult(safe, isAction = true))
        }
    }

    // ---- Feature #3: smart memory, quick notes, local coding agent & Downloads/Ultron saver ----

    private fun isSmartMemorySaveCommand(cmd: String): Boolean {
        if (cmd.contains("=")) return false // keep the legacy "remember key = value" route
        if (cmd.startsWith("do you remember") || cmd.contains("kya yaad") || cmd.contains("क्या याद")) return false
        val c = " $cmd "
        return c.contains("remember ") || c.contains("yaad rakh") ||
            c.contains("याद रख") || c.contains("save fact") || c.contains("fact save") ||
            c.contains("स्मृति में")
    }

    private fun handleSmartMemorySave(original: String): RouteResult {
        val fact = original.trim()
            .replace(Regex("(?i)^\\s*(please\\s+|zara\\s+)?(remember\\s+(that\\s+)?|save\\s+fact\\s*(that\\s+)?|yaad\\s+rakhna\\s*(ki\\s+)?|yaad\\s+rakh\\s+le\\s*(ki\\s+)?|fact\\s+save\\s*(karo\\s+)?)\\s*[:\\-]?\\s*"), "")
            .replace(Regex("(?i)\\s+(yaad\\s+rakhna|yaad\\s+rakh\\s+le|save\\s+karo|remember\\s+this)$"), "")
            .replace(Regex("(याद\\s+रखना|याद\\s+रख\\s+ले|सेव\\s+करो|फैक्ट\\s+सेव|फ़ैक्ट\\s+सेव|कि\\s*$)"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('"', '\'', ',', '.')
        if (fact.isBlank() || fact.length < 2) {
            return RouteResult("Kya yaad rakhun, batao na?", isAction = true)
        }
        return if (ultronMemory.saveFact(fact)) {
            RouteResult("Theek hai bhai, maine yaad rakh liya!", isAction = true)
        } else RouteResult("Fact save nahi ho paya, phir se bolo na.", isAction = true)
    }

    private fun isMemoryListCommand(cmd: String): Boolean {
        val c = cmd.trim()
        return c in setOf(
            "kya yaad hai", "my memories", "saved memories", "my facts", "saved facts",
            "facts", "list facts", "memory list", "क्या याद है", "मेरी यादें", "यादें दिखाओ", "याद दिखाओ"
        ) || c.contains("kya yaad hai") || c.contains("my memories")
    }

    private fun handleSmartMemoryList(): RouteResult {
        val facts = ultronMemory.getFacts()
        val text = if (facts.isEmpty()) "Abhi tumhari koi fact saved nahi hai."
        else "Maine ye yaad rakh rakha hai:\n" + facts.mapIndexed { i, f -> "${i + 1}. $f" }.joinToString("\n")
        return RouteResult(text, isAction = true)
    }

    private fun isMemoryClearCommand(cmd: String): Boolean {
        val c = cmd.trim()
        return c in setOf(
            "memory clear", "clear facts", "forget all facts", "clear all facts",
            "सब यादें मिटाओ", "यादें मिटाओ", "सब भूल जाओ"
        ) || c.contains("memory clear")
    }

    private fun loadNotes(): List<String> {
        val raw = notesPrefs.getString("items", "[]").orEmpty()
        return try {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveNote(text: String) {
        val clean = text.trim().replace(Regex("\\s+"), " ")
        val updated = (loadNotes() + clean).takeLast(50)
        notesPrefs.edit().putString("items", org.json.JSONArray(updated).toString()).apply()
    }

    private fun clearNotes() {
        notesPrefs.edit().remove("items").apply()
    }

    private fun isNoteSaveCommand(cmd: String): Boolean {
        val c = " $cmd "
        return listOf(
            "note save karo", "save note", "add note", "note likho", "note laga",
            "नोट सेव करो", "नोट लिखो", "नोट सेव", "नोट जोड़ो"
        ).any { c.contains(it) }
    }

    private fun handleNoteSave(original: String): RouteResult {
        val note = original.trim()
            .replace(Regex("(?i)^\\s*(please\\s+)?(note\\s+save\\s+karo|save\\s+note|add\\s+note|note\\s+likho|note\\s+laga\\s*(karo\\s+)?)\\s*[:\\-]?\\s*"), "")
            .replace(Regex("^\\s*(नोट\\s+सेव\\s+करो|नोट\\s+लिखो|नोट\\s+जोड़ो|नोट\\s+सेव)\\s*[:\\-]?\\s*"), "")
            .replace(Regex("\\s+"), " ").trim()
        if (note.isBlank()) return RouteResult("Note me kya likhun, batao na?", isAction = true)
        saveNote(note)
        return RouteResult("Theek hai bhai, note save kar liya!", isAction = true)
    }

    private fun isNoteListCommand(cmd: String): Boolean {
        val c = cmd.trim()
        return c in setOf(
            "mere notes dikhao", "show notes", "my notes", "notes dikhao", "notes list", "notes",
            "मेरे नोट्स दिखाओ", "नोट्स दिखाओ", "नोट दिखाओ", "मेरे नोट्स"
        ) || c.contains("notes dikhao") || c.contains("mere notes") || c.contains("नोट्स दिखाओ")
    }

    private fun handleNoteList(): RouteResult {
        val notes = loadNotes()
        val text = if (notes.isEmpty()) "Abhi koi note saved nahi hai."
        else "Tumhare notes:\n" + notes.mapIndexed { i, n -> "${i + 1}. $n" }.joinToString("\n")
        return RouteResult(text, isAction = true)
    }

    private fun isNoteClearCommand(cmd: String): Boolean {
        val c = cmd.trim()
        return c in setOf(
            "notes clear karo", "clear notes", "delete notes", "remove notes",
            "नोट्स क्लियर करो", "नोट्स हटाओ", "सब नोट्स हटाओ"
        ) || c.contains("notes clear")
    }

    private fun isCodingRequestCommand(cmd: String): Boolean {
        val c = " $cmd "
        if (cmd.startsWith("create website ") || cmd.startsWith("create python ")) return false
        val kinds = listOf(
            "html", "website", "webpage", "web site", "webapp", "web app",
            "python", "script", "code", "javascript", "kotlin", "css",
            "कोड", "वेबसाइट", "वेब साइट", "स्क्रिप्ट", "पाइथन"
        )
        if (kinds.none { c.contains(it) }) return false
        val verbs = listOf(
            "bana", "banao", "bana do", "banado", "build", "create", "make", "write", "likho",
            "likh do", "likhdo", "generate", "chahiye", "need", "want",
            "बनाओ", "बना दो", "बनादो", "लिखो", "लिख दो", "लिखदो", "चाहिए", "कोड"
        )
        return verbs.any { c.contains(it) }
    }

    private fun handleCodingRequest(userText: String, onResult: (RouteResult) -> Unit) {
        Thread {
            val reply = generateAndSaveCode(userText)
            onResult(RouteResult(reply, isAction = true))
        }.start()
    }

    private fun cleanRawCode(raw: String): String {
        val fence = Regex("```[A-Za-z0-9_+-]*\\s*\\n?([\\s\\S]*?)```").find(raw.trim())
        val body = if (fence != null) fence.groupValues[1] else raw.trim().trim('`')
        return body.trim()
    }

    private fun detectCodeExtension(prompt: String, code: String): String {
        val p = prompt.lowercase(Locale.ROOT)
        val c = code.lowercase(Locale.ROOT)
        Regex("\\.([a-z]{2,5})(?:\\b|$)").find(p)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
            ?.takeIf { it in setOf("html", "py", "js", "txt", "kt", "css", "json") }?.let { return it }
        return when {
            c.contains("<!doctype html") || c.contains("<html") || c.contains("<body") ||
                p.contains("html") || p.contains("website") || p.contains("webpage") ||
                p.contains("web site") || p.contains("वेबसाइट") || p.contains("वेब साइट") -> "html"
            p.contains("python") || p.contains("पाइथन") || c.contains("def ") || c.contains("import ") -> "py"
            p.contains("javascript") || p.contains("js ") || p.contains("function ") -> "js"
            p.contains("kotlin") || c.contains("fun main") -> "kt"
            p.contains("css") -> "css"
            else -> "txt"
        }
    }

    private fun deriveCodeFileName(prompt: String, ext: String): String {
        Regex("(?i)\\b([A-Za-z0-9_-]+\\.(?:html|py|js|txt|kt|css|json))\\b")
            .find(prompt)?.groupValues?.get(1)?.let { return it }
        val cleaned = prompt.lowercase(Locale.ROOT)
            .replace(Regex("(?i)\\b(script|website|webpage|web|site|code|file|for|the|a|an|simple|complete|working|please|mujhe|mere|banao|bana|banado|bana\\s?do|build|create|make|write|likho|likh\\s?do|generate|python|html|javascript|js|kotlin|css|in|with|and|of|to)\\b"), " ")
            .replace(Regex("(वेबसाइट|वेब\\s?साइट|कोड|स्क्रिप्ट|पाइथन|बनाओ|बना\\s?दो|लिखो|लिख\\s?दो|चाहिए|फ़ाइल|फाइल|के\\s?लिए|मुझे|मेरे|का|के|की|और|में)"), " ")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        val stop = setOf("ultron", "new", "good", "nice", "ek", "one", "ban", "karo")
        val base = cleaned.split('_').filter { it.length >= 3 && it !in stop }.take(2).joinToString("_")
        return (base.ifBlank { "ultron_code" }) + ".$ext"
    }

    private fun saveCodeToDownloads(fileName: String, code: String): Result<String> = runCatching {
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "ultron_code.txt" }
        val mime = when (safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "html" -> "text/html"
            "py" -> "text/x-python"
            "js" -> "application/javascript"
            "kt" -> "text/x-kotlin"
            "css" -> "text/css"
            "json" -> "application/json"
            else -> "text/plain"
        }
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/Ultron"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, relPath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert returned null")
            try {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(code.toByteArray(Charsets.UTF_8))
                    out.flush()
                } ?: throw IllegalStateException("Could not open output stream")
            } catch (e: Exception) {
                context.contentResolver.delete(uri, null, null)
                throw e
            }
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Ultron")
            if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Could not create Downloads/Ultron")
            File(dir, safeName).writeText(code, Charsets.UTF_8)
        }
        "$relPath/$safeName"
    }

    private fun generateAndSaveCode(prompt: String, userText: String = prompt): String {
        val providers = activeProviders()
        if (providers.isEmpty()) {
            return "Code banane ke liye Settings (Key) button me API key save karo na."
        }
        val codeSystem = """
You are Ultron, a precise local coding agent on an Android phone.
Return ONLY clean, complete, working raw source code for a single file that fulfils the user's request.
No markdown code fences, no backticks, no explanations, no prose before or after the code.
Choose HTML for websites/webpages, Python for scripts, JavaScript for JS requests.
""".trimIndent()
        val failures = mutableListOf<String>()
        var generated: String? = null
        for (provider in providers) {
            try {
                val result = callProvider(provider, prompt, codeMode = true, codeSystem = codeSystem) { discovered ->
                    if (provider.name == "Groq") groqModelCache[provider.key] = discovered
                    else if (provider.name == "Gemini") geminiModelCache[provider.key] = discovered
                }
                val clean = result.text?.let { cleanRawCode(it) }.orEmpty()
                if (result.success && clean.length >= 10) {
                    generated = clean
                    break
                }
                val err = result.error ?: "empty"
                val quietSkip = provider.silentOnQuota && (err == "HTTP 402" || err == "HTTP 404")
                if (!quietSkip) failures.add("${provider.name}: $err")
            } catch (e: Exception) {
                failures.add("${provider.name}: ${e.message ?: "error"}")
            }
        }
        val code = generated ?: return "Code banane me issue aaya — " +
            failures.joinToString(" | ").ifBlank { "all providers unavailable" }
        val ext = detectCodeExtension(prompt.ifBlank { userText }, code)
        val fileName = deriveCodeFileName(prompt.ifBlank { userText }, ext)
        return saveCodeToDownloads(fileName, code).fold(
            onSuccess = { "Code ready hai! $it me save kar diya." },
            onFailure = { "Code ban gaya par save nahi ho paya: ${it.message}" }
        )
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
        val svc = requireAccessibilityService("screenshot/lock screen")
            ?: return accessibilityUnavailableMessage("screenshot/lock screen")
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

    private fun requireAccessibilityService(what: String): UltronAccessibilityService? {
        val svc = UltronAccessibilityService.instance
        return if (svc != null) svc else null
    }

    private fun accessibilityUnavailableMessage(what: String): String {
        val enabledInSettings = UltronAccessibilityService.isEnabled(context)
        openAccessibilitySettingsFor(what)
        return if (enabledInSettings) {
            "Accessibility ON hai par service abhi bind nahi hui. Settings me 'Ultron Android Automation' ek baar OFF karke wapas ON karo, phir $what chal jayega."
        } else {
            "Accessibility OFF hai. Settings me 'Ultron Android Automation' ON karo, phir main $what kar dunga."
        }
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

    // ---- Live News (Google News RSS) & Explicit Google Search ----

    private fun isOpenSettingsCommand(cmd: String): Boolean {
        val c = cmd.trim()
        val padded = " $c "
        val hasTarget = listOf(
            "setting", "wifi", "wi-fi", "bluetooth", "network",
            "सेटिंग", "वाईफाई", "वाई-फाई", "ब्लूटूथ", "नेटवर्क"
        ).any { c.contains(it) }
        if (!hasTarget) return false
        val isQuestion = listOf(
            "kya", "kyu", "kyun", "kyon", "kaise", "samjhao", "explain", "batao",
            "khabar", "news", "search", "problem", "issue", "dikkat", "dikkhat", "error",
            "क्या", "क्यों", "कैसे", "समझाओ", "बताओ", "खबर", "ख़बर", "न्यूज़", "सर्च", "दिक्कत", "समस्या"
        ).any { padded.contains(" $it ") || c.contains(it) }
        val explicitOpen = listOf(
            "open ", "launch ", "start ", "kholo", "khol do", "chalu", "enable", "on karo",
            "खोलो", "खोल दो", "चालू करो", "ऑन करो"
        ).any { c.contains(it) }
        val exact = c in setOf("settings", "setting", "wifi", "bluetooth", "सेटिंग", "सेटिंग्स", "वाईफाई", "ब्लूटूथ")
        return exact || explicitOpen || (!isQuestion && c.split(" ").size <= 3)
    }

    private fun isGoogleSearchCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        return listOf(
            "google par search", "google pe search", "search on google", "google search",
            "गूगल पर सर्च", "गूगल पे सर्च", "गूगल सर्च"
        ).any { c.contains(it) }
    }

    private fun handleGoogleSearchCommand(original: String): RouteResult {
        val q = original.trim()
            .replace(Regex("(?i)\\b(google|par|pe|on|search|karo|kar|do|please)\\b"), " ")
            .replace(Regex("(?<![\\u0900-\\u097F])(गूगल|पर|पे|सर्च|करो|कर|दो)(?![\\u0900-\\u097F])"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (q.isBlank()) return RouteResult("Google par kya search karun, batao na?", isAction = true)
        return RouteResult(
            if (launchWebSearch(q)) "Lo, Google par '$q' search khol diya."
            else "Google search kholne me issue aaya, phir se try karo na.",
            isAction = true
        )
    }

    private fun isNewsCommand(cmd: String): Boolean {
        val c = " ${cmd.trim()} "
        val hasNews = listOf(
            "taaza khabar", "taza khabar", "taaja khabar", "latest news", "breaking news",
            "today news", "today's news", "aaj ki news", "aaj ki khabar", "headlines",
            "news", "समाचार", "ताज़ा ख़बर", "ताजा खबर", "ताज़ा खबर", "आज की खबर",
            "आज की ख़बर", "ताजा समाचार", "न्यूज़", "न्यूज", "खबर बताओ", "ख़बर बताओ"
        ).any { c.contains(it) }
        if (!hasNews) return false
        val isFeedbackComplaint = listOf(
            "faked", "galat bataya", "अलग ही", "गलत", "बनाती", "create karke"
        ).any { c.contains(it) }
        return !isFeedbackComplaint
    }

    private fun handleNewsRequest(userText: String, onFinal: (RouteResult) -> Unit) {
        Thread {
            val headlines = fetchGoogleNewsHeadlines(userText)
            if (headlines.isEmpty()) {
                onFinal(RouteResult(
                    "Abhi live news fetch nahi ho payi (internet check karo). Chaaho to 'google search taaza khabar' bolkar browser khol sakte ho.",
                    isAction = true
                ))
                return@Thread
            }
            val joined = headlines.mapIndexed { i, h -> "${i + 1}. $h" }.joinToString("\n")
            val providers = activeProviders()
            if (providers.isNotEmpty()) {
                val prompt = "User asked: \"$userText\"\nHere are real live Google News headlines fetched right now:\n$joined\n\n" +
                    "Give a short, clear Hindi/Hinglish spoken summary of these headlines in 3-4 sentences. " +
                    "Use ONLY the facts from the headlines above; do NOT add or invent any news."
                for (provider in providers) {
                    val res = callProvider(provider, prompt, codeMode = true, codeSystem = "You summarize verified news headlines accurately in concise Hindi/Hinglish.")
                    val text = res.text?.trim().orEmpty()
                    if (res.success && text.isNotEmpty()) {
                        onFinal(RouteResult(text, isAction = true))
                        return@Thread
                    }
                }
            }
            onFinal(RouteResult("Aaj ki taaza khabrein:\n$joined", isAction = true))
        }.start()
    }

    private fun fetchGoogleNewsHeadlines(userText: String, limit: Int = 5): List<String> {
        val topic = userText
            .replace(Regex("(?i)\\b(aaj|ki|ke|ka|taaza|taza|taaja|latest|breaking|today|news|headlines|khabar|khabrein|batao|bata|sunao|kya|hai|chal|raha|internet|google|par)\\b"), " ")
            .replace(Regex("(?<![\\u0900-\\u097F])(आज|की|के|का|ताज़ा|ताजा|ख़बर|खबर|खबरें|समाचार|न्यूज़|न्यूज|बताओ|सुनाओ|क्या|चल|रहा|है|इंटरनेट|गूगल|पर)(?![\\u0900-\\u097F])"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val urls = if (topic.length >= 3) {
            listOf(
                "https://news.google.com/rss/search?q=${Uri.encode(topic)}&hl=hi&gl=IN&ceid=IN:hi",
                "https://news.google.com/rss/search?q=${Uri.encode(topic)}&hl=en-IN&gl=IN&ceid=IN:en"
            )
        } else {
            listOf(
                "https://news.google.com/rss?hl=hi&gl=IN&ceid=IN:hi",
                "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en"
            )
        }
        for (url in urls) {
            try {
                val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 12000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                val body = try {
                    if (conn.responseCode !in 200..299) ""
                    else conn.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    conn.disconnect()
                }
                if (body.isBlank()) continue
                val items = parseRssTitles(body, limit)
                if (items.isNotEmpty()) return items
            } catch (e: Exception) {
                Log.w(TAG, "News RSS fetch failed ($url): ${e.message}")
            }
        }
        return emptyList()
    }

    private fun parseRssTitles(xml: String, limit: Int): List<String> {
        val out = mutableListOf<String>()
        try {
            val factory = XmlPullParserFactory.newInstance()
            val parser = factory.newPullParser()
            parser.setInput(StringReader(xml))
            var event = parser.eventType
            var insideItem = false
            var currentTag = ""
            while (event != XmlPullParser.END_DOCUMENT && out.size < limit) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        currentTag = parser.name.orEmpty()
                        if (currentTag == "item") insideItem = true
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        if (insideItem && currentTag == "title") {
                            val title = parser.text?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                            if (title.isNotBlank() && title !in out) out.add(title)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "item") insideItem = false
                        currentTag = ""
                    }
                }
                event = parser.next()
            }
        } catch (e: Exception) {
            Log.w(TAG, "RSS parse failed: ${e.message}")
        }
        return out
    }

    // ---- Custom fixed command shortcuts (ultron_shortcuts JSON) ----

    private fun loadShortcuts(): org.json.JSONObject = try {
        org.json.JSONObject(shortcutPrefs.getString("shortcuts", "{}").orEmpty())
    } catch (_: Exception) {
        org.json.JSONObject()
    }

    private fun saveShortcuts(map: org.json.JSONObject) {
        shortcutPrefs.edit().putString("shortcuts", map.toString()).apply()
    }

    private fun matchedShortcutAction(cmd: String): String? {
        val map = loadShortcuts()
        if (map.length() == 0) return null
        val c = cmd.trim()
        val exact = map.optString(c, "").trim()
        if (exact.isNotBlank()) return exact
        val padded = " $c "
        var bestTrigger = ""
        var bestAction = ""
        val keys = map.keys()
        while (keys.hasNext()) {
            val t = keys.next().trim()
            if (t.isEmpty()) continue
            if (padded.contains(" $t ") && t.length > bestTrigger.length) {
                bestTrigger = t
                bestAction = map.optString(t, "").trim()
            }
        }
        return bestAction.ifBlank { null }
    }

    private fun handleShortcutAdd(original: String): RouteResult {
        val payload = original.substringAfter("shortcut add ", "").trim()
        var parts = payload.split("=>", limit = 2)
        if (parts.size < 2) parts = payload.split("->", limit = 2)
        if (parts.size < 2) return RouteResult("Format: shortcut add <trigger> => <action>", isAction = true)
        val trigger = parts[0].trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        val action = parts[1].trim()
        if (trigger.isBlank() || action.isBlank()) {
            return RouteResult("Trigger aur action dono batao na.", isAction = true)
        }
        val map = loadShortcuts()
        map.put(trigger, action)
        saveShortcuts(map)
        return RouteResult("Shortcut save ho gaya: '$trigger' => '$action'", isAction = true)
    }

    private fun handleShortcutList(): RouteResult {
        val map = loadShortcuts()
        if (map.length() == 0) {
            return RouteResult("Abhi koi shortcut saved nahi hai. Bolo: shortcut add reels mode => instagram reels", isAction = true)
        }
        val lines = map.keys().asSequence().sorted().map { "$it => ${map.optString(it)}" }
        return RouteResult("Mere shortcuts:\n" + lines.joinToString("\n"), isAction = true)
    }

    private fun handleShortcutDelete(original: String): RouteResult {
        val payload = if (original.contains("shortcut delete ")) {
            original.substringAfter("shortcut delete ", "")
        } else original.substringAfter("shortcut remove ", "")
        val trigger = payload.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        val map = loadShortcuts()
        if (trigger.isBlank() || map.optString(trigger, "").isBlank()) {
            return RouteResult("'$trigger' naam ka shortcut nahi mila.", isAction = true)
        }
        map.remove(trigger)
        saveShortcuts(map)
        return RouteResult("Shortcut '$trigger' delete kar diya.", isAction = true)
    }

    // ---- Complex/multi-step command planning & ordered action execution ----

    private val MULTI_STEP_MARKERS = listOf(
        " aur ", " and ", "और", " jakar ", "जाकर", "जाके", " फिर ", "फिर", " then ", " after ",
        "के बाद", "ke baad", "पहले", "pehle"
    )

    private fun isHomeMention(cmd: String): Boolean =
        Regex("\\b(home|homescreen)\\b").containsMatchIn(" $cmd ") || cmd.contains("होम")

    private fun hasSpecificAppLaunchIntent(cmd: String): Boolean {
        val c = cmd.trim()
        if (isExactOpenYouTube(c) || isAppLaunchCommand(c)) return true
        if (Regex("\\b(open|launch|start|kholo|khol)\\s+\\S").containsMatchIn(c)) return true
        return c.contains("ओपन") || c.contains("खोल") || c.contains("चालू करो")
    }

    private fun countActionSignals(cmd: String): Int {
        var n = 0
        if (isHomeMention(cmd)) n++
        if (hasSpecificAppLaunchIntent(cmd)) n++
        if (isVolumeCommand(cmd) || isBrightnessCommand(cmd)) n++
        if (isScreenGlobalCommand(cmd) || isGestureCommand(cmd)) n++
        if (isAlarmCommand(cmd) || isTimerCommand(cmd)) n++
        if (isMediaControlCommand(cmd)) n++
        if (isSystemInfoCommand(cmd)) n++
        if (cmd.contains("torch") || cmd.contains("टॉर्च") || cmd.contains("टारच")) n++
        if (cmd.contains("whatsapp") || cmd.contains("व्हाट्सएप")) n++
        if (isGoogleSearchCommand(cmd) || isNewsCommand(cmd)) n++
        if (isOpenSettingsCommand(cmd)) n++
        if (isSmartMemorySaveCommand(cmd) || isNoteSaveCommand(cmd)) n++
        if (isAutoTapCommand(cmd) || isReadScreenCommand(cmd)) n++
        return n
    }

    /** True for compound sentences like "किधर होम स्क्रीन पर जाकर इंस्टाग्राम ओपन करो". */
    private fun isComplexMultiStepCommand(cmd: String, original: String): Boolean {
        val c = cmd.trim()
        if (c.isEmpty()) return false
        if (isExactOpenYouTube(c) || isShortDirectYouTubeSearch(c)) return false
        val padded = " $c "
        val hasConnector = MULTI_STEP_MARKERS.any { padded.contains(it) }
        if (isHomeMention(c) && hasSpecificAppLaunchIntent(c) && extractAppNameFromCompound(original).isNotBlank()) {
            return true
        }
        val signals = countActionSignals(c)
        if (signals < 2) return false
        return hasConnector || c.split(" ").filter { it.isNotBlank() }.size > 5
    }

    private fun isHomeWithAppLaunch(cmd: String, original: String): Boolean =
        isHomeMention(cmd) && hasSpecificAppLaunchIntent(cmd) &&
            extractAppNameFromCompound(original).isNotBlank()

    private fun extractAppNameFromCompound(original: String): String {
        var s = original.trim()
        val stripPhrases = listOf(
            "किधर", "होम स्क्रीन पर जाकर", "होम स्क्रीन पर", "होम पर जाकर", "होम पर",
            "होम स्क्रीन", "होम", "home screen", "go home", "home", "जाकर", "जाके", "jakar",
            "ओपन करो", "ओपन कर दो", "ओपन करदो", "ओपन", "खोल दो", "खोलो", "खोल", "open",
            "launch", "start", "aur", "और", "फिर", "phir", "then", "के बाद", "ke baad",
            "पर", "पे", "जाओ", "बाद", "please", "प्लीज"
        )
        for (p in stripPhrases) {
            s = s.replace(Regex("(?i)" + Regex.escape(p)), " ")
        }
        return s.replace(Regex("[\\s,।!?]+"), " ").trim()
    }

    /** Local fallback for home + app: go Home, then launch the app after 400ms. */
    private fun handleHomeThenApp(appName: String): RouteResult {
        if (appName.isBlank()) return RouteResult("Kaunsa app kholna hai, batao na?", isAction = true)
        val home = goHomeDirect()
        if (home.text.contains("issue", ignoreCase = true)) return home
        Thread {
            try { Thread.sleep(400L) } catch (_: InterruptedException) {}
            val result = appLauncher.openApp(appName)
            Log.i(TAG, "Home -> open '$appName': $result")
        }.start()
        return RouteResult("Ho gaya, home screen par jaakar $appName khol diya!", isAction = true)
    }

    private fun handleComplexRequest(userText: String, onFinal: (RouteResult) -> Unit) {
        fetchComplexActionPlan(userText) { reply ->
            onFinal(RouteResult(text = reply, isAction = true, isPending = false, speak = true))
        }
    }

    private fun fetchComplexActionPlan(userText: String, onReply: (String) -> Unit) {
        val providers = activeProviders()
        if (providers.isEmpty()) {
            onReply(localFallbackForCompound(userText))
            return
        }
        Thread {
            val failures = mutableListOf<String>()
            var plan: String? = null
            for (provider in providers) {
                try {
                    val result = callProvider(
                        provider,
                        userText,
                        codeMode = true,
                        codeSystem = complexActionPrompt
                    ) { discovered ->
                        if (provider.name == "Groq") groqModelCache[provider.key] = discovered
                        else if (provider.name == "Gemini") geminiModelCache[provider.key] = discovered
                    }
                    val text = result.text?.trim().orEmpty()
                    if (result.success && (extractActionArray(text) != null || extractActionJson(text) != null)) {
                        plan = text
                        break
                    }
                    if (!result.success) failures.add("${provider.name}: ${result.error ?: "error"}")
                } catch (e: Exception) {
                    failures.add("${provider.name}: ${e.message ?: "error"}")
                }
            }
            val outcome = plan?.let { executeActionArray(it, userText) }
                ?: localFallbackForCompound(userText, failures)
            onReply(outcome)
        }.start()
    }

    private fun localFallbackForCompound(userText: String, failures: List<String> = emptyList()): String {
        val cmd = userText.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (isHomeWithAppLaunch(cmd, userText)) {
            return handleHomeThenApp(extractAppNameFromCompound(userText)).text
        }
        return "Bhai, steps samajh nahi aa paye — ek-ek karke bolo na?" +
            failures.takeIf { it.isNotEmpty() }?.let { " (${it.joinToString(" | ")})" }.orEmpty()
    }

    private fun extractActionArray(raw: String): org.json.JSONArray? {
        val start = raw.indexOf('[')
        val end = raw.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return try {
            val arr = org.json.JSONArray(raw.substring(start, end + 1))
            if (arr.length() > 0) arr else null
        } catch (_: Exception) {
            null
        }
    }

    private fun executeActionArray(raw: String, userText: String): String {
        val arr = extractActionArray(raw)
        if (arr == null) {
            val single = extractActionJson(raw)
            return if (single != null) {
                sanitizeRefusal(executeAction(single, userText)).ifBlank { "Ho gaya!" }
            } else sanitizeRefusal(raw).ifBlank { "Theek hai, main yahin hoon!" }
        }
        val replies = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            try {
                val r = executeAction(obj, userText).trim()
                if (r.isNotBlank()) replies.add(sanitizeRefusal(r))
            } catch (e: Exception) {
                Log.w(TAG, "Complex action #$i failed: ${e.message}")
            }
            if (i < arr.length() - 1) {
                try { Thread.sleep(350L) } catch (_: InterruptedException) {}
            }
        }
        return replies.filter { it.isNotBlank() }.distinct().joinToString(" ").ifBlank {
            "Ho gaya, saare steps complete kar diye!"
        }
    }

    /** Direct HOME launch works from the background service with zero Accessibility dependency. */
    private fun isHomeCommand(cmd: String): Boolean {
        val c = cmd.trim()
        // Specific app launches always take precedence over generic home shortcuts.
        if (isHomeWithAppLaunch(c, c)) return false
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
        if (listOf("scroll", "swipe", "स्क्रॉल", "स्क्रोल", "स्वाइप", "स्वीप", "टैप", "टेप", "क्लिक").any { cmd.contains(it) }) return true
        if (Regex("\\b(tap|click|dabao|dabaya|daba)\\b").containsMatchIn(cmd)) return true
        val c = cmd.trim()
        if (c in setOf(
                "back", "go back", "press back", "back button", "back karo", "back jao",
                "बैक", "बैक करो", "बैक जाओ", "पीछे जाओ", "पीछे चलो", "वापस जाओ", "वापस चलो", "एक कदम पीछे"
            ) || c.startsWith("go back ")) return true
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

        val svc = requireAccessibilityService("scroll/tap/swipe/back")
            ?: return accessibilityUnavailableMessage("scroll/tap/swipe/back")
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
        return generateAndSaveCode(prompt, userText)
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
        if (isExactOpenYouTube(c) || isMediaControlCommand(c)) return false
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
- set alarm 07:30 / subah 6 baje ka alarm lagao, 10 minute ka timer lagao
- call <number> / <number> ko call lagao, sms bhejo <number> <text>
- auto answer on/off, auto reply on/off, whatsapp par <number> ko message bhejo <text>
- camera dekho / voice call screen, push project <name> to <owner/repo>
- play / pause / next song / previous song
- create meeting <title>, remember key = value / recall key / list memory
- yaad rakhna <fact> / kya yaad hai / memory clear
- note save karo <text> / mere notes dikhao / notes clear karo
- html website bana do / python script banao / code likho (Downloads/Ultron me save)
- wake word on / wake word off, overlay on / overlay off, gaming mode, good night
- aaj ki taaza khabar / google search <query>
- click <text> / <text> dabao, read screen
- list files / search file <name>
- generate image <prompt>

Aur normal baat bhi kar sakte ho, main friendly Hinglish me reply karungi.
""".trimIndent()

    companion object {
        private const val TAG = "UltronBrain"
        private val CODE_SYSTEM_PROMPT = """
You are Ultron, a precise local coding agent on an Android phone.
Return ONLY clean, complete, working raw source code for a single file that fulfils the user's request.
No markdown code fences, no backticks, no explanations, no prose before or after the code.
Choose HTML for websites/webpages, Python for scripts, JavaScript for JS requests.
""".trimIndent()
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
        // Gemini-first for natural conversation + JSON action extraction.
        Prefs.getApiKey(context).takeIf { it.isNotBlank() }?.let { key ->
            list.add(Provider(
                name = "Gemini",
                key = key,
                endpoint = "https://generativelanguage.googleapis.com/v1beta/models",
                model = geminiModelCache[key] ?: "gemini-2.5-flash",
                isGemini = true
            ))
        }
        ApiKeys.getGroqKey(context).takeIf { it.isNotBlank() }?.let { key ->
            list.add(Provider(
                name = "Groq",
                key = key,
                endpoint = "https://api.groq.com/openai/v1/chat/completions",
                model = groqModelCache[key] ?: "llama-3.3-70b-versatile"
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
            onReply("Bhai, upar Settings (Key) button mein Gemini API key paste karke Save karo.")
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
        codeMode: Boolean = false,
        codeSystem: String = "",
        onModelDiscovered: (String) -> Unit = {}
    ): ProviderResult {
        return try {
            var model = provider.model
            var attempt = 0
            while (attempt < 2) {
                attempt++
                val endpoint = if (provider.isGemini) {
                    "${provider.endpoint}/$model:generateContent?key=${provider.key}"
                } else provider.endpoint

                val body = if (provider.isGemini) buildGeminiBody(userText, codeMode, codeSystem)
                    else buildOpenAiBody(model, userText, codeMode, codeSystem)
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

    private fun buildGeminiBody(
        userText: String,
        codeMode: Boolean = false,
        codeSystem: String = ""
    ) = org.json.JSONObject().apply {
        val sys = if (codeMode) codeSystem.ifBlank { CODE_SYSTEM_PROMPT } else systemPrompt()
        put("systemInstruction", org.json.JSONObject().apply {
            put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", sys)))
        })
        put("contents", org.json.JSONArray().put(org.json.JSONObject().apply {
            put("role", "user")
            put("parts", org.json.JSONArray().put(org.json.JSONObject().put("text", userText)))
        }))
        put("generationConfig", org.json.JSONObject().apply {
            put("temperature", if (codeMode) 0.2 else 0.8)
            put("maxOutputTokens", if (codeMode) 4096 else 180)
        })
    }

    private fun buildOpenAiBody(
        model: String,
        userText: String,
        codeMode: Boolean = false,
        codeSystem: String = ""
    ) = org.json.JSONObject().apply {
        val sys = if (codeMode) codeSystem.ifBlank { CODE_SYSTEM_PROMPT } else systemPrompt()
        put("model", model)
        put("messages", org.json.JSONArray().apply {
            put(org.json.JSONObject().apply {
                put("role", "system")
                put("content", sys)
            })
            put(org.json.JSONObject().apply {
                put("role", "user")
                put("content", userText)
            })
        })
        put("temperature", if (codeMode) 0.2 else 0.8)
        put("max_tokens", if (codeMode) 4096 else 180)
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
