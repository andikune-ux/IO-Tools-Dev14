package dev.andikune.iottools.tools.instagram

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import java.net.URI

enum class InstagramMediaType {
    VIDEO,
    PHOTO,
    CAROUSEL
}

data class InstagramMediaItem(
    val url: String,
    val isVideo: Boolean,
    val previewUrl: String?,
    val index: Int,
    val isCarousel: Boolean = false
)

data class InstagramPostData(
    val shortcode: String,
    val caption: String,
    val ownerUsername: String,
    val ownerAvatar: String?,
    val mediaType: InstagramMediaType,
    val mediaList: List<InstagramMediaItem>,
    val likeCount: Int,
    val commentCount: Int,
    val sourceUrl: String,
    val isCarousel: Boolean
)

object InstagramDownloaderService {

    private val mediaCdnSuffixes = setOf(".cdninstagram.com", ".fbcdn.net")

    fun extractShortcode(rawUrl: String): String? {
        val normalized = normalizeInstagramUrl(rawUrl) ?: return null
        val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        val typeIndex = segments.indexOfFirst { it in setOf("p", "reel", "reels", "tv") }
        if (typeIndex < 0 || typeIndex + 1 >= segments.size) return null
        return segments[typeIndex + 1].takeIf { it.matches(Regex("^[A-Za-z0-9_-]+$")) }
    }

    fun normalizeInstagramUrl(rawUrl: String): String? {
        val clean = rawUrl.trim()
        if (clean.isBlank() || clean.length > 2048 || clean.any { it.isISOControl() }) return null
        val candidate = if ("://" in clean) clean else "https://$clean"
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val allowedHosts = setOf("instagram.com", "www.instagram.com", "m.instagram.com", "instagr.am", "www.instagr.am")
        if (uri.scheme?.lowercase() !in setOf("http", "https") ||
            uri.userInfo != null || (uri.port != -1 && uri.port !in setOf(80, 443)) ||
            host !in allowedHosts
        ) return null

        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        val typeIndex = segments.indexOfFirst { it in setOf("p", "reel", "reels", "tv") }
        if (typeIndex < 0 || typeIndex + 1 >= segments.size) return null
        val type = if (segments[typeIndex] == "reels") "reel" else segments[typeIndex]
        val shortcode = segments[typeIndex + 1]
        if (!shortcode.matches(Regex("^[A-Za-z0-9_-]+$"))) return null
        return "https://www.instagram.com/$type/$shortcode/"
    }

    fun isAllowedMediaUrl(rawUrl: String): Boolean {
        if (rawUrl.isBlank() || rawUrl.length > 8192) return false
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (uri.scheme?.lowercase() != "https" || uri.userInfo != null ||
            (uri.port != -1 && uri.port != 443) || host.length > 253 ||
            host.split('.').any { label ->
                label.isBlank() || label.length > 63 ||
                    !label.matches(Regex("^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$"))
            } || host.matches(Regex("^[0-9.]+$"))
        ) return false
        return mediaCdnSuffixes.any { host.endsWith(it) }
    }

    /**
     * Extracts public Instagram posts/Reels/carousels locally with yt-dlp.
     * No SnapInsta, Cobalt, or anonymous third-party resolver is contacted.
     */
    suspend fun fetchPostDetails(rawUrl: String): Result<InstagramPostData> {
        val sourceUrl = normalizeInstagramUrl(rawUrl)
            ?: return Result.failure(IllegalArgumentException("Masukkan URL Instagram Post, Reel, atau IGTV yang valid."))
        return Result.failure(
            UnsupportedOperationException("Ekstraksi Instagram sementara dinonaktifkan karena engine yt-dlp/FFmpeg telah dilepas. Fitur ini akan dibangun ulang.")
        )
    }

    fun enqueueDownload(
        context: Context,
        sourceUrl: String,
        mediaItem: InstagramMediaItem,
        shortcode: String,
        author: String
    ) {
        Toast.makeText(
            context,
            "Unduhan Instagram sementara dinonaktifkan sampai engine baru tersedia.",
            Toast.LENGTH_LONG
        ).show()
    }

    fun sharePost(context: Context, shortcode: String, caption: String) {
        try {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "Instagram Media")
                putExtra(Intent.EXTRA_TEXT, "Instagram Post: https://www.instagram.com/p/$shortcode/\n\n$caption")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(shareIntent, "Bagikan Post Instagram"))
        } catch (e: Exception) {
            Toast.makeText(context, "Gagal membagikan link: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
