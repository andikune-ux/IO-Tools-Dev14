package dev.andikune.iottools.tools.tiktok

import android.content.Context
import android.widget.Toast
import dev.andikune.iottools.tools.common.MediaStoreSaver
import dev.andikune.iottools.tools.common.DownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class TikTokPhotoPost(
    val id: String,
    val title: String,
    val author: String,
    val username: String,
    val images: List<String>,
    val musicUrl: String? = null
)

object TikTokPhotoDownloader {
    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS).followRedirects(true).build()
    }

    private fun itemFrom(root: JSONObject): JSONObject? {
        val scope = root.optJSONObject("__DEFAULT_SCOPE__")
        val direct = scope?.optJSONObject("webapp")?.optJSONObject("video-detail")
            ?.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
            ?: root.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
            ?: root.optJSONObject("itemStruct")
            ?: root.optJSONObject("item")
            ?: root.optJSONObject("ItemModule")?.let { module ->
                module.keys().asSequence().mapNotNull { module.optJSONObject(it) }.firstOrNull()
            }
        return direct ?: findPhotoItem(root)
    }

    private fun findPhotoItem(value: Any?): JSONObject? {
        when (value) {
            is JSONObject -> {
                val imagePost = value.optJSONObject("imagePost")
                if (imagePost?.optJSONArray("images")?.length().orZero() > 0) return value
                val keys = value.keys()
                while (keys.hasNext()) {
                    val found = findPhotoItem(value.opt(keys.next()))
                    if (found != null) return found
                }
            }
            is org.json.JSONArray -> {
                for (index in 0 until value.length()) {
                    val found = findPhotoItem(value.opt(index))
                    if (found != null) return found
                }
            }
        }
        return null
    }

    private fun Int?.orZero(): Int = this ?: 0

    private fun imageUrls(image: JSONObject): List<String> {
        val result = linkedSetOf<String>()
        val candidates = listOf(
            image.optJSONObject("imageURL")?.optJSONArray("urlList"),
            image.optJSONObject("image_url")?.optJSONArray("url_list"),
            image.optJSONObject("displayImage")?.optJSONArray("urlList"),
            image.optJSONObject("display_image")?.optJSONArray("url_list"),
            image.optJSONArray("urlList"),
            image.optJSONArray("url_list")
        )
        candidates.filterNotNull().forEach { list ->
            for (index in 0 until list.length()) {
                val url = list.optString(index).orEmpty()
                if (TikTokDownloaderService.isAllowedMediaUrl(url)) result += url
            }
        }
        return result.toList()
    }

    suspend fun resolve(rawUrl: String): Result<TikTokPhotoPost> = withContext(Dispatchers.IO) {
        runCatching {
            val url = TikTokDownloaderService.normalizeTikTokUrl(rawUrl)
                ?: throw IllegalArgumentException("Link TikTok tidak valid.")
            val headers = mapOf(
                "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36",
                "Referer" to "https://www.tiktok.com/",
                "Accept" to "text/html,application/json"
            )
            val pageResponse = client.newCall(Request.Builder().url(url).apply {
                headers.forEach { (key, value) -> header(key, value) }
            }.get().build()).execute()
            var page = ""
            var finalUrl = url
            pageResponse.use { response ->
                if (!response.isSuccessful) throw IllegalStateException("TikTok menolak halaman (HTTP ${response.code}).")
                finalUrl = response.request.url.toString()
                page = response.body?.string().orEmpty()
            }
            val scriptBodies = Regex("""(?is)<script[^>]*>(.*?)</script>""")
                .findAll(page)
                .map { it.groupValues.getOrNull(1).orEmpty().trim() }
                .filter { body ->
                    body.startsWith("{") &&
                        (body.contains("imagePost") || body.contains("__DEFAULT_SCOPE__") ||
                            body.contains("SIGI_STATE") || body.contains("ItemModule"))
                }
                .toList()
            var item = scriptBodies.firstNotNullOfOrNull { body ->
                runCatching { itemFrom(JSONObject(body)) }.getOrNull()
            }
            if (item == null) {
                val id = Regex("""/(?:photo|video)/(\d+)""").find(finalUrl)?.groupValues?.getOrNull(1)
                    ?: Regex("""/(?:photo|video)/(\d+)""").find(url)?.groupValues?.getOrNull(1)
                    ?: throw IllegalStateException("ID post foto tidak ditemukan setelah tautan diarahkan.")
                val api = client.newCall(Request.Builder()
                    .url("https://www.tiktok.com/api/item/detail/?itemId=$id")
                    .apply { headers.forEach { (key, value) -> header(key, value) } }
                    .get().build()).execute().use { response ->
                    if (!response.isSuccessful) throw IllegalStateException("API foto gagal (HTTP ${response.code}).")
                    response.body?.string().orEmpty()
                }
                item = itemFrom(JSONObject(api))
            }
            val images = item?.optJSONObject("imagePost")?.optJSONArray("images")
                ?: throw IllegalStateException("TikTok tidak mengembalikan daftar foto untuk post ini.")
            val urls = linkedSetOf<String>()
            for (i in 0 until images.length()) {
                val image = images.optJSONObject(i) ?: continue
                urls.addAll(imageUrls(image))
            }
            if (urls.isEmpty()) throw IllegalStateException("Tidak ditemukan foto dari CDN TikTok.")
            val author = item?.optJSONObject("authorInfo") ?: item?.optJSONObject("author")
            val music = item?.optJSONObject("music")
            val musicCandidates = listOf(
                music?.optString("playUrl"),
                music?.optString("play_url"),
                music?.optJSONArray("playUrlList")?.optString(0),
                music?.optJSONArray("play_url_list")?.optString(0)
            )
            val musicUrl = musicCandidates.firstOrNull {
                !it.isNullOrBlank() && TikTokDownloaderService.isAllowedMediaUrl(it)
            }
            TikTokPhotoPost(
                id = item?.optString("id").orEmpty().ifBlank {
                    Regex("""/(?:photo|video)/(\d+)""").find(finalUrl)?.groupValues?.getOrNull(1)
                        ?: "photo_${System.currentTimeMillis()}"
                },
                title = item?.optString("desc").orEmpty().ifBlank { "TikTok Photo Post" },
                author = author?.optString("nickname").orEmpty().ifBlank { "TikTok Creator" },
                username = author?.optString("uniqueId").orEmpty().ifBlank {
                    author?.optString("unique_id").orEmpty()
                }.ifBlank { "creator" },
                images = urls.toList(),
                musicUrl = musicUrl
            )
        }
    }

    fun downloadOne(context: Context, post: TikTokPhotoPost, index: Int) {
        val url = post.images.getOrNull(index) ?: return
        if (!startBackgroundDownload(context, "TikTok: Foto ${index + 1}")) return
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val result = runCatching { saveImage(context, url, "TikTok_${post.id}_${index + 1}") }
                withContext(Dispatchers.Main) {
                    Toast.makeText(context,
                        if (result.isSuccess) "Foto ${index + 1} tersimpan di Galeri."
                        else "Gagal mengunduh foto: ${result.exceptionOrNull()?.message}",
                        Toast.LENGTH_LONG).show()
                }
            } finally {
                DownloadService.finish(context)
            }
        }
    }

    fun downloadAll(context: Context, post: TikTokPhotoPost) {
        if (!startBackgroundDownload(context, "TikTok: Mengunduh ${post.images.size} foto")) return
        CoroutineScope(Dispatchers.IO).launch {
            try {
                var saved = 0
                val failures = mutableListOf<Int>()
                post.images.forEachIndexed { index, url ->
                    DownloadService.update(
                        context,
                        "TikTok: Mengunduh foto",
                        "Foto ${index + 1} dari ${post.images.size}",
                        ((index * 100) / post.images.size.coerceAtLeast(1))
                    )
                    if (runCatching { saveImage(context, url, "TikTok_${post.id}_${index + 1}") }.isSuccess) {
                        saved++
                    } else {
                        failures += index + 1
                    }
                }
                withContext(Dispatchers.Main) {
                    val detail = if (failures.isEmpty()) "" else " (gagal: ${failures.joinToString()})"
                    Toast.makeText(context, "$saved dari ${post.images.size} foto berhasil disimpan ke Galeri.$detail", Toast.LENGTH_LONG).show()
                }
            } finally {
                DownloadService.finish(context)
            }
        }
    }

    fun createSlideshowVideo(context: Context, post: TikTokPhotoPost) {
        if (!startBackgroundDownload(context, "TikTok: Membuat slideshow")) return
        CoroutineScope(Dispatchers.IO).launch {
            try {
            val workDir = File(context.cacheDir, "tiktok-slideshow-${post.id}").apply {
                deleteRecursively()
                mkdirs()
            }
            val result = runCatching {
                check(workDir.isDirectory) { "Folder sementara tidak dapat dibuat." }
                val imageFiles = mutableListOf<File>()
                post.images.forEachIndexed { index, url ->
                    DownloadService.update(context, "TikTok: Menyiapkan slideshow", "Mengunduh foto ${index + 1} dari ${post.images.size}", ((index * 70) / post.images.size.coerceAtLeast(1)))
                    check(TikTokDownloaderService.isAllowedMediaUrl(url)) { "URL foto tidak valid." }
                    val file = File(workDir, "slide_${index.toString().padStart(3, '0')}.img")
                    client.newCall(Request.Builder().url(url).header(
                        "User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
                    ).get().build()).execute().use { response ->
                        check(response.isSuccessful) { "Foto ${index + 1} gagal diunduh (HTTP ${response.code})." }
                        val body = response.body ?: error("Data foto kosong.")
                        file.outputStream().use { output -> body.byteStream().use { it.copyTo(output) } }
                    }
                    check(file.length() > 0L) { "Foto ${index + 1} kosong." }
                    imageFiles += file
                }
                val musicFile = post.musicUrl?.let { url ->
                    if (!TikTokDownloaderService.isAllowedMediaUrl(url)) null else {
                        val file = File(workDir, "original_music.bin")
                        runCatching {
                            client.newCall(Request.Builder().url(url).header(
                                "User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
                            ).get().build()).execute().use { response ->
                                check(response.isSuccessful) { "Audio asli gagal diunduh (HTTP ${response.code})." }
                                val body = response.body ?: error("Data audio kosong.")
                                file.outputStream().use { output -> body.byteStream().use { it.copyTo(output) } }
                            }
                            file.takeIf { it.length() > 0L }
                        }.getOrNull()
                    }
                }
                DownloadService.update(context, "TikTok: Membuat slideshow", "Menggabungkan foto dan audio", 80)
                val output = File(workDir, "TikTok_${post.id}_slideshow.mp4")
                val audioIncluded = TikTokSlideshowEncoder.encode(imageFiles, output, musicFile)
                check(output.exists() && output.length() > 0L) { "Encoder tidak menghasilkan MP4." }
                audioIncluded
                val pending = MediaStoreSaver.beginVideoOutput(context, "TikTok_${post.id}_slideshow.mp4", "video/mp4", "IO Tools/TikTok")
                    ?: error("Tidak dapat membuat file MP4 di Galeri.")
                try {
                    output.inputStream().use { it.copyTo(pending.output, 64 * 1024) }
                    pending.commit()
                } catch (error: Exception) {
                    pending.abort()
                    throw error
                }
                musicFile != null
            }
            workDir.deleteRecursively()
            withContext(Dispatchers.Main) {
                val message = when {
                    result.isFailure -> "Gagal membuat slideshow: ${result.exceptionOrNull()?.message}"
                    result.getOrNull() == true -> "Slideshow MP4 dengan audio asli berhasil disimpan ke Galeri."
                    else -> "Slideshow MP4 tersimpan tanpa audio. Audio sumber tidak tersedia atau formatnya belum didukung."
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
            } finally {
                DownloadService.finish(context)
            }
        }
    }

    private fun startBackgroundDownload(context: Context, title: String): Boolean = try {
        DownloadService.start(context, title)
        true
    } catch (error: Exception) {
        Toast.makeText(context, "Layanan unduhan latar belakang gagal dimulai: ${error.message}", Toast.LENGTH_LONG).show()
        false
    }

    private fun saveImage(context: Context, url: String, baseName: String) {
        require(TikTokDownloaderService.isAllowedMediaUrl(url)) { "Domain foto tidak diizinkan." }
        client.newCall(Request.Builder().url(url).header(
            "User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
        ).get().build()).execute().use { response ->
            check(response.isSuccessful) { "CDN foto mengembalikan HTTP ${response.code}." }
            val body = response.body ?: error("Data foto kosong.")
            val mime = body.contentType()?.toString()?.substringBefore(';')?.lowercase()
                ?.takeIf { it in setOf("image/jpeg", "image/png", "image/webp") } ?: "image/jpeg"
            val ext = when (mime) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
            val pending = MediaStoreSaver.beginImageOutput(context, "$baseName.$ext", mime, "IO Tools/TikTok")
                ?: error("Tidak bisa membuat file gambar di Galeri.")
            try {
                val bytes = body.byteStream().use { it.copyTo(pending.output, 64 * 1024) }
                check(bytes > 0L) { "File foto kosong." }
                pending.commit()
            } catch (error: Exception) {
                pending.abort()
                throw error
            }
        }
    }
}
