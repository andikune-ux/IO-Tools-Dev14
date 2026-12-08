package dev.andikune.iottools.tools.ucbrowser

import dev.andikune.iottools.tools.common.AppDownloadManager
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

object UcBrowserDownloadService {
    fun normalizeDownloadUrl(raw: String): String? {
        val clean = raw.trim()
        if (clean.isBlank() || clean.length > 8192 || clean.any { it.isISOControl() }) return null
        val candidate = if ("://" in clean) clean else "https://$clean"
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        if (uri.scheme?.equals("https", true) != true || uri.userInfo != null) return null
        val normalized = uri.toASCIIString()
        return normalized.takeIf(AppDownloadManager::isSecureDownloadUrl)
    }

    fun fileNameFromUrl(url: String): String {
        val path = runCatching { URI(url).rawPath.orEmpty() }.getOrDefault("")
        val encodedName = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: "download.bin"
        val decoded = runCatching {
            URLDecoder.decode(encodedName.replace("+", "%2B"), StandardCharsets.UTF_8.name())
        }.getOrDefault(encodedName)
        val safe = decoded
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .trim('.')
            .take(120)
        return safe.ifBlank { "download.bin" }
    }

    fun mimeTypeForUrl(url: String): String {
        val extension = runCatching { URI(url).path.orEmpty().substringAfterLast('.', "").lowercase() }
            .getOrDefault("")
        return when (extension) {
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "webm", "mkv" -> "video/webm"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "wav" -> "audio/wav"
            "ogg", "opus" -> "audio/ogg"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }
    }
}
