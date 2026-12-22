package com.ultron.app

import android.content.Context
import android.os.Environment
import java.io.File
import java.util.Locale

/**
 * 7. FileManager - search, rename, list files.
 */
class FileManager(private val context: Context) {

    data class FileItem(
        val name: String,
        val path: String,
        val isDir: Boolean,
        val sizeBytes: Long,
        val lastModified: Long
    )

    fun defaultRoot(): File =
        context.getExternalFilesDir(null) ?: context.filesDir

    fun listFiles(dirPath: String? = null, limit: Int = 100): List<FileItem> {
        val dir = dirPath?.let { File(it) } ?: defaultRoot()
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        return dir.listFiles().orEmpty()
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) }))
            .take(limit)
            .map { it.toItem() }
    }

    fun searchFiles(query: String, rootPath: String? = null, maxResults: Int = 50): List<FileItem> {
        val q = query.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) return emptyList()
        val root = rootPath?.let { File(it) } ?: defaultRoot()
        if (!root.exists()) return emptyList()
        val out = mutableListOf<FileItem>()
        fun walk(f: File) {
            if (out.size >= maxResults) return
            val children = f.listFiles() ?: return
            for (child in children) {
                if (out.size >= maxResults) return
                if (child.name.lowercase(Locale.ROOT).contains(q)) out.add(child.toItem())
                if (child.isDirectory) walk(child)
            }
        }
        walk(root)
        return out
    }

    fun renameFile(path: String, newName: String): String {
        val file = File(path)
        if (!file.exists()) return "File nahi mili: $path"
        val safeName = newName.trim()
        if (safeName.isEmpty() || safeName.contains('/') || safeName.contains('\\')) {
            return "Invalid new name."
        }
        val target = File(file.parentFile, safeName)
        if (target.exists()) return "Isi naam ki file pehle se hai: ${target.name}"
        return if (file.renameTo(target)) "Renamed to: ${target.absolutePath}"
        else "Rename failed."
    }

    fun info(path: String): String {
        val f = File(path)
        if (!f.exists()) return "Path nahi mila: $path"
        return buildString {
            append("Name: ${f.name}\n")
            append("Path: ${f.absolutePath}\n")
            append("Type: ${if (f.isDirectory) "Directory" else "File"}\n")
            append("Size: ${f.length()} bytes")
        }
    }

    fun publicDownloads(): File? =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    private fun File.toItem() = FileItem(
        name = name,
        path = absolutePath,
        isDir = isDirectory,
        sizeBytes = length(),
        lastModified = lastModified()
    )
}
