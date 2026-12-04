package dev.andikune.iottools.tools.youtube

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

data class YouTubeVideoFormat(
    val formatId: String,
    val label: String,
    val resolution: String,
    val ext: String,
    val isAudioOnly: Boolean,
    val hasAudio: Boolean,
    val approximateSize: String,
    val directUrl: String
)

data class YouTubeVideoData(
    val videoId: String,
    val title: String,
    val author: String,
    val authorUrl: String,
    val thumbnailUrl: String,
    val durationSeconds: Int,
    val formats: List<YouTubeVideoFormat>,
    val directStreamUrl: String
)

/**
 * Temporary lightweight placeholder while the YouTube downloader is redesigned.
 * yt-dlp and FFmpeg are deliberately not packaged in the base application.
 */
object YouTubeDownloaderService {

    fun extractVideoId(rawUrl: String): String? {
        val clean = rawUrl.trim()
        val idPattern = Regex("^[A-Za-z0-9_-]{11}$")
        if (idPattern.matches(clean)) return clean

        val uri = runCatching { java.net.URI(clean) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val allowedHosts = setOf("youtu.be", "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com")
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null) return null
        if (uri.port != -1 && uri.port !in setOf(80, 443)) return null
        if (host !in allowedHosts) return null

        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        val queryId = uri.rawQuery.orEmpty().split('&')
            .firstOrNull { it.substringBefore('=') == "v" }
            ?.substringAfter('=', "")
        val candidate = when {
            host == "youtu.be" -> segments.firstOrNull()
            uri.path == "/watch" -> queryId
            else -> if (segments.size >= 2 && segments[0] in setOf("embed", "shorts", "v", "live")) segments[1] else null
        } ?: return null
        return candidate.takeIf { idPattern.matches(it) }
    }

    /**
     * Keeps format IDs restricted to a single safe yt-dlp selector token.
     * This helper is retained for validation/tests; the downloader engine is disabled.
     */
    fun buildFormatSelector(formatId: String, hasAudio: Boolean): String? {
        val id = formatId.trim()
        if (!Regex("^[A-Za-z0-9_-]{1,32}$").matches(id)) return null
        return if (hasAudio) id else "$id+bestaudio/$id"
    }

    fun isSupportedFormatExtension(extension: String, audioOnly: Boolean): Boolean {
        val ext = extension.trim().removePrefix(".").lowercase()
        return if (audioOnly) {
            ext in setOf("m4a", "webm", "mp3", "aac", "oga", "opus", "wav")
        } else {
            ext in setOf("mp4", "webm")
        }
    }

    fun mimeTypeForOutputExtension(extension: String): String? {
        return when (extension.trim().removePrefix(".").lowercase()) {
            "mp4" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "opus" -> "audio/opus"
            "oga" -> "audio/ogg"
            "wav" -> "audio/wav"
            else -> null
        }
    }

    suspend fun fetchVideoDetails(rawUrl: String): Result<YouTubeVideoData> {
        if (extractVideoId(rawUrl) == null) {
            return Result.failure(IllegalArgumentException("Tautan YouTube tidak valid."))
        }
        return Result.failure(IllegalStateException("YouTube Downloader sedang dinonaktifkan sementara untuk perombakan."))
    }

    fun enqueueDownload(
        context: Context,
        format: YouTubeVideoFormat,
        videoTitle: String,
        videoId: String,
        onStarted: (String) -> Unit = {},
        onProgress: (Float, Long) -> Unit = { _, _ -> },
        onFinished: (String, Result<Uri>) -> Unit = { _, _ -> }
    ): String? {
        Toast.makeText(context, "Fitur unduhan YouTube sedang dinonaktifkan sementara untuk perombakan.", Toast.LENGTH_LONG).show()
        return null
    }

    fun cancelDownload(processId: String) = Unit

    fun openInYouTube(context: Context, videoId: String) {
        val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$videoId")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(appIntent) }.onFailure {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$videoId")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    fun shareVideo(context: Context, videoId: String, title: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, "Tonton video YouTube: $title\nhttps://youtu.be/$videoId")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(Intent.createChooser(shareIntent, "Bagikan Video YouTube")) }
            .onFailure { Toast.makeText(context, "Gagal membagikan link: ${it.message}", Toast.LENGTH_SHORT).show() }
    }
}
