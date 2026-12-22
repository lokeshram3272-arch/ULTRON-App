package com.ultron.app

import android.content.Context
import android.util.Log
import java.util.Locale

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
You are a warm, friendly, caring personal AI companion speaking in natural Hindi/Hinglish. Talk politely, cheerfully, and empathetically like a close friend. Keep voice replies short (1-3 sentences), natural, and conversational. Never sound robotic.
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
            cmd.startsWith("open ") || cmd.startsWith("launch ") || cmd.startsWith("start ") -> {
                val appName = original.substringAfter(' ').trim()
                if (appName.isBlank()) RouteResult("Kaunsa app kholna hai, batao na?", isAction = true)
                else {
                    val r = appLauncher.openApp(appName)
                    RouteResult(friendlyOpenReply(appName, r), isAction = true)
                }
            }
            listOf(" khol do", " kholo", " chalu karo", " chalao", " open karo", " launch karo").any { cmd.endsWith(it) } -> {
                val suffix = listOf(" khol do", " kholo", " chalu karo", " chalao", " open karo", " launch karo").first { cmd.endsWith(it) }
                val appName = cmd.removeSuffix(suffix)
                    .removePrefix("mujhe ").removePrefix("mera ").removePrefix("zara ")
                    .removePrefix("bhai ").removePrefix("please ").trim()
                if (appName.isBlank()) RouteResult("Kaunsa app kholna hai, batao na?", isAction = true)
                else {
                    val r = appLauncher.openApp(appName)
                    RouteResult(friendlyOpenReply(appName, r), isAction = true)
                }
            }

            // 2) Device controls
            cmd == "torch on" || cmd == "flashlight on" || cmd == "torch chalu" -> {
                RouteResult(friendlyAction(deviceController.torchOn(), "Lo, torch on kar di."), isAction = true)
            }
            cmd == "torch off" || cmd == "flashlight off" || cmd == "torch band" -> {
                RouteResult(friendlyAction(deviceController.torchOff(), "Theek hai, torch band kar di."), isAction = true)
            }
            cmd == "torch toggle" || cmd == "toggle torch" -> {
                val on = !deviceController.isTorchOn()
                val r = deviceController.toggleTorch()
                RouteResult(friendlyAction(r, if (on) "Lo, torch on kar di." else "Torch band kar di."), isAction = true)
            }
            cmd.startsWith("brightness ") -> {
                val pct = cmd.removePrefix("brightness ").filter { it.isDigit() }.toIntOrNull()
                if (pct == null) RouteResult("Brightness 0 se 100 ke beech batao, jaise brightness 40.", isAction = true)
                else RouteResult(friendlyAction(deviceController.setBrightness(pct), "Ho gaya, brightness ${pct.coerceIn(0,100)}% kar di."), isAction = true)
            }
            cmd.startsWith("volume ") -> {
                val pct = cmd.removePrefix("volume ").filter { it.isDigit() }.toIntOrNull()
                if (pct == null) RouteResult("Volume 0 se 100 ke beech batao, jaise volume 60.", isAction = true)
                else RouteResult(friendlyAction(deviceController.setVolume(pct), "Done! Volume ${pct.coerceIn(0,100)}% set kar diya."), isAction = true)
            }
            cmd == "volume" -> RouteResult("Abhi volume ${deviceController.getVolumePercent()}% hai.", isAction = true)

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
            "last call", "last notification", "reply suggestion", "create website", "create python"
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
        Prefs.getGroqApiKey(context).takeIf { it.isNotBlank() }?.let { key ->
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
                            reply = text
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
