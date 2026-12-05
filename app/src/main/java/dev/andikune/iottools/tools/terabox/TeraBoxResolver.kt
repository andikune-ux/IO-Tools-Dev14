package dev.andikune.iottools.tools.terabox

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

data class TeraBoxFile(
    val name: String,
    val directUrl: String,
    val sizeBytes: Long?,
    val thumbnailUrl: String?,
    val extension: String
) {
    val mimeType: String
        get() = when (extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "mp3" -> "audio/mpeg"
            "m4a", "aac" -> "audio/mp4"
            "ogg", "opus" -> "audio/ogg"
            "wav" -> "audio/wav"
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            "txt" -> "text/plain"
            "html", "htm" -> "text/html"
            else -> "application/octet-stream"
        }
}

object TeraBoxResolver {
    private val supportedHosts = setOf(
        "terabox.com", "terabox.app", "1024terabox.com", "teraboxapp.com",
        "teraboxlink.com", "terasharelink.com", "teraboxshare.com", "1024tera.com",
        "4funbox.com", "mirrobox.com", "nephobox.com", "momerybox.com",
        "tibibox.com", "freeterabox.com", "terafileshare.com"
    )
    private val imageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif", "heic")
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun isSupportedUrl(rawUrl: String): Boolean {
        val uri = parseUri(rawUrl) ?: return false
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return false
        return supportedHosts.any { host == it || host.endsWith(".$it") } &&
            extractSurl(rawUrl) != null
    }

    fun extractSurl(rawUrl: String): String? {
        val uri = parseUri(rawUrl) ?: return null
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return null
        if (supportedHosts.none { host == it || host.endsWith(".$it") }) return null
        val querySurl = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { part ->
            val key = part.substringBefore('=')
            if (key.equals("surl", true)) {
                runCatching { URLDecoder.decode(part.substringAfter('=', ""), "UTF-8") }.getOrNull()
            } else null
        }
        val value = querySurl?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{3,128}$")) }
            ?: Regex("/s/([A-Za-z0-9_-]{3,128})").find(uri.path.orEmpty())?.groupValues?.get(1)
                ?.let { if (it.startsWith("1") && it.length > 3) it.drop(1) else it }
        return value?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{3,128}$")) }
    }

    fun extractJsToken(html: String): String? {
        val patterns = listOf(
            Regex("""jsToken["']?\s*[:=]\s*["']([0-9A-Fa-f]{16,})["']"""),
            Regex("""jsToken%22%3A%22([0-9A-Fa-f]{16,})%22"""),
            Regex("""fn%28%22([0-9A-Fa-f]{16,})%22%29"""),
            Regex("""fn\("([0-9A-Fa-f]{16,})"\)""")
        )
        return patterns.firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1) }
    }

    fun parseShareInfo(json: String): List<TeraBoxFile> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val entries = findList(root) ?: return emptyList()
        return buildList {
            for (index in 0 until entries.length()) {
                val item = entries.optJSONObject(index) ?: continue
                if (item.optInt("isdir", 0) == 1) continue
                val directUrl = item.optString("dlink").takeIf(::isSafeDirectUrl) ?: continue
                val name = item.optString("server_filename")
                    .ifBlank { item.optString("filename") }
                    .ifBlank { "terabox_file_${index + 1}" }
                val ext = name.substringAfterLast('.', "").lowercase()
                    .takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) } ?: "mp4"
                val size = item.optLong("size", -1L).takeIf { it > 0L }
                val thumbs = item.optJSONObject("thumbs")
                val thumbnail = sequenceOf("url3", "url2", "url1")
                    .mapNotNull { key -> thumbs?.optString(key)?.takeIf(::isSafeDirectUrl) }
                    .firstOrNull()
                add(TeraBoxFile(name, directUrl, size, thumbnail, ext))
            }
        }
    }

    suspend fun resolve(rawUrl: String): Result<List<TeraBoxFile>> = withContext(Dispatchers.IO) {
        runCatching {
            require(isSupportedUrl(rawUrl)) {
                "Link TeraBox tidak valid atau domain belum didukung. Gunakan link berbagi /s/..."
            }
            val surl = extractSurl(rawUrl) ?: error("Kode berbagi TeraBox tidak ditemukan.")
            val pageUrl = sharePageUrl(surl)
            val pageRequest = Request.Builder()
                .url(pageUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Referer", "https://www.terabox.com/")
                .get()
                .build()
            val (pageHtml, cookies) = client.newCall(pageRequest).execute().use { response ->
                if (!response.isSuccessful) error("Halaman berbagi TeraBox gagal dibuka (HTTP ${response.code}).")
                val html = response.body?.string()?.takeIf(String::isNotBlank)
                    ?: error("Halaman berbagi TeraBox kosong.")
                val cookieHeader = response.headers.values("Set-Cookie")
                    .mapNotNull { runCatching { Cookie.parse(response.request.url, it) }.getOrNull() }
                    .joinToString("; ") { "${it.name}=${it.value}" }
                html to cookieHeader
            }
            val token = extractJsToken(pageHtml)
                ?: error("Token berbagi tidak ditemukan. Link mungkin dibatasi, kedaluwarsa, atau perlu kata sandi.")
            fun getApiJson(url: String, label: String): JSONObject {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Referer", pageUrl)
                    .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
                    .get()
                    .build()
                val text = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) error("$label gagal (HTTP ${response.code}).")
                    response.body?.string()?.takeIf(String::isNotBlank)
                        ?: error("Respons $label kosong.")
                }
                return runCatching { JSONObject(text) }.getOrNull()
                    ?: error("Respons $label bukan JSON yang valid.")
            }

            // Metadata dan daftar file adalah dua respons berbeda. Metadata menyediakan
            // sign/timestamp untuk endpoint unduhan; /share/list menyediakan daftar file.
            val metadataJson = runCatching {
                getApiJson(shareMetadataUrl(surl, token), "Metadata berbagi TeraBox")
            }.getOrNull()
            val listJson = getApiJson(shareListUrl(surl, token), "Daftar file TeraBox")
            val listing = if (findList(listJson) != null) listJson else metadataJson
                ?: error("Metadata dan daftar file TeraBox tidak dapat dibaca.")

            val listErrno = listJson.optInt("errno", 0)
            if (listErrno != 0 && findList(listJson) == null) {
                val detail = sequenceOf("errmsg", "show_msg", "message")
                    .mapNotNull { key -> listJson.optString(key).takeIf { it.isNotBlank() && it != "null" } }
                    .firstOrNull()
                error(buildString {
                    append("TeraBox menolak permintaan daftar file (kode $listErrno).")
                    if (detail != null) append(" ").append(detail)
                    if (listErrno == -9) append(" Link ini memerlukan verifikasi kata sandi.")
                    else if (listErrno == 4000023 || listErrno == 450016 || listErrno == 400210) append(" TeraBox meminta verifikasi tambahan.")
                })
            }
            resolveShareFiles(metadataJson ?: JSONObject(), listing, token, pageUrl, cookies)
        }
    }

    private fun resolveShareFiles(
        metadataJson: JSONObject,
        listingJson: JSONObject,
        jsToken: String,
        pageUrl: String,
        cookies: String
    ): List<TeraBoxFile> {
        val entries = findList(listingJson) ?: findList(metadataJson)
            ?: error("Respons TeraBox tidak memuat daftar file. Format respons berubah atau link tidak dapat dibaca.")
        val fileEntries = (0 until entries.length()).mapNotNull { entries.optJSONObject(it) }
            .filter { it.optInt("isdir", 0) != 1 && it.optString("isdir") != "1" }
        if (fileEntries.isEmpty()) {
            val hasFolders = (0 until entries.length()).any { entries.optJSONObject(it)?.let { item ->
                item.optInt("isdir", 0) == 1 || item.optString("isdir") == "1"
            } == true }
            if (hasFolders) error("Tautan ini berisi folder. Penelusuran folder belum didukung.")
            error("Tautan berbagi tidak berisi file yang dapat diunduh.")
        }

        val nestedMetadata = metadataJson.optJSONObject("data")
            ?: metadataJson.optJSONObject("info")
        fun metadataValue(key: String): String =
            metadataJson.optString(key).takeIf { it.isNotBlank() && it != "null" }
                ?: nestedMetadata?.optString(key)?.takeIf { it.isNotBlank() && it != "null" }
                ?: listingJson.optString(key).takeIf { it.isNotBlank() && it != "null" }
                ?: listingJson.optJSONObject("data")?.optString(key)?.takeIf { it.isNotBlank() && it != "null" }
                ?: ""
        val shareId = metadataValue("shareid").takeIf { it.matches(Regex("^\\d+$")) }
        val uk = sequenceOf(metadataValue("uk"), metadataValue("uk_str"))
            .firstOrNull { it.matches(Regex("^\\d+$")) }
        val sign = metadataValue("sign")
        val timestamp = metadataValue("timestamp")
        return fileEntries.mapIndexedNotNull { index, item ->
            val name = item.optString("server_filename")
                .ifBlank { item.optString("filename") }
                .ifBlank { "terabox_file_${index + 1}" }
            val direct = item.optString("dlink").takeIf(::isSafeDirectUrl)
                ?: requestShareDownloadUrl(
                    item = item,
                    shareId = shareId,
                    uk = uk,
                    sign = sign,
                    timestamp = timestamp,
                    jsToken = jsToken,
                    pageUrl = pageUrl,
                    cookies = cookies
                )
            if (direct == null) {
                error("File '$name' terdeteksi, tetapi TeraBox menolak atau tidak mengirim URL unduhan. Link mungkin memerlukan verifikasi tambahan atau TeraBox sedang membatasi unduhan anonim.")
            }
            val ext = name.substringAfterLast('.', "")
                .lowercase().takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) } ?: "bin"
            val size = item.optLong("size", -1L).takeIf { it > 0L }
            val thumbs = item.optJSONObject("thumbs")
            val thumbnail = sequenceOf("url3", "url2", "url1")
                .mapNotNull { key -> thumbs?.optString(key)?.takeIf(::isSafeDirectUrl) }
                .firstOrNull()
            TeraBoxFile(name, direct, size, thumbnail, ext)
        }
    }

    private fun requestShareDownloadUrl(
        item: JSONObject,
        shareId: String?,
        uk: String?,
        sign: String,
        timestamp: String,
        jsToken: String,
        pageUrl: String,
        cookies: String
    ): String? {
        val fsId = item.optString("fs_id").takeIf { it.matches(Regex("^\\d+$")) } ?: return null
        if (shareId == null || uk == null || sign.isBlank() || timestamp.isBlank()) return null

        val endpoint = okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host("www.terabox.com")
            .addPathSegments("share/download")
            .addQueryParameter("app_id", "250528")
            .addQueryParameter("web", "1")
            .addQueryParameter("channel", "dubox")
            .addQueryParameter("clienttype", "0")
            .addQueryParameter("jsToken", jsToken)
            .addQueryParameter("shareid", shareId)
            .addQueryParameter("sign", sign)
            .addQueryParameter("timestamp", timestamp)
            .build()
        val body = FormBody.Builder()
            .add("product", "share")
            .add("nozip", "0")
            .add("fid_list", "[$fsId]")
            .add("uk", uk)
            .add("primaryid", shareId)
            .build()
        val request = Request.Builder()
            .url(endpoint)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", pageUrl)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
            .post(body)
            .build()
        return runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                val json = response.body?.string()?.let { runCatching { JSONObject(it) }.getOrNull() }
                    ?: return@use null
                if (json.optInt("errno", 0) != 0) return@use null
                val payload = json.optJSONObject("data") ?: json
                payload.optString("dlink").takeIf(::isSafeDirectUrl)
            }
        }.getOrNull()
    }

    private fun decodeShareKey(value: String): String =
        value.takeIf { it.isNotBlank() && it != "null" }
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            .orEmpty()

    fun sharePageUrl(surl: String) = "https://www.terabox.com/wap/share/filelist?surl=$surl"

    fun shareMetadataUrl(surl: String, jsToken: String) =
        okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host("www.terabox.com")
            .addPathSegments("api/shorturlinfo")
            .addQueryParameter("app_id", "250528")
            .addQueryParameter("web", "1")
            .addQueryParameter("channel", "dubox")
            .addQueryParameter("clienttype", "0")
            .addQueryParameter("jsToken", jsToken)
            .addQueryParameter("shorturl", surl)
            .addQueryParameter("root", "1")
            .build()
            .toString()

    fun shareListUrl(surl: String, jsToken: String) =
        okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host("www.terabox.com")
            .addPathSegments("share/list")
            .addQueryParameter("app_id", "250528")
            .addQueryParameter("web", "1")
            .addQueryParameter("channel", "dubox")
            .addQueryParameter("clienttype", "0")
            .addQueryParameter("jsToken", jsToken)
            .addQueryParameter("shorturl", surl)
            .addQueryParameter("root", "1")
            .build()
            .toString()

    fun isSafeDirectUrl(rawUrl: String): Boolean {
        val uri = parseUri(rawUrl) ?: return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        return uri.scheme.equals("https", true) && uri.userInfo == null &&
            (uri.port == -1 || uri.port == 443) && host.contains('.') &&
            !host.matches(Regex("^[0-9.]+$")) &&
            supportedHosts.any { host == it || host.endsWith(".$it") }
    }

    fun isImageExtension(extension: String) = extension.lowercase() in imageExtensions

    fun formatSize(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return "Ukuran tidak diketahui"
        val mb = bytes / 1024.0 / 1024.0
        return if (mb >= 1024) String.format("%.2f GB", mb / 1024.0)
        else if (mb >= 1) String.format("%.1f MB", mb)
        else String.format("%.0f KB", bytes / 1024.0)
    }

    private fun findList(root: JSONObject): JSONArray? {
        root.optJSONArray("list")?.let { return it }
        root.optJSONObject("data")?.optJSONArray("list")?.let { return it }
        root.optJSONObject("data")?.optJSONObject("info")?.optJSONArray("list")?.let { return it }
        return null
    }

    private fun parseUri(rawUrl: String): URI? {
        val clean = rawUrl.trim()
        if (clean.isBlank() || clean.length > 2048 || clean.any(Char::isISOControl)) return null
        val candidate = if ("://" in clean) clean else "https://$clean"
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null ||
            (uri.port != -1 && uri.port !in 1..65535)) return null
        return uri
    }

}
