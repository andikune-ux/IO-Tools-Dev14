package dev.andikune.iottools.tools.ucbrowser

import dev.andikune.iottools.tools.common.AppDownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.TimeUnit

data class UcDriveEntry(
    val fid: String,
    val fileName: String,
    val size: Long,
    val isDirectory: Boolean,
    val relativePath: String = "",
    val thumbnailUrl: String? = null
)

data class UcDriveDownloadInfo(
    val url: String,
    val fileName: String,
    val size: Long,
    val md5: String
)

data class UcDriveListing(
    val pwdId: String,
    val entries: List<UcDriveEntry>
)

/**
 * Minimal Kotlin client for public shares on the international UC Drive service.
 * It does not use account cookies, API keys, or an account login.
 */
class UcDriveClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private var shareToken: String? = null
    private var currentPwdId: String? = null
    var lastListingTruncated: Boolean = false
        private set
    var lastScanTruncated: Boolean = false
        private set

    suspend fun openShare(link: String, passcode: String = ""): UcDriveListing {
        val pwdId = parseShareId(link)
            ?: throw IllegalArgumentException("Link harus berasal dari drive.ucweb.com atau uc-share.com.")
        currentPwdId = pwdId
        shareToken = null
        requestShareToken(pwdId, passcode)
        return UcDriveListing(pwdId, listFolder(pwdId, "0"))
    }

    suspend fun listFolder(pwdId: String, folderId: String): List<UcDriveEntry> {
        require(pwdId == currentPwdId) { "Sesi folder tidak cocok. Buka ulang link UC Drive." }
        val result = ArrayList<UcDriveEntry>()
        lastListingTruncated = false
        val pageSize = 100
        for (page in 1..50) {
            val body = JSONObject()
                .put("pwd_id", pwdId)
                .put("page", page)
                .put("size", pageSize)
                .put("url_type", 1)
            if (folderId.isNotBlank() && folderId != "0") body.put("pdir_fid", folderId)
            val response = requestJson(
                "/1/clouddrive/share/sharepage/v2/detail",
                body,
                shareToken
            )
            updateRotatedToken(response)
            val data = response.optJSONObject("data") ?: JSONObject()
            val detail = data.optJSONObject("detail_info") ?: JSONObject()
            val items = detail.optJSONArray("list") ?: JSONArray()
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val fid = item.optString("fid")
                val name = item.optString("file_name").ifBlank { "Tanpa nama" }
                if (fid.isBlank()) continue
                val directory = item.optBoolean("dir", item.optInt("dir", 0) == 1)
                val size = item.optLong("size", item.optString("size").toLongOrNull() ?: 0L)
                val thumbnail = sequenceOf("thumbnail_url", "thumb_url", "cover_url", "thumb")
                    .mapNotNull { key -> item.optString(key).takeIf { value -> value.startsWith("https://") } }
                    .firstOrNull()
                result += UcDriveEntry(fid, name, size, directory, thumbnailUrl = thumbnail)
            }
            if (items.length() < pageSize) break
            if (page == 50 && items.length() >= pageSize) lastListingTruncated = true
        }
        return result
    }

    suspend fun listAllVideos(pwdId: String, startFolderId: String = "0"): List<UcDriveEntry> {
        require(pwdId == currentPwdId) { "Sesi folder tidak cocok. Buka ulang link UC Drive." }
        val videos = ArrayList<UcDriveEntry>()
        val visited = HashSet<String>()
        lastScanTruncated = false

        suspend fun walk(folderId: String, path: String, depth: Int) {
            if (depth > 20) {
                lastScanTruncated = true
                return
            }
            if (!visited.add(folderId)) return
            if (visited.size > 500) {
                lastScanTruncated = true
                return
            }
            val children = listFolder(pwdId, folderId)
            if (lastListingTruncated) lastScanTruncated = true
            for (child in children) {
                val childPath = if (path.isBlank()) child.fileName else path + "/" + child.fileName
                if (child.isDirectory) {
                    walk(child.fid, childPath, depth + 1)
                } else if (isMediaFile(child.fileName)) {
                    videos += child.copy(relativePath = childPath)
                }
            }
        }

        walk(startFolderId, "", 0)
        return videos
    }

    suspend fun getDownloadInfo(pwdId: String, fid: String, passcode: String = ""): UcDriveDownloadInfo {
        require(pwdId == currentPwdId) { "Sesi UC Drive kedaluwarsa. Buka ulang link." }
        if (shareToken.isNullOrBlank()) requestShareToken(pwdId, passcode)
        val body = JSONObject()
            .put("fids", JSONArray().put(fid))
            .put("pwd_id", pwdId)
            .put("stoken", shareToken)
        val response = requestJson(
            "/1/clouddrive/file/download",
            body,
            shareToken
        )
        updateRotatedToken(response)
        val data = response.optJSONArray("data")
        val entry = data?.optJSONObject(0)
            ?: response.optJSONObject("data")?.optJSONArray("list")?.optJSONObject(0)
            ?: throw IllegalStateException("UC Drive tidak memberikan data unduhan untuk file ini.")
        val directUrl = entry.optString("download_url")
        if (directUrl.isBlank() || !AppDownloadManager.isSecureDownloadUrl(directUrl)) {
            throw IllegalStateException("UC Drive tidak memberikan URL HTTPS yang aman.")
        }
        return UcDriveDownloadInfo(
            url = directUrl,
            fileName = entry.optString("file_name").ifBlank { "uc_drive_video.mp4" },
            size = entry.optLong("size", 0L),
            md5 = entry.optString("md5")
        )
    }

    private suspend fun requestShareToken(pwdId: String, passcode: String) {
        val response = requestJson(
            "/1/clouddrive/share/sharepage/token",
            JSONObject().put("pwd_id", pwdId).put("passcode", passcode.trim()),
            null
        )
        val data = response.optJSONObject("data") ?: JSONObject()
        val token = data.optString("stoken")
        if (token.isBlank()) throw IllegalStateException("UC Drive tidak mengirim token tautan publik.")
        shareToken = token
    }

    private suspend fun requestJson(
        path: String,
        payload: JSONObject,
        token: String?
    ): JSONObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(API_HOST + path)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Origin", REFERER)
            .header("Referer", REFERER)
            .header("X-U-Req-Res-Encoding", "no")
            .apply {
                if (!token.isNullOrBlank()) header("x-clouddrive-st", token)
            }
            .build()

        http.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(explainApiError(response.code, raw))
            }
            if (response.header("X-U-Content-Encoding").equals("wg", true)) {
                throw IllegalStateException("UC Drive mengirim respons terenkripsi yang belum dapat dibaca.")
            }
            val json = runCatching { JSONObject(raw) }.getOrElse {
                throw IllegalStateException("Respons UC Drive bukan JSON yang valid.")
            }
            val status = json.optInt("status", 200)
            val code = json.optInt("code", 0)
            if (status != 200 || code != 0) {
                throw IllegalStateException(explainBusinessError(code, json))
            }
            json
        }
    }

    private fun updateRotatedToken(response: JSONObject) {
        val data = response.optJSONObject("data") ?: return
        val rotated = data.optJSONObject("token_info")?.optString("stoken").orEmpty()
        if (rotated.isNotBlank()) shareToken = rotated
    }

    private fun explainApiError(httpCode: Int, raw: String): String {
        val json = runCatching { JSONObject(raw) }.getOrNull()
        val code = json?.optInt("code", 0) ?: 0
        if (code != 0) return explainBusinessError(code, json ?: JSONObject())
        return when (httpCode) {
            401, 403 -> "Akses UC Drive ditolak. Tautan mungkin kedaluwarsa atau membutuhkan kode akses."
            404, 410 -> "Tautan atau file UC Drive tidak ditemukan atau sudah kedaluwarsa."
            429 -> "UC Drive membatasi permintaan. Tunggu sebentar lalu coba lagi."
            in 500..599 -> "Server UC Drive sedang bermasalah (HTTP " + httpCode + ")."
            else -> "UC Drive gagal memproses permintaan (HTTP " + httpCode + ")."
        }
    }

    private fun explainBusinessError(code: Int, json: JSONObject): String {
        val serverMessage = json.optString("message").ifBlank {
            json.optString("msg")
        }
        return when (code) {
            41027, 40003 -> "Tautan UC Drive tidak tersedia atau akses ditolak."
            41020 -> "File atau folder tidak ditemukan."
            40005 -> "UC Drive membatasi frekuensi permintaan. Coba lagi nanti."
            40001 -> "Parameter tautan UC Drive tidak valid."
            else -> serverMessage.ifBlank { "UC Drive menolak permintaan (kode " + code + ")." }
        }
    }

    companion object {
        private const val API_HOST = "https://m-intldrive.ucweb.com"
        private const val REFERER = "https://drive.ucweb.com/"
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun parseShareId(rawLink: String): String? {
            val uri = runCatching { URI(rawLink.trim()) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.scheme?.lowercase() != "https") return null
            if (host != "drive.ucweb.com" && host != "uc-share.com") return null
            if (uri.userInfo != null) return null
            return Regex("^/s/([A-Za-z0-9_-]+)$")
                .matchEntire(uri.path.orEmpty())
                ?.groupValues
                ?.getOrNull(1)
        }

        fun isVideoFile(fileName: String): Boolean {
            val extension = fileName.substringAfterLast('.', "").lowercase()
            return extension in setOf("mp4", "m4v", "mov", "webm", "mkv", "avi", "flv", "wmv", "3gp", "ts", "m2ts")
        }

        fun isImageFile(fileName: String): Boolean {
            val extension = fileName.substringAfterLast('.', "").lowercase()
            return extension in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
        }

        fun isMediaFile(fileName: String): Boolean = isVideoFile(fileName) || isImageFile(fileName)

        fun mimeTypeForFileName(fileName: String): String {
            return when (fileName.substringAfterLast('.', "").lowercase()) {
                "mov" -> "video/quicktime"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "flv" -> "video/x-flv"
                "avi" -> "video/x-msvideo"
                "wmv" -> "video/x-ms-wmv"
                "3gp" -> "video/3gpp"
                "ts", "m2ts" -> "video/mp2t"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "webp" -> "image/webp"
                "gif" -> "image/gif"
                "bmp" -> "image/bmp"
                "heic", "heif" -> "image/heic"
                "avif" -> "image/avif"
                else -> "video/mp4"
            }
        }

        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "Ukuran tidak diketahui"
            val mb = bytes / (1024.0 * 1024.0)
            if (mb >= 1024.0) return String.format("%.2f GB", mb / 1024.0)
            if (mb >= 1.0) return String.format("%.1f MB", mb)
            return String.format("%.0f KB", bytes / 1024.0)
        }
    }
}
