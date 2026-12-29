package com.ultron.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream

/**
 * 4. MediaEditor - built-in Android engine for image compression and video thumbnail extraction,
 * plus extensible interface for custom FFmpeg/API pipelines.
 */
class MediaEditor(private val context: Context) {

    data class EditRequest(
        val inputPath: String,
        val outputPath: String,
        val operation: Operation,
        val params: Map<String, String> = emptyMap()
    )

    enum class Operation {
        TRIM, MERGE, ADD_MUSIC, ADD_TEXT, TRANSCRIBE, COMPRESS, THUMBNAIL, AI_CAPTION
    }

    interface EditingEngine {
        fun isAvailable(): Boolean
        fun execute(request: EditRequest): Result<String>
    }

    /** Native Android SDK engine for image compression and video frame thumbnails. */
    class AndroidBuiltInEngine : EditingEngine {
        override fun isAvailable(): Boolean = true

        override fun execute(request: EditRequest): Result<String> = runCatching {
            val inFile = File(request.inputPath)
            val outFile = File(request.outputPath)
            outFile.parentFile?.mkdirs()

            when (request.operation) {
                Operation.COMPRESS -> {
                    val bmp = BitmapFactory.decodeFile(inFile.absolutePath)
                        ?: throw IllegalArgumentException("Supported image file decode nahi hui (video compress ke liye FFmpeg chahiye).")
                    val quality = request.params["quality"]?.toIntOrNull()?.coerceIn(20, 95) ?: 75
                    FileOutputStream(outFile).use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
                    }
                    bmp.recycle()
                    "${outFile.absolutePath} (${outFile.length() / 1024} KB)"
                }
                Operation.THUMBNAIL -> {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(inFile.absolutePath)
                        val timeUs = (request.params["timeSec"]?.toLongOrNull() ?: 1L) * 1_000_000L
                        val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: throw IllegalStateException("Video thumbnail extract nahi ho paya.")
                        FileOutputStream(outFile).use { out ->
                            frame.compress(Bitmap.CompressFormat.JPEG, 88, out)
                        }
                        frame.recycle()
                        outFile.absolutePath
                    } finally {
                        retriever.release()
                    }
                }
                else -> throw UnsupportedOperationException("${request.operation} ke liye external FFmpeg/AI backend engine chahiye.")
            }
        }
    }

    private var engine: EditingEngine = AndroidBuiltInEngine()

    fun setEngine(engine: EditingEngine) {
        this.engine = engine
    }

    fun edit(request: EditRequest): String {
        val input = File(request.inputPath)
        if (!input.exists()) return "Input file nahi mili: ${request.inputPath}"
        if (!engine.isAvailable()) {
            return "MediaEditor engine configured nahi hai."
        }
        return engine.execute(request).fold(
            onSuccess = { "Edit done: $it" },
            onFailure = { "Edit failed: ${it.message}" }
        )
    }

    fun supportedOperations(): List<String> = Operation.values().map { it.name }
}
