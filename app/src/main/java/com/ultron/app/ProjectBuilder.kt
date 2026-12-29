package com.ultron.app

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 11. ProjectBuilder - website/app template generator hook for GitHub push.
 * Generates local templates; GitHub push can be wired via token + API/worker.
 */
class ProjectBuilder(private val context: Context) {

    enum class TemplateType { WEBSITE_HTML, ANDROID_APP, PYTHON_SCRIPT }

    data class ProjectSpec(
        val name: String,
        val type: TemplateType,
        val description: String = ""
    )

    data class GitHubPushConfig(
        val repoFullName: String, // owner/repo
        val branch: String = "main",
        val tokenProvider: () -> String? = { null }
    )

    interface GitHubPusher {
        fun push(projectDir: File, config: GitHubPushConfig): Result<String>
    }

    /** Pushes all generated project files to GitHub using the REST Contents API. */
    class GitHubApiPusher : GitHubPusher {
        override fun push(projectDir: File, config: GitHubPushConfig): Result<String> = runCatching {
            val token = config.tokenProvider()?.trim().orEmpty()
            require(token.isNotEmpty()) { "GitHub token missing (⚙ KEY me ghp_... token save karo)." }
            val repo = config.repoFullName.trim().trim('/')
            require(repo.contains('/')) { "Repo format 'owner/repo' hona chahiye." }
            val files = projectDir.walkTopDown().filter { it.isFile }.toList()
            require(files.isNotEmpty()) { "Push karne ke liye koi files nahi mili." }

            var uploaded = 0
            for (f in files) {
                val rel = f.relativeTo(projectDir).path.replace('\\', '/')
                val apiUrl = "https://api.github.com/repos/$repo/contents/${projectDir.name}/$rel"
                val existingSha = fetchExistingSha(apiUrl, token, config.branch)
                val payload = JSONObject().apply {
                    put("message", "Add $rel from UltronApp")
                    put("content", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
                    put("branch", config.branch)
                    if (!existingSha.isNullOrBlank()) put("sha", existingSha)
                }
                val conn = (URL(apiUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    connectTimeout = 15000
                    readTimeout = 20000
                    doOutput = true
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                try {
                    conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    if (code !in 200..299) {
                        val err = conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty().take(160)
                        throw IllegalStateException("GitHub HTTP $code on $rel: $err")
                    }
                    uploaded++
                } finally {
                    conn.disconnect()
                }
            }
            "https://github.com/$repo (${uploaded} files pushed to ${config.branch})"
        }

        private fun fetchExistingSha(apiUrl: String, token: String, branch: String): String? {
            return try {
                val conn = (URL("$apiUrl?ref=$branch").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Accept", "application/vnd.github+json")
                }
                try {
                    if (conn.responseCode !in 200..299) return null
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    JSONObject(body).optString("sha", "").ifBlank { null }
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    private var pusher: GitHubPusher = GitHubApiPusher()

    fun setPusher(pusher: GitHubPusher) { this.pusher = pusher }

    fun generate(spec: ProjectSpec): Result<File> {
        val safe = spec.name.trim().replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "ultron_project" }
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "projects/$safe")
        if (!dir.exists() && !dir.mkdirs()) return Result.failure(RuntimeException("Project dir create nahi hua."))

        return try {
            when (spec.type) {
                TemplateType.WEBSITE_HTML -> writeWebsiteTemplate(dir, safe, spec.description)
                TemplateType.ANDROID_APP -> writeAndroidTemplate(dir, safe, spec.description)
                TemplateType.PYTHON_SCRIPT -> writePythonTemplate(dir, safe, spec.description)
            }
            Result.success(dir)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun pushToGitHub(projectDir: File, config: GitHubPushConfig): String {
        return pusher.push(projectDir, config).fold(
            onSuccess = { "GitHub push: $it" },
            onFailure = { "Push pending/failed: ${it.message}" }
        )
    }

    private fun writeWebsiteTemplate(dir: File, name: String, desc: String) {
        File(dir, "index.html").writeText(
            """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>$name</title>
  <style>
    body { font-family: system-ui, sans-serif; margin: 40px; background:#0d0f18; color:#e8eefc; }
    .card { max-width: 720px; padding: 24px; border: 1px solid #2a3352; border-radius: 12px; }
  </style>
</head>
<body>
  <div class="card">
    <h1>$name</h1>
    <p>${desc.ifBlank { "Generated by Ultron ProjectBuilder." }}</p>
    <p>Created: ${now()}</p>
  </div>
</body>
</html>
""".trimIndent()
        )
        File(dir, "README.md").writeText("# $name\n\n${desc.ifBlank { "Website template generated by Ultron." }}\n")
    }

    private fun writeAndroidTemplate(dir: File, name: String, desc: String) {
        File(dir, "README.md").writeText(
            "# $name\n\n${desc.ifBlank { "Android app template placeholder." }}\n\n" +
                "Next step: add Gradle + app module or copy from UltronApp base.\n"
        )
        File(dir, "MainActivity.kt").writeText(
            """package com.example.${name.lowercase(Locale.ROOT)}

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // TODO: $name UI
    }
}
""".trimIndent()
        )
    }

    private fun writePythonTemplate(dir: File, name: String, desc: String) {
        File(dir, "main.py").writeText(
            """# $name
# ${desc.ifBlank { "Generated by Ultron ProjectBuilder." }}

def main():
    print("Hello from $name")

if __name__ == "__main__":
    main()
""".trimIndent()
        )
        File(dir, "README.md").writeText("# $name\n\n${desc.ifBlank { "Python template." }}\n")
    }

    private fun now(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
