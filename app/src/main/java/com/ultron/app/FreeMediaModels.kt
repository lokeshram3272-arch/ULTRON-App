package com.ultron.app

import android.net.Uri

/**
 * 5. FreeMediaModels - free image generation via Pollinations + video model hook.
 * Pollinations image endpoint needs no key for basic usage.
 */
class FreeMediaModels {

    data class ImageRequest(
        val prompt: String,
        val width: Int = 1024,
        val height: Int = 1024,
        val model: String = "flux",
        val seed: Int? = null,
        val nologo: Boolean = true
    )

    data class VideoRequest(
        val prompt: String,
        val durationSec: Int = 4,
        val model: String = "placeholder"
    )

    interface VideoModelProvider {
        fun isAvailable(): Boolean
        fun generate(request: VideoRequest): Result<String> // returns URL/path
    }

    class PlaceholderVideoProvider : VideoModelProvider {
        override fun isAvailable(): Boolean = false
        override fun generate(request: VideoRequest): Result<String> =
            Result.failure(UnsupportedOperationException("Video model hook ready; provider not configured."))
    }

    private var videoProvider: VideoModelProvider = PlaceholderVideoProvider()

    fun setVideoProvider(provider: VideoModelProvider) {
        videoProvider = provider
    }

    /** Builds a Pollinations image URL (GET). Can be loaded by an image loader or downloaded. */
    fun buildPollinationsImageUrl(req: ImageRequest): String {
        val encoded = Uri.encode(req.prompt.trim())
        val base = "https://image.pollinations.ai/prompt/$encoded"
        val params = mutableListOf(
            "width=${req.width}",
            "height=${req.height}",
            "model=${Uri.encode(req.model)}",
            "nologo=${req.nologo}"
        )
        req.seed?.let { params.add("seed=$it") }
        return "$base?${params.joinToString("&")}"
    }

    fun generateImageUrl(prompt: String): String {
        if (prompt.isBlank()) return ""
        return buildPollinationsImageUrl(ImageRequest(prompt = prompt))
    }

    fun generateVideo(request: VideoRequest): String {
        if (!videoProvider.isAvailable()) {
            return "Video hook ready. Prompt: \"${request.prompt}\". Configure a free video provider to generate."
        }
        return videoProvider.generate(request).fold(
            onSuccess = { "Video generated: $it" },
            onFailure = { "Video generation failed: ${it.message}" }
        )
    }
}
