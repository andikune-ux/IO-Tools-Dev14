package dev.andikune.iottools.tools.terabox

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
            // Redirect diikuti manual agar cookie dari setiap respons redirect
            // dapat diteruskan, sama seperti implementasi resolver AnyDown.
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }

    private data class PageResponse(
        val body: String,
        val finalUrl: String,
        val cookies: String
    )

    private fun fetchTextWithCookies(
        startUrl: String,
        referer: String? = null,
        accept: String = "*/*",
        initialCookies: String = ""
    ): PageResponse {
        var currentUrl = startUrl
        val cookieValues = linkedMapOf<String, String>()
        initialCookies.split(';').map(String::trim).filter { it.contains('=') }.forEach { pair ->
            cookieValues[pair.substringBefore('=').trim()] = pair
        }

        repeat(6) {
            val requestBuilder = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", accept)
                .header("Accept-Language", "en-US,en;q=0.9")
                .get()
            if (referer != null) requestBuilder.header("Referer", referer)
            if (cookieValues.isNotEmpty()) {
                requestBuilder.header("Cookie", cookieValues.values.joinToString("; "))
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
                response.headers("Set-Cookie").forEach { setCookie ->
                    val pair = setCookie.substringBefore(';').trim()
                    val name = pair.substringBefore('=', "")
                    if (name.isNotBlank() && '=' in pair) cookieValues[name] = pair
                }

                if (response.code in 300..399) {
                    val location = response.header("Location")
                        ?: error("Pengalihan TeraBox tidak memiliki alamat tujuan.")
                    val nextUrl = response.request.url.resolve(location)?.toString()
                        ?: error("Alamat pengalihan TeraBox tidak valid.")
                    currentUrl = nextUrl
                    return@repeat
                }
                if (!response.isSuccessful) {
                    error("Permintaan TeraBox gagal (HTTP ${response.code}).")
                }
                val body = response.body?.string()?.takeIf(String::isNotBlank)
                    ?: error("Respons TeraBox kosong.")
                return PageResponse(
                    body = body,
                    finalUrl = currentUrl,
                    cookies = cookieValues.values.joinToString("; ")
                )
            }
        }
        error("Terlalu banyak pengalihan saat membuka TeraBox.")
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
            val pageResponse = fetchTextWithCookies(
                pageUrl,
                referer = "https://www.terabox.com/",
                accept = "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
            )
            val pageHtml = pageResponse.body
            val token = extractJsToken(pageHtml)
                ?: error("Token berbagi tidak ditemukan. Link mungkin dibatasi, kedaluwarsa, atau perlu kata sandi.")
            // AnyDown meneruskan cookie halaman berbagi secara eksplisit ke API,
            // termasuk cookie yang diterima selama pengalihan lintas-domain.
            val infoText = fetchShareInfoWithFallback(
                surl = surl,
                jsToken = token,
                referer = pageResponse.finalUrl,
                cookies = pageResponse.cookies
            )
            val infoJson = runCatching { JSONObject(infoText) }.getOrNull()
                ?: error("Respons informasi tautan TeraBox bukan JSON yang valid.")
            val errno = infoJson.optInt("errno", 0)
            if (errno != 0) {
                val detail = sequenceOf("errmsg", "show_msg", "message")
                    .mapNotNull { key -> infoJson.optString(key).takeIf { it.isNotBlank() && it != "null" } }
                    .firstOrNull()
                error(buildString {
                    append("TeraBox menolak permintaan informasi tautan (kode ${errno}).")
                    if (detail != null) append(" ").append(detail)
                    when (errno) {
                        -9 -> append(" Tautan ini mungkin memerlukan kata sandi.")
                        4000023, 450016, 400210 -> append(" TeraBox meminta verifikasi tambahan.")
                    }
                })
            }
            val files = parseShareInfo(infoText).ifEmpty {
                resolveShareDownloadFallback(
                    infoJson = infoJson,
                    jsToken = token,
                    referer = pageResponse.finalUrl,
                    cookies = pageResponse.cookies
                )
            }
            if (files.isEmpty()) {
                error("File terdeteksi, tetapi TeraBox tidak memberikan dlink melalui daftar berbagi maupun endpoint unduhan.")
            }
            files
        }
    }


    /**
     * Fallback untuk respons share/list yang berisi metadata file tetapi
     * tidak menyertakan dlink. Endpoint share/download meminta dlink
     * menggunakan identitas file dan metadata berbagi dari respons awal.
     */
    private fun resolveShareDownloadFallback(
        infoJson: JSONObject,
        jsToken: String,
        referer: String,
        cookies: String
    ): List<TeraBoxFile> {
        val entries = findList(infoJson) ?: return emptyList()
        val shareId = infoJson.optString("shareid").takeIf { it.isNotBlank() && it != "null" }
            ?: error("Metadata TeraBox tidak menyertakan shareid.")
        val uk = infoJson.optString("uk").takeIf { it.isNotBlank() && it != "null" }
            ?: error("Metadata TeraBox tidak menyertakan identitas pemilik (uk).")
        val sign = infoJson.optString("sign").takeIf { it.isNotBlank() && it != "null" }
            ?: error("Metadata TeraBox tidak menyertakan tanda tangan berbagi (sign).")
        val timestamp = infoJson.optString("timestamp").takeIf { it.isNotBlank() && it != "null" }
            ?: error("Metadata TeraBox tidak menyertakan timestamp berbagi.")

        val failures = mutableListOf<String>()
        return buildList {
            for (index in 0 until entries.length()) {
                val item = entries.optJSONObject(index) ?: continue
                if (item.optInt("isdir", 0) == 1) continue
                val fid = item.optString("fs_id").ifBlank { item.optString("fid_id") }
                if (fid.isBlank() || fid == "null") {
                    failures += "File ${index + 1}: fs_id tidak tersedia"
                    continue
                }
                val bodyResult = runCatching {
                    val endpoint = okhttp3.HttpUrl.Builder()
                        .scheme("https").host("www.terabox.com").addPathSegments("share/download")
                        .addQueryParameter("app_id", "250528")
                        .addQueryParameter("web", "1")
                        .addQueryParameter("channel", "dubox")
                        .addQueryParameter("clienttype", "0")
                        .addQueryParameter("jsToken", jsToken)
                        .addQueryParameter("shareid", shareId)
                        .addQueryParameter("sign", sign)
                        .addQueryParameter("timestamp", timestamp)
                        .build()
                    val form = FormBody.Builder()
                        .add("product", "share").add("nozip", "0")
                        .add("fid_list", "[$fid]").add("uk", uk).add("primaryid", shareId).build()
                    val request = Request.Builder().url(endpoint)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "application/json, text/plain, */*")
                        .header("Referer", referer)
                        .header("Origin", "https://www.terabox.com")
                        .header("X-Requested-With", "XMLHttpRequest")
                        .apply { if (cookies.isNotBlank()) header("Cookie", cookies) }
                        .post(form).build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) error("HTTP ${response.code}")
                        response.body?.string()?.takeIf(String::isNotBlank) ?: error("respons unduhan kosong")
                    }
                }
                if (bodyResult.isFailure) {
                    val cause = bodyResult.exceptionOrNull()
                    failures += "File ${index + 1}: ${cause?.message ?: cause?.javaClass?.simpleName}"
                    continue
                }
                val body = bodyResult.getOrThrow()
                val downloadJson = runCatching { JSONObject(body) }.getOrNull()
                if (downloadJson == null) { failures += "File ${index + 1}: respons unduhan bukan JSON"; continue }
                val errno = downloadJson.optInt("errno", 0)
                val dlink = downloadJson.optString("dlink").takeIf(::isSafeDirectUrl)
                    ?: downloadJson.optJSONArray("dlink")?.optString(0)?.takeIf(::isSafeDirectUrl)
                if (errno != 0 || dlink == null) {
                    val detail = sequenceOf("errmsg", "show_msg", "message")
                        .mapNotNull { key -> downloadJson.optString(key).takeIf { it.isNotBlank() && it != "null" } }
                        .firstOrNull()
                    failures += "File ${index + 1}: errno=$errno" + (detail?.let { ", $it" } ?: ", dlink tidak tersedia")
                    continue
                }
                val name = item.optString("server_filename").ifBlank { item.optString("filename") }
                    .ifBlank { "terabox_file_${index + 1}" }
                val extension = name.substringAfterLast('.', "").lowercase()
                    .takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) } ?: "mp4"
                val size = item.optLong("size", -1L).takeIf { it > 0L }
                val thumbs = item.optJSONObject("thumbs")
                val thumbnail = sequenceOf("url3", "url2", "url1")
                    .mapNotNull { key -> thumbs?.optString(key)?.takeIf(::isSafeDirectUrl) }.firstOrNull()
                add(TeraBoxFile(name, dlink, size, thumbnail, extension))
            }
        }.also { files ->
            if (files.isEmpty() && failures.isNotEmpty()) error("Fallback share/download gagal: ${failures.joinToString(" | ")}")
        }
    }
    /**
     * Try the AnyDown-compatible shorturlinfo endpoint first, then the
     * public-share list endpoint used by other open-source resolvers.
     * Both requests reuse cookies from the share page and its final URL.
     */
    private fun fetchShareInfoWithFallback(
        surl: String,
        jsToken: String,
        referer: String,
        cookies: String
    ): String {
        val attempts = listOf(
            shareInfoUrl(surl, jsToken),
            shareListUrl(surl, jsToken, "www.terabox.com"),
            shareListUrl(surl, jsToken, "www.1024tera.com")
        )
        val failures = mutableListOf<String>()
        attempts.forEachIndexed { index, endpoint ->
            val body = runCatching {
                fetchTextWithCookies(
                    endpoint,
                    referer = referer,
                    accept = "application/json, text/plain, */*",
                    initialCookies = cookies
                ).body
            }.getOrElse {
                failures += "endpoint ${index + 1}: ${it.message ?: it.javaClass.simpleName}"
                return@forEachIndexed
            }
            val json = runCatching { JSONObject(body) }.getOrNull()
            if (json == null) {
                failures += "endpoint ${index + 1}: respons bukan JSON"
                return@forEachIndexed
            }
            val errno = json.optInt("errno", 0)
            if (errno == 0 && findList(json) != null) return body
            val detail = sequenceOf("errmsg", "show_msg", "message")
                .mapNotNull { key -> json.optString(key).takeIf { it.isNotBlank() && it != "null" } }
                .firstOrNull()
            failures += "endpoint ${index + 1}: errno=$errno" +
                (detail?.let { ", $it" } ?: "")
        }
        error("Semua endpoint metadata TeraBox gagal. ${failures.joinToString(" | ")}")
    }

    fun sharePageUrl(surl: String) = "https://www.terabox.com/wap/share/filelist?surl=$surl"

    fun shareListUrl(surl: String, jsToken: String, host: String = "www.terabox.com") =
        okhttp3.HttpUrl.Builder()
            .scheme("https")
            .host(host)
            .addPathSegments("share/list")
            .addQueryParameter("app_id", "250528")
            .addQueryParameter("jsToken", jsToken)
            .addQueryParameter("shorturl", surl)
            .addQueryParameter("root", "1")
            .build()
            .toString()

    fun shareInfoUrl(surl: String, jsToken: String) =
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
