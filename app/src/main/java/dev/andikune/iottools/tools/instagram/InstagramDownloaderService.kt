package dev.andikune.iottools.tools.instagram

import android.content.Context
import android.content.Intent
import android.widget.Toast
import dev.andikune.iottools.tools.common.AppDownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

enum class InstagramMediaType { VIDEO, PHOTO, CAROUSEL }

data class InstagramMediaItem(
    val url: String, val isVideo: Boolean, val previewUrl: String?,
    val index: Int, val isCarousel: Boolean = false
)

data class InstagramPostData(
    val shortcode: String, val caption: String, val ownerUsername: String,
    val ownerAvatar: String?, val mediaType: InstagramMediaType,
    val mediaList: List<InstagramMediaItem>, val likeCount: Int,
    val commentCount: Int, val sourceUrl: String, val isCarousel: Boolean
)

object InstagramDownloaderService {
    private val mediaCdnSuffixes = setOf(".cdninstagram.com", ".fbcdn.net")
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS).build()
    }

    fun extractShortcode(rawUrl: String): String? {
        val normalized = normalizeInstagramUrl(rawUrl) ?: return null
        val parts = runCatching { URI(normalized).path.orEmpty().split('/').filter(String::isNotBlank) }.getOrNull() ?: return null
        val i = parts.indexOfFirst { it in setOf("p", "reel", "reels", "tv") }
        return parts.getOrNull(i + 1)?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]+$")) }
    }

    fun normalizeInstagramUrl(rawUrl: String): String? {
        val clean = rawUrl.trim()
        if (clean.isBlank() || clean.length > 2048 || clean.any { it.isISOControl() }) return null
        val uri = runCatching { URI(if ("://" in clean) clean else "https://$clean") }.getOrNull() ?: return null
        val host = uri.host?.lowercase() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null ||
            (uri.port != -1 && uri.port !in setOf(80, 443)) ||
            host !in setOf("instagram.com", "www.instagram.com", "m.instagram.com", "instagr.am", "www.instagr.am")) return null
        val parts = uri.path.orEmpty().split('/').filter(String::isNotBlank)
        val i = parts.indexOfFirst { it in setOf("p", "reel", "reels", "tv") }
        if (i < 0) return null
        val code = parts.getOrNull(i + 1)?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]+$")) } ?: return null
        val type = if (parts[i] == "reels") "reel" else parts[i]
        return "https://www.instagram.com/$type/$code/"
    }

    fun isVideoMediaFormat(format: String?, extension: String): Boolean {
        val codec = format?.trim()?.lowercase().orEmpty()
        if (codec.isNotEmpty()) return codec !in setOf("none", "unknown", "image")
        return extension.trim().lowercase().removePrefix(".") in setOf("mp4", "m4v", "mov", "webm")
    }

    fun isImageMediaFormat(extension: String): Boolean =
        extension.trim().lowercase().removePrefix(".") in setOf("jpg", "jpeg", "png", "webp", "avif")

    fun isAllowedMediaUrl(rawUrl: String): Boolean {
        if (rawUrl.isBlank() || rawUrl.length > 8192) return false
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (uri.scheme?.lowercase() != "https" || uri.userInfo != null ||
            (uri.port != -1 && uri.port != 443) || host.length > 253 ||
            host.split('.').any { it.isBlank() || it.length > 63 || !it.matches(Regex("^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$")) } ||
            host.matches(Regex("^[0-9.]+$"))) return false
        return mediaCdnSuffixes.any(host::endsWith)
    }

    suspend fun fetchPostDetails(rawUrl: String): Result<InstagramPostData> = withContext(Dispatchers.IO) {
        runCatching {
            val pageUrl = normalizeInstagramUrl(rawUrl)
                ?: throw IllegalArgumentException("Masukkan URL Instagram Post, Reel, atau IGTV publik yang valid.")
            val shortcode = extractShortcode(pageUrl) ?: throw IllegalArgumentException("Kode Post Instagram tidak ditemukan.")
            val request = Request.Builder().url(pageUrl).header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-US,en;q=0.9").build()
            val html = client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IllegalStateException(
                    if (response.code in setOf(401, 403, 429)) "Instagram membatasi akses. Pastikan konten publik atau coba lagi nanti."
                    else "Instagram mengembalikan HTTP ${response.code}."
                )
                response.body?.string()?.takeIf(String::isNotBlank)
                    ?: throw IllegalStateException("Instagram tidak mengirim halaman konten.")
            }
            val videos = jsonValues(html, "video_url").filter(::isAllowedMediaUrl).distinct()
            val images = jsonValues(html, "display_url").filter(::isAllowedMediaUrl).distinct()
            val ogVideo = meta(html, "og:video")?.decode()?.takeIf(::isAllowedMediaUrl)
            val ogImage = meta(html, "og:image")?.decode()?.takeIf(::isAllowedMediaUrl)
            val urls = (videos + listOfNotNull(ogVideo) + images + listOfNotNull(ogImage)).distinct()
            if (urls.isEmpty()) throw IllegalStateException("URL media tidak ditemukan. Konten mungkin privat, dibatasi, atau format halaman Instagram berubah.")
            val media = urls.mapIndexed { index, url ->
                val video = url in videos || url == ogVideo
                InstagramMediaItem(url, video, if (video) ogImage else url, index, urls.size > 1)
            }
            val caption = meta(html, "og:description")?.decode().orEmpty()
            val owner = jsonValues(html, "username").firstOrNull() ?: meta(html, "profile:username") ?: "instagram"
            InstagramPostData(
                shortcode, caption, owner, ogImage,
                when { media.size > 1 -> InstagramMediaType.CAROUSEL; media.first().isVideo -> InstagramMediaType.VIDEO; else -> InstagramMediaType.PHOTO },
                media, 0, 0, pageUrl, media.size > 1
            )
        }
    }

    fun enqueueDownload(context: Context, sourceUrl: String, mediaItem: InstagramMediaItem, shortcode: String, author: String) {
        if (!isAllowedMediaUrl(mediaItem.url)) {
            Toast.makeText(context, "URL media Instagram tidak valid atau tidak aman.", Toast.LENGTH_LONG).show()
            return
        }
        val ext = if (mediaItem.isVideo) "mp4" else "jpg"
        val safeAuthor = author.replace(Regex("[^A-Za-z0-9_-]"), "_").take(40).ifBlank { "instagram" }
        AppDownloadManager.startDownload(
            context, mediaItem.url,
            "instagram_${shortcode}_${mediaItem.index + 1}_$safeAuthor.$ext",
            "Instagram · $shortcode · item ${mediaItem.index + 1}",
            if (mediaItem.isVideo) "video/mp4" else "image/jpeg",
            customHeaders = mapOf("Referer" to "https://www.instagram.com/")
        )
    }

    fun sharePost(context: Context, shortcode: String, caption: String) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, "Instagram Media")
                putExtra(Intent.EXTRA_TEXT, "Instagram Post: https://www.instagram.com/p/$shortcode/\n\n$caption")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Bagikan Post Instagram"))
        } catch (e: Exception) {
            Toast.makeText(context, "Gagal membagikan link: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun jsonValues(source: String, key: String): List<String> =
        Regex("""["']${Regex.escape(key)}["']\s*:\s*["']((?:\\\\.|[^"'\\\\])*)["']""")
            .findAll(source).map { it.groupValues[1].decode() }.toList()

    private fun meta(source: String, property: String): String? {
        val tag = Regex("""<meta\b[^>]*(?:property|name)=["']${Regex.escape(property)}["'][^>]*>""", RegexOption.IGNORE_CASE)
            .find(source)?.value ?: return null
        return Regex("""content=["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)
    }

    private fun String.decode(): String = replace("\\/", "/").replace("\\u0026", "&")
        .replace("\\u003D", "=").replace("\\u002F", "/").replace("\\u003C", "<")
        .replace("\\u003E", ">").replace("&amp;", "&")

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
}