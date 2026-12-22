package com.ultron.app

import android.content.Context
import java.util.Locale

/**
 * Central router connecting all Ultron modules.
 * Add new command patterns here as modules expand.
 */
class CommandRouter(private val context: Context) {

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

    fun processCommand(rawInput: String): String {
        val original = rawInput.trim()
        val cmd = original.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
        if (cmd.isEmpty()) return "Kuch command bolo bhai."

        return when {
            // 1) App launcher
            cmd in listOf("all apps", "list apps", "apps list", "sab apps", "saare apps") -> {
                val apps = appLauncher.getAllInstalledApps()
                if (apps.isEmpty()) "Koi launchable app nahi mila."
                else "Kul ${apps.size} apps mile:\n" + apps.joinToString(", ") { it.name }
            }
            cmd.startsWith("open ") || cmd.startsWith("launch ") || cmd.startsWith("start ") -> {
                val appName = original.substringAfter(' ').trim()
                if (appName.isBlank()) "Kaunsa app open karna hai?" else appLauncher.openApp(appName)
            }
            listOf(" khol do", " kholo", " chalu karo", " chalao", " open karo", " launch karo").any { cmd.endsWith(it) } -> {
                val suffix = listOf(" khol do", " kholo", " chalu karo", " chalao", " open karo", " launch karo").first { cmd.endsWith(it) }
                val appName = cmd.removeSuffix(suffix)
                    .removePrefix("mujhe ").removePrefix("mera ").removePrefix("zara ")
                    .removePrefix("bhai ").removePrefix("please ").trim()
                if (appName.isBlank()) "Kaunsa app open karna hai?" else appLauncher.openApp(appName)
            }

            // 2) Device controls
            cmd == "torch on" || cmd == "flashlight on" || cmd == "torch chalu" -> deviceController.torchOn()
            cmd == "torch off" || cmd == "flashlight off" || cmd == "torch band" -> deviceController.torchOff()
            cmd == "torch toggle" || cmd == "toggle torch" -> deviceController.toggleTorch()
            cmd.startsWith("brightness ") -> {
                val pct = cmd.removePrefix("brightness ").filter { it.isDigit() }.toIntOrNull()
                if (pct == null) "Brightness 0-100 me do. Example: brightness 40" else deviceController.setBrightness(pct)
            }
            cmd.startsWith("volume ") -> {
                val pct = cmd.removePrefix("volume ").filter { it.isDigit() }.toIntOrNull()
                if (pct == null) "Volume 0-100 me do. Example: volume 60" else deviceController.setVolume(pct)
            }
            cmd == "volume" -> "Current volume: ${deviceController.getVolumePercent()}%"

            // 3) Memory
            cmd.startsWith("remember ") -> {
                val payload = original.substringAfter(' ', "")
                val parts = payload.split("=", limit = 2)
                if (parts.size < 2) "Format: remember key = value"
                else memoryManager.remember(parts[0], parts[1])
            }
            cmd.startsWith("recall ") -> memoryManager.recall(original.substringAfter(' ', ""))
            cmd.startsWith("forget ") -> memoryManager.forget(original.substringAfter(' ', ""))
            cmd == "list memory" || cmd == "memories" -> {
                val keys = memoryManager.listKeys()
                if (keys.isEmpty()) "Koi memory saved nahi hai." else "Memories: ${keys.joinToString(", ")}"
            }
            cmd == "clear memory" -> memoryManager.clearAll()

            // 4) Media editor (hook)
            cmd.startsWith("edit media ") -> {
                val path = original.substringAfter("edit media ", "").trim()
                if (path.isBlank()) "Media path do. Example: edit media /sdcard/video.mp4"
                else mediaEditor.edit(MediaEditor.EditRequest(path, path + ".out", MediaEditor.Operation.COMPRESS))
            }

            // 5) Free media models
            cmd.startsWith("generate image ") -> {
                val prompt = original.substringAfter("generate image ", "").trim()
                if (prompt.isBlank()) "Image prompt do."
                else "Image URL: ${freeMediaModels.generateImageUrl(prompt)}"
            }
            cmd.startsWith("generate video ") -> {
                val prompt = original.substringAfter("generate video ", "").trim()
                if (prompt.isBlank()) "Video prompt do."
                else freeMediaModels.generateVideo(FreeMediaModels.VideoRequest(prompt = prompt))
            }

            // 6) Call/SMS helper
            cmd.startsWith("reply suggestion ") -> callHandler.suggestReply(original.substringAfter("reply suggestion ", "").trim())
            cmd == "last call" -> {
                val e = callHandler.getLastCallEvent()
                if (e == null) "Koi call event nahi mila." else "Last call: ${e.state} ${e.incomingNumber ?: ""}"
            }

            // 7) File manager
            cmd.startsWith("list files") -> {
                val path = original.substringAfter("list files", "").trim().ifBlank { null }
                val files = fileManager.listFiles(path)
                if (files.isEmpty()) "Koi files nahi mili."
                else files.take(30).joinToString("\n") { (if (it.isDir) "[D] " else "[F] ") + it.name }
            }
            cmd.startsWith("search file ") -> {
                val q = original.substringAfter("search file ", "").trim()
                val found = fileManager.searchFiles(q)
                if (found.isEmpty()) "File nahi mili: $q" else found.joinToString("\n") { it.path }
            }
            cmd.startsWith("rename file ") -> {
                // format: rename file /path/old :: newname
                val payload = original.substringAfter("rename file ", "")
                val parts = payload.split("::", limit = 2)
                if (parts.size < 2) "Format: rename file /path/old :: newname"
                else fileManager.renameFile(parts[0].trim(), parts[1].trim())
            }

            // 8) Social automation
            cmd == "last notification" -> {
                val msg = SocialAutomation.lastMessage
                if (msg == null) "Koi supported notification nahi aayi."
                else "From ${msg.packageName}: ${msg.title ?: ""} - ${msg.text ?: ""}"
            }

            // 10) Coding agent
            cmd.startsWith("code ") -> {
                if (!codingAgent.isConfigured()) "Gemini API key configured nahi hai (CodingAgent)."
                else "CodingAgent configured hai. generate() ko background thread se call karo."
            }

            // 11) Project builder
            cmd.startsWith("create website ") -> {
                val name = original.substringAfter("create website ", "").trim().ifEmpty { "ultron_site" }
                projectBuilder.generate(ProjectBuilder.ProjectSpec(name, ProjectBuilder.TemplateType.WEBSITE_HTML))
                    .fold(onSuccess = { "Website template created: ${it.absolutePath}" }, onFailure = { "Template failed: ${it.message}" })
            }
            cmd.startsWith("create python ") -> {
                val name = original.substringAfter("create python ", "").trim().ifEmpty { "ultron_script" }
                projectBuilder.generate(ProjectBuilder.ProjectSpec(name, ProjectBuilder.TemplateType.PYTHON_SCRIPT))
                    .fold(onSuccess = { "Python template created: ${it.absolutePath}" }, onFailure = { "Template failed: ${it.message}" })
            }

            // 12) Meeting/alarm
            cmd.startsWith("set alarm ") -> {
                // format: set alarm HH:mm message...
                val payload = original.substringAfter("set alarm ", "").trim()
                val time = payload.takeWhile { it.isDigit() || it == ':' }
                val msg = payload.removePrefix(time).trim().ifBlank { "Ultron reminder" }
                val parts = time.split(":")
                val h = parts.getOrNull(0)?.toIntOrNull()
                val m = parts.getOrNull(1)?.toIntOrNull()
                if (h == null || m == null) "Format: set alarm 07:30 Wake up"
                else meetingManager.setAlarm(h, m, msg)
            }
            cmd.startsWith("set timer ") -> {
                val secs = cmd.removePrefix("set timer ").filter { it.isDigit() }.toIntOrNull()
                if (secs == null) "Format: set timer 60" else meetingManager.setTimer(secs)
            }
            cmd.startsWith("create meeting ") -> {
                val title = original.substringAfter("create meeting ", "").trim().ifBlank { "Ultron Meeting" }
                meetingManager.openCalendarInsert(title)
            }

            cmd == "help" -> helpText()

            else -> "Command samajh nahi aayi. 'help' likho."
        }
    }

    fun helpText(): String = """
Ultron commands:
- all apps
- open <app> / <app> kholo
- torch on/off/toggle
- brightness 40 / volume 60
- remember key = value / recall key / forget key / list memory
- generate image <prompt>
- generate video <prompt>
- list files [path] / search file <name> / rename file /path/old :: newname
- last notification / last call / reply suggestion busy
- set alarm 07:30 message / set timer 60 / create meeting <title>
- create website <name> / create python <name>
- edit media <path> (hook)
""".trimIndent()
}
