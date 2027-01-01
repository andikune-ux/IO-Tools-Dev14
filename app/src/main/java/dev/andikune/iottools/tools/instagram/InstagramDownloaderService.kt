package dev.andikune.iottools.tools.instagram

import android.content.Context
import android.content.Intent
import android.widget.Toast
import dev.andikune.iottools.tools.common.AppDownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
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
    // Follow redirects manually and only while the destination remains on trusted Instagram hosts.
    private val redirectClient by lazy { client.newBuilder().followRedirects(false).followSslRedirects(false).build() }
    private val instagramHosts = setOf(
        "instagram.com", "www.instagram.com", "m.instagram.com",
        "instagr.am", "www.instagr.am", "vm.instagram.com"
    )

    fun extractShortcode(rawUrl: String): String? {
        val normalized = normalizeInstagramUrl(rawUrl) ?: return null
        val parts = runCatching { URI(normalized).path.orEmpty().split('/').filter(String::isNotBlank) }.getOrNull() ?: return null
        val i = parts.indexOfFirst { it in setOf("p", "reel", "reels", "tv") }
        return parts.getOrNull(i + 1)?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]+$")) }
    }

    private fun parseInstagramUri(rawUrl: String): URI? {
        val clean = rawUrl.trim()
        if (clean.isBlank() || clean.length > 2048 || clean.any { it.isISOControl() }) return null
        val uri = runCatching { URI(if ("://" in clean) clean else "https://$clean") }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (uri.scheme?.lowercase() != "https" || uri.userInfo != null ||
            (uri.port != -1 && uri.port != 443) || host !in instagramHosts) return null
        return uri
    }

    /** Accept direct post links and Instagram share/short links that require redirect resolution. */
    fun isSupportedInstagramInputUrl(rawUrl: String): Boolean {
        val uri = parseInstagramUri(rawUrl) ?: return false
        val parts = uri.path.orEmpty().split('/').filter(String::isNotBlank)
        val directIndex = parts.indexOfFirst { it in setOf("p", "reel", "reels", "tv") }
        if (directIndex >= 0) {
            return uri.host != "vm.instagram.com" &&
                parts.getOrNull(directIndex + 1)?.matches(Regex("^[A-Za-z0-9_-]+$")) == true
        }
        if (parts.size == 2 && parts[0] == "share") {
            return uri.host in setOf("instagram.com", "www.instagram.com", "m.instagram.com") &&
                parts[1].matches(Regex("^[A-Za-z0-9_-]+$"))
        }
        return uri.host == "vm.instagram.com" && parts.isNotEmpty() &&
            parts.first().matches(Regex("^[A-Za-z0-9_-]+$"))
    }

    fun normalizeInstagramUrl(rawUrl: String): String? {
        val uri = parseInstagramUri(rawUrl) ?: return null
        val parts = uri.path.orEmpty().split('/').filter(String::isNotBlank)
        val i = parts.indexOfFirst { it in setOf("p", "reel", "reels", "tv") }
        if (i < 0 || uri.host == "vm.instagram.com") return null
        val code = parts.getOrNull(i + 1)?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]+$")) } ?: return null
        val type = if (parts[i] == "reels") "reel" else parts[i]
        return "https://www.instagram.com/$type/$code/"
    }

    private fun resolveInitialInstagramUrl(rawUrl: String): String {
        if (!isSupportedInstagramInputUrl(rawUrl)) {
            throw IllegalArgumentException("Masukkan URL Instagram Post, Reel, IGTV, Share, atau tautan pendek publik yang valid.")
        }
        return parseInstagramUri(rawUrl)!!.toString()
    }

    /** Resolve at most five redirects and reject every destination outside the trusted Instagram host allowlist. */
    private fun fetchResolvedPublicPage(rawUrl: String): Pair<String, String> {
        var currentUrl = resolveInitialInstagramUrl(rawUrl)
        repeat(6) { redirectCount ->
            val request = Request.Builder().url(currentUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Referer", "https://www.instagram.com/").get().build()
            redirectClient.newCall(request).execute().use { response ->
                if (response.code in setOf(301, 302, 303, 307, 308)) {
                    if (redirectCount == 5) throw IllegalStateException("Tautan Instagram terlalu banyak melakukan pengalihan.")
                    val location = response.header("Location")
                        ?: throw IllegalStateException("Instagram mengirim pengalihan tanpa alamat tujuan.")
                    val next = runCatching { URI(currentUrl).resolve(location) }.getOrNull()
                        ?: throw IllegalStateException("Alamat pengalihan Instagram tidak valid.")
                    val nextUrl = next.toString()
                    if (parseInstagramUri(nextUrl) == null) {
                        throw IllegalStateException("Pengalihan dihentikan karena tujuan bukan domain Instagram yang tepercaya.")
                    }
                    currentUrl = nextUrl
                } else {
                    if (!response.isSuccessful) throw IllegalStateException(
                        when (response.code) {
                            401, 403 -> "Instagram menolak akses ke konten ini. Konten mungkin privat atau memerlukan sesi login."
                            429 -> "Instagram membatasi permintaan sementara. Tunggu beberapa saat lalu coba lagi."
                            else -> "Instagram mengembalikan HTTP ${response.code}."
                        }
                    )
                    val html = response.body?.string()?.takeIf(String::isNotBlank)
                        ?: throw IllegalStateException("Instagram tidak mengirim halaman konten.")
                    val finalUrl = normalizeInstagramUrl(response.request.url.toString())
                        ?: extractResolvedContentUrl(html, response.request.url.toString())
                        ?: throw IllegalStateException("Instagram membuka halaman Share, tetapi alamat Post/Reel/IGTV tujuan tidak ditemukan. Pastikan konten dapat diakses publik.")
                    return finalUrl to html
                }
            }
        }
        throw IllegalStateException("Tautan Instagram tidak dapat diselesaikan.")
    }
    /**
     * Instagram sometimes serves /share/... as HTTP 200 and puts the actual media
     * permalink in canonical/OpenGraph metadata or a client-side redirect instead
     * of returning an HTTP Location header.
     */
    internal fun extractResolvedContentUrl(html: String, pageUrl: String): String? {
        // Share pages vary attribute order and may expose the target permalink in escaped JSON.
        val decoded = html
            .replace("\\/", "/")
            .replace("\\u002F", "/")
            .replace("\\u002f", "/")
            .replace("\\u003A", ":")
            .replace("\\u003a", ":")
            .replace("\\u0026", "&")
            .replace("&amp;", "&")
            .replace("&#x2F;", "/")
            .replace("&#47;", "/")
        val candidates = linkedSetOf<String>()

        fun addCandidate(raw: String?) {
            val value = raw?.trim()?.trim('"', '\'', ' ', '\t', '\r', '\n') ?: return
            if (value.isBlank()) return
            val resolved = runCatching { URI(pageUrl).resolve(value).toString() }.getOrNull() ?: return
            normalizeInstagramUrl(resolved)?.let(candidates::add)
        }

        // Read attributes independently so rel/property and href/content may appear in any order.
        val tagPattern = Regex("<(?:link|meta)\\b[^>]*>", RegexOption.IGNORE_CASE)
        val attributePattern = Regex("""([A-Za-z_:][-A-Za-z0-9_:.]*)\s*=\s*["']([^"']*)["']""")
        for (tag in tagPattern.findAll(decoded)) {
            val attributes = attributePattern.findAll(tag.value).associate {
                it.groupValues[1].lowercase() to it.groupValues[2]
            }
            val rel = attributes["rel"].orEmpty().lowercase()
            val property = attributes["property"].orEmpty().lowercase()
            if (rel.split(Regex("\\s+")).contains("canonical") || property == "og:url") {
                addCandidate(attributes["href"] ?: attributes["content"])
            }
            if (attributes["http-equiv"].equals("refresh", ignoreCase = true)) {
                Regex("""(?i)url\s*=\s*['"]?([^;'"]+)""")
                    .find(attributes["content"].orEmpty())?.groupValues?.getOrNull(1)?.let(::addCandidate)
            }
        }

        val patterns = listOf(
            Regex("""(?:window\.)?location(?:\.href)?\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""["'](?:permalink|shortcode_media_url|content_url)["']\s*:\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE),
            Regex("""https?://(?:www\.|m\.)?instagram\.com/(?:p|reel|reels|tv)/[A-Za-z0-9_-]+/?(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE),
            Regex("""(?<![A-Za-z0-9:/.-])/(?:p|reel|reels|tv)/[A-Za-z0-9_-]+/?(?:\?[^\s"'<>\\]*)?""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            for (match in pattern.findAll(decoded)) {
                val candidate = if (match.groupValues.size > 1 && match.groupValues[1].isNotBlank()) {
                    match.groupValues[1]
                } else match.value
                addCandidate(candidate)
            }
        }
        return candidates.firstOrNull()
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
            val (pageUrl, html) = fetchResolvedPublicPage(rawUrl)
            val shortcode = extractShortcode(pageUrl) ?: throw IllegalArgumentException("Kode Post Instagram tidak ditemukan.")
            val expectedMediaId = shortcodeToMediaId(shortcode)
            val product = extractPublicMediaObject(html, expectedMediaId, shortcode)
                ?: throw IllegalStateException("Data media Reel tidak ditemukan pada respons publik Instagram. Konten mungkin privat, dibatasi usia, atau Instagram sedang mengubah respons.")
            val media = extractMediaItems(product)
            if (media.isEmpty()) throw IllegalStateException("Data ditemukan, tetapi URL foto/video tidak tersedia untuk diunduh.")
            val caption = product.optJSONObject("caption")?.optString("text").orEmpty()
            val ownerObject = product.optJSONObject("user") ?: product.optJSONObject("owner")
            val owner = ownerObject?.optString("username")?.takeIf(String::isNotBlank) ?: "instagram"
            val avatar = ownerObject?.optString("profile_pic_url").orEmpty().takeIf(::isAllowedMediaUrl)
            InstagramPostData(
                shortcode, caption, owner, avatar,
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
            customHeaders = mapOf("Referer" to "https://www.instagram.com/"),
            acceptedContentTypes = if (mediaItem.isVideo) emptySet() else
                setOf("image/webp", "image/png", "image/avif"),
            outputDirectory = "IO Tools/Instagram"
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

    private fun shortcodeToMediaId(shortcode: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var value = BigInteger.ZERO
        val radix = BigInteger.valueOf(64L)
        for (character in shortcode) {
            val digit = alphabet.indexOf(character)
            if (digit < 0) throw IllegalArgumentException("Kode Instagram tidak valid.")
            value = value.multiply(radix).add(BigInteger.valueOf(digit.toLong()))
        }
        return value.toString()
    }

    /**
     * Read public JSON payloads from Instagram's page. Instagram changes the
     * script wrapper frequently, so do not depend on data-sjs being present.
     * This only parses data delivered in the public page response; it does not
     * attempt login, cookie injection, or access to private media.
     */
    internal fun extractPublicMediaObject(html: String, expectedId: String, expectedShortcode: String): JSONObject? {
        val scriptPattern = Regex(
            """<script\b[^>]*>(.*?)</script\s*>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        for (match in scriptPattern.findAll(html)) {
            val body = match.groupValues[1].trim()
            if (body.isBlank()) continue
            val candidates = sequence {
                runCatching { JSONObject(body) }.getOrNull()?.let { yield(it) }
                runCatching { JSONArray(body) }.getOrNull()?.let { yield(it) }
                // Some public pages wrap JSON in an assignment such as
                // window.__data = {...}; extract only the outer JSON object.
                val first = body.indexOf('{')
                val last = body.lastIndexOf('}')
                if (first >= 0 && last > first) {
                    runCatching { JSONObject(body.substring(first, last + 1)) }
                        .getOrNull()?.let { yield(it) }
                }
            }
            for (root in candidates) {
                findMediaObject(root, expectedId, expectedShortcode)?.let { return it }
            }
        }
        return null
    }

    private fun findMediaObject(value: Any?, expectedId: String, expectedShortcode: String): JSONObject? {
        when (value) {
            is JSONObject -> {
                val shortcode = value.optString("code")
                    .ifBlank { value.optString("shortcode") }
                val rawId = value.optString("pk")
                    .ifBlank { value.optString("id") }
                val id = rawId.substringBefore('_')
                val hasMedia = value.has("video_versions") ||
                    value.has("carousel_media") || value.has("image_versions2") ||
                    value.has("video_url") || value.has("display_url") ||
                    value.has("edge_sidecar_to_children") || value.has("video_resources") ||
                    (value.optBoolean("is_video", false) &&
                        (value.has("thumbnail_src") || value.has("thumbnail_url") || value.has("video_url")))
                if (hasMedia && (shortcode == expectedShortcode || id == expectedId)) return value

                val keys = value.keys()
                while (keys.hasNext()) {
                    findMediaObject(value.opt(keys.next()), expectedId, expectedShortcode)?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    findMediaObject(value.opt(i), expectedId, expectedShortcode)?.let { return it }
                }
            }
        }
        return null
    }

    private fun extractMediaItems(product: JSONObject): List<InstagramMediaItem> {
        // Legacy mobile payloads use carousel_media; GraphQL payloads use
        // edge_sidecar_to_children.edges[].node.
        val legacyChildren = product.optJSONArray("carousel_media")
        val graphQlEdges = product.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        val items = when {
            legacyChildren != null && legacyChildren.length() > 0 ->
                (0 until legacyChildren.length()).mapNotNull { legacyChildren.optJSONObject(it) }
            graphQlEdges != null && graphQlEdges.length() > 0 ->
                (0 until graphQlEdges.length()).mapNotNull { graphQlEdges.optJSONObject(it)?.optJSONObject("node") }
            else -> listOf(product)
        }

        return items.mapIndexedNotNull { index, item ->
            val images = item.optJSONObject("image_versions2")?.optJSONArray("candidates")
            val videos = item.optJSONArray("video_versions")
            val resources = item.optJSONArray("video_resources")
            val legacyVideoUrl = bestMediaUrl(videos) ?: bestMediaUrl(resources)
            val graphQlVideoUrl = item.optString("video_url").takeIf(::isAllowedMediaUrl)
            val graphQlImageUrl = item.optString("display_url").takeIf(::isAllowedMediaUrl)
                ?: item.optString("thumbnail_src").takeIf(::isAllowedMediaUrl)
                ?: item.optString("thumbnail_url").takeIf(::isAllowedMediaUrl)
            val imageUrl = bestMediaUrl(images) ?: graphQlImageUrl
            val videoUrl = legacyVideoUrl ?: graphQlVideoUrl
            val isVideo = videoUrl != null
            val mediaUrl = if (isVideo) videoUrl ?: return@mapIndexedNotNull null
                else imageUrl ?: videoUrl ?: return@mapIndexedNotNull null
            val preview = imageUrl ?: mediaUrl.takeUnless { isVideo }
            InstagramMediaItem(mediaUrl, isVideo, preview, index, items.size > 1)
        }
    }

    private fun bestMediaUrl(array: JSONArray?): String? {
        if (array == null) return null
        val candidates = (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { item ->
                val url = (item.optString("url").ifBlank { item.optString("src") }).takeIf(::isAllowedMediaUrl)
                url?.let { it to item.optInt("width", 0) }
            }
        }
        return candidates.maxByOrNull { it.second }?.first
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
}