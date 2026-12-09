package dev.andikune.iottools.tools.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import dev.andikune.iottools.tools.common.DownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit

enum class DownloadStatus {
    IDLE,
    CONNECTING,
    DOWNLOADING,
    COMPLETED,
    ERROR
}

data class AppDownloadState(
    val isDownloading: Boolean = false,
    val url: String = "",
    val fileName: String = "",
    val title: String = "",
    val progress: Float = 0f,
    val progressPercent: Int = 0,
    val speedFormatted: String = "0 KB/s",
    val bytesDownloadedFormatted: String = "0 B",
    val totalBytesFormatted: String = "-",
    val status: DownloadStatus = DownloadStatus.IDLE,
    val statusMessage: String = "",
    val downloadedFile: File? = null,
    val downloadedUri: Uri? = null,
    val downloadedName: String = "",
    val indeterminate: Boolean = false,
    val errorMessage: String? = null
)

/**
 * In-app streaming downloader. Files are written through MediaStore on
 * Android 10+ (scoped storage) or the public Downloads folder on Android 7-9.
 */
object AppDownloadManager {

    private val _downloadState = MutableStateFlow(AppDownloadState())
    val downloadState = _downloadState.asStateFlow()

    private var activeJob: Job? = null
    @Volatile private var activeCall: Call? = null
    private val downloadSequence = AtomicLong(0L)
    private val downloadLock = Any()
    @Volatile private var activeDownloadId = 0L

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val resolved = InetAddress.getAllByName(hostname).filter(VideoDownloadHelper::isPublicAddress)
                    if (resolved.isEmpty()) throw UnknownHostException("Hostname tidak mengarah ke IP publik.")
                    return resolved
                }
            })
            .build()
    }

    /**
     * Maps each downloader's title to its own public media directory.
     * MediaStoreSaver places this under Download/IO Tools on Android 10+.
     */
    internal fun outputDirectoryForTitle(title: String): String {
        val normalized = title.substringBefore(" ·").trim().lowercase()
        val folder = when {
            normalized.contains("tiktok") -> "TikTok"
            normalized.contains("whatsapp") || normalized.contains("swhatsapp") -> "SWhatsApp"
            normalized.contains("youtube") -> "YouTube"
            normalized.contains("instagram") -> "Instagram"
            normalized.contains("terabox") -> "TeraBox"
            normalized.contains("uc drive") || normalized.contains("uc browser") -> "UC Browser"
            normalized.contains("facebook") -> "Facebook"
            normalized.contains("twitter") || normalized.contains("x downloader") -> "X"
            normalized.contains("telegram") -> "Telegram"
            normalized.contains("pembaruan") || normalized.contains("update") -> "Pembaruan Aplikasi"
            else -> normalized.take(48).ifBlank { "Lainnya" }
        }
        return "IO Tools/$folder"
    }

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    internal fun isSecureDownloadUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return false
        if (uri.scheme?.lowercase() != "https" || uri.userInfo != null) return false
        if (uri.port != -1 && uri.port !in 1..65535) return false
        if (host.length > 253 || host.split('.').any { label ->
                label.isBlank() || label.length > 63 ||
                    !label.matches(Regex("^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$"))
            }
        ) return false
        return host != "localhost" &&
            !host.endsWith(".local") &&
            !host.endsWith(".internal") &&
            !host.endsWith(".lan") &&
            !host.endsWith(".home.arpa") &&
            host.contains('.') &&
            !host.matches(Regex("^[0-9.]+$")) &&
            !host.contains(':')
    }

    internal fun isCompatibleContentType(
        expectedMime: String,
        actualMime: String,
        acceptedContentTypes: Set<String> = emptySet()
    ): Boolean {
        val expected = expectedMime.substringBefore(';').trim().lowercase()
        val actual = actualMime.substringBefore(';').trim().lowercase()
        val accepted = acceptedContentTypes.map { it.substringBefore(';').trim().lowercase() }.toSet()
        if (actual.isBlank() || actual == "application/octet-stream" || actual == "binary/octet-stream") return true
        if (expected.isBlank() || expected == "application/octet-stream") return true
        return actual == expected || actual in accepted
    }

    internal fun isHtmlPayload(contentType: String, prefix: ByteArray): Boolean {
        val mime = contentType.substringBefore(';').trim().lowercase()
        if (mime == "text/html" || mime == "application/xhtml+xml") return true
        val text = String(prefix, Charsets.ISO_8859_1).trimStart().lowercase()
        return text.startsWith("<!doctype html") || text.startsWith("<html") ||
            text.startsWith("<head") || text.startsWith("<body") ||
            (text.contains("<html") && (text.contains("<script") || text.contains("<title")))
    }

    /**
     * Checks a resolver candidate before exposing it as a downloadable file.
     * Only a small byte range is read; servers that ignore Range are closed
     * after the signature prefix, so the full media is never downloaded here.
     */
    suspend fun validateDirectFile(
        directUrl: String,
        mimeType: String,
        customHeaders: Map<String, String> = emptyMap()
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            require(isSecureDownloadUrl(directUrl)) { "URL unduhan tidak aman atau tidak valid." }
            val expectedMime = resolveExpectedMime("candidate", mimeType)
            val request = Request.Builder()
                .url(directUrl)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "*/*")
                .header("Range", "bytes=0-511")
                .apply {
                    customHeaders.forEach { (key, value) ->
                        if (key.isNotBlank() && value.isNotBlank()) header(key, value)
                    }
                }
                .build()

            executeWithSecureRedirects(
                initialRequest = request,
                shouldContinue = { true },
                onCallCreated = {}
            ).use { response ->
                if (!response.isSuccessful) {
                    error("Pemeriksaan URL gagal: server mengembalikan HTTP ${response.code}.")
                }
                val body = response.body ?: error("Server tidak mengirim isi file.")
                val contentType = response.header("Content-Type").orEmpty()
                if (isHtmlPayload(contentType, ByteArray(0))) {
                    error("URL resolver mengembalikan halaman HTML/verifikasi, bukan file media.")
                }
                val actualMime = contentType.substringBefore(';').trim().lowercase()
                if (actualMime == "application/json" || actualMime == "text/plain") {
                    error("URL resolver mengembalikan respons teks/JSON, bukan file media.")
                }
                if (!isCompatibleContentType(expectedMime, actualMime)) {
                    error("Tipe respons server (${actualMime.ifBlank { "tidak diketahui" }}) tidak cocok dengan $expectedMime.")
                }

                val prefix = ByteArray(512)
                var count = 0
                body.byteStream().use { input ->
                    while (count < prefix.size) {
                        val read = input.read(prefix, count, prefix.size - count)
                        if (read <= 0) break
                        count += read
                    }
                }
                val sample = prefix.copyOf(count)
                if (count == 0) error("Server mengembalikan file kosong.")
                if (isHtmlPayload(contentType, sample)) {
                    error("URL resolver mengembalikan halaman HTML, bukan file media.")
                }
                if (!matchesFileSignature(expectedMime, sample)) {
                    error("Isi URL tidak memiliki signature file yang sesuai dengan $expectedMime.")
                }
            }
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }
    }

    internal fun matchesFileSignature(mimeType: String, header: ByteArray): Boolean {
        if (header.isEmpty()) return false
        fun startsWith(vararg bytes: Int): Boolean =
            header.size >= bytes.size && bytes.indices.all { (header[it].toInt() and 0xff) == bytes[it] }
        fun asciiAt(offset: Int, value: String): Boolean =
            header.size >= offset + value.length &&
                value.indices.all { header[offset + it].toInt().toChar() == value[it] }

        return when (mimeType.substringBefore(';').lowercase()) {
            "video/mp4", "video/quicktime", "video/x-m4v", "audio/mp4" ->
                asciiAt(4, "ftyp") || asciiAt(4, "styp")
            "video/webm", "video/x-matroska" -> startsWith(0x1A, 0x45, 0xDF, 0xA3)
            "video/x-flv" -> asciiAt(0, "FLV")
            "audio/mpeg" -> asciiAt(0, "ID3") ||
                (header.size >= 2 && (header[0].toInt() and 0xff) == 0xff &&
                    ((header[1].toInt() and 0xe0) == 0xe0))
            "audio/ogg" -> asciiAt(0, "OggS")
            "audio/wav", "audio/wave" -> asciiAt(0, "RIFF") && asciiAt(8, "WAVE")
            "audio/aac" -> startsWith(0xff, 0xf1) || startsWith(0xff, 0xf9)
            "image/jpeg" -> startsWith(0xff, 0xd8, 0xff)
            "image/png" -> startsWith(0x89, 0x50, 0x4e, 0x47)
            "image/webp" -> asciiAt(0, "RIFF") && asciiAt(8, "WEBP")
            "image/gif" -> asciiAt(0, "GIF87a") || asciiAt(0, "GIF89a")
            "application/pdf" -> asciiAt(0, "%PDF-")
            "application/zip", "application/x-zip-compressed" ->
                startsWith(0x50, 0x4b, 0x03, 0x04) || startsWith(0x50, 0x4b, 0x05, 0x06) ||
                    startsWith(0x50, 0x4b, 0x07, 0x08)
            else -> true
        }
    }

    private fun executeWithSecureRedirects(
        initialRequest: Request,
        shouldContinue: () -> Boolean,
        onCallCreated: (Call) -> Unit
    ): okhttp3.Response {
        var request = initialRequest
        val redirectCodes = setOf(300, 301, 302, 303, 307, 308)

        for (redirectCount in 0..5) {
            if (!shouldContinue()) throw CancellationException("Unduhan dibatalkan.")
            val call = client.newCall(request)
            onCallCreated(call)
            val response = call.execute()

            if (response.code !in redirectCodes) return response

            val location = response.header("Location")
            val nextUrl = location?.let { response.request.url.resolve(it) }
            if (nextUrl == null || !isSecureDownloadUrl(nextUrl.toString())) {
                response.close()
                throw IllegalStateException("Redirect mengarah ke URL yang tidak aman atau tidak valid.")
            }
            if (redirectCount == 5) {
                response.close()
                throw IllegalStateException("Terlalu banyak redirect saat mengunduh file.")
            }

            val previousUrl = response.request.url
            val changedOrigin = previousUrl.scheme != nextUrl.scheme ||
                previousUrl.host != nextUrl.host ||
                previousUrl.port != nextUrl.port
            response.close()

            request = request.newBuilder()
                .url(nextUrl)
                .apply {
                    if (changedOrigin) {
                        request.headers.names()
                            .filterNot { it.equals("User-Agent", true) || it.equals("Accept", true) }
                            .forEach(::removeHeader)
                    }
                }
                .build()
        }

        throw IllegalStateException("Gagal mengikuti redirect unduhan.")
    }

    fun beginBlobCapture(context: Context, fileName: String, mimeType: String, totalBytes: Long) {
        cancelDownload()
        val title = "TeraBox · $fileName"
        _downloadState.value = AppDownloadState(
            isDownloading = true, url = "blob:", fileName = fileName, title = title,
            progress = 0f, progressPercent = 0, speedFormatted = "Menerima dari FastDL...",
            bytesDownloadedFormatted = "0 B",
            totalBytesFormatted = if (totalBytes > 0L) formatBytes(totalBytes) else "Ukuran tidak diketahui",
            status = DownloadStatus.DOWNLOADING, statusMessage = "Mengunduh data dari FastDL...",
            indeterminate = totalBytes <= 0L
        )
        runCatching { DownloadService.start(context, title) }.onFailure { failure ->
            _downloadState.value = _downloadState.value.copy(
                isDownloading = false, status = DownloadStatus.ERROR, indeterminate = false,
                statusMessage = "Layanan unduhan gagal dimulai.",
                errorMessage = failure.message ?: "Tidak dapat menjalankan layanan unduhan."
            )
        }
    }

    fun updateBlobCaptureProgress(context: Context, fileName: String, downloaded: Long, totalBytes: Long) {
        val current = _downloadState.value
        if (current.status != DownloadStatus.DOWNLOADING || current.fileName != fileName) return
        val knownSize = totalBytes > 0L
        val percent = if (knownSize) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
        val next = current.copy(
            progress = if (knownSize) (downloaded.toFloat() / totalBytes).coerceIn(0f, 1f) else 0f,
            progressPercent = percent,
            bytesDownloadedFormatted = formatBytes(downloaded),
            totalBytesFormatted = if (knownSize) formatBytes(totalBytes) else "Ukuran tidak diketahui",
            indeterminate = !knownSize,
            statusMessage = if (knownSize) "Mengunduh dari FastDL... $percent%" else "Mengunduh dari FastDL... ${formatBytes(downloaded)}"
        )
        _downloadState.value = next
        DownloadService.update(context, next.title, next.statusMessage, if (next.indeterminate) null else percent)
    }

    fun failBlobCapture(context: Context, fileName: String, message: String) {
        val current = _downloadState.value
        if (current.fileName != fileName || current.status != DownloadStatus.DOWNLOADING) return
        _downloadState.value = current.copy(
            isDownloading = false,
            status = DownloadStatus.ERROR,
            indeterminate = false,
            statusMessage = "Gagal menerima file dari FastDL.",
            errorMessage = message.take(500).ifBlank { "Transfer Blob dari FastDL gagal." }
        )
        DownloadService.finish(context)
    }

    fun startDownload(
        context: Context,
        directUrl: String,
        suggestedFileName: String,
        title: String,
        mimeType: String = "video/mp4",
        customHeaders: Map<String, String> = emptyMap(),
        acceptedContentTypes: Set<String> = emptySet(),
        onSuccess: (Uri) -> Unit = {},
        outputDirectory: String? = null
    ) {
        if (_downloadState.value.isDownloading) {
            Toast.makeText(
                context,
                "Unduhan lain masih berjalan. Tunggu hingga selesai sebelum memulai unduhan baru.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        cancelDownload()
        val downloadId = synchronized(downloadLock) {
            downloadSequence.incrementAndGet().also { activeDownloadId = it }
        }

        val safeName = ensureExtension(
            MediaStoreSaver.sanitizeFileName(suggestedFileName, "media_${System.currentTimeMillis()}.mp4"),
            mimeType
        )
        val expectedMime = resolveExpectedMime(safeName, mimeType)

        if (!isSecureDownloadUrl(directUrl)) {
            _downloadState.value = AppDownloadState(
                url = directUrl,
                fileName = safeName,
                title = title,
                status = DownloadStatus.ERROR,
                statusMessage = "URL unduhan tidak aman atau tidak valid.",
                errorMessage = "Unduhan hanya menerima URL HTTPS publik tanpa kredensial atau alamat lokal."
            )
            return
        }

        _downloadState.value = AppDownloadState(
            isDownloading = true,
            url = directUrl,
            fileName = safeName,
            title = title,
            progress = 0f,
            progressPercent = 0,
            speedFormatted = "Menghubungkan...",
            bytesDownloadedFormatted = "0 B",
            totalBytesFormatted = "Menghitung ukuran...",
            status = DownloadStatus.CONNECTING,
            statusMessage = "Menghubungkan ke server...",
            indeterminate = true,
            errorMessage = null
        )

        try {
            DownloadService.start(context, title)
        } catch (error: Exception) {
            _downloadState.value = _downloadState.value.copy(
                isDownloading = false,
                status = DownloadStatus.ERROR,
                indeterminate = false,
                statusMessage = "Layanan unduhan gagal dimulai.",
                errorMessage = error.message ?: "Tidak dapat menjalankan layanan unduhan latar belakang."
            )
            return
        }

        val job = CoroutineScope(Dispatchers.IO).launch {
            var pending: MediaStoreSaver.PendingOutput? = null
            var currentCall: Call? = null

            fun publish(transform: (AppDownloadState) -> AppDownloadState) {
                if (activeDownloadId == downloadId) {
                    val next = transform(_downloadState.value)
                    _downloadState.value = next
                    DownloadService.update(
                        context,
                        next.title,
                        next.statusMessage.ifBlank { "Unduhan berjalan di latar belakang" },
                        if (next.indeterminate) null else next.progressPercent
                    )
                }
            }

            try {
                if (activeDownloadId != downloadId || !isActive) return@launch

                val reqBuilder = Request.Builder()
                    .url(directUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "*/*")
                customHeaders.forEach { (key, value) ->
                    if (key.isNotBlank() && value.isNotBlank()) reqBuilder.header(key, value)
                }

                executeWithSecureRedirects(
                    initialRequest = reqBuilder.build(),
                    shouldContinue = { activeDownloadId == downloadId && isActive },
                    onCallCreated = { call ->
                        currentCall = call
                        val registered = synchronized(downloadLock) {
                            if (activeDownloadId == downloadId && isActive) {
                                activeCall = call
                                true
                            } else {
                                false
                            }
                        }
                        if (!registered) call.cancel()
                    }
                ).use { response ->
                    if (activeDownloadId != downloadId || !isActive) {
                        throw CancellationException("Unduhan dibatalkan.")
                    }
                    if (!isSecureDownloadUrl(response.request.url.toString())) {
                        throw IllegalStateException("Server mengalihkan unduhan ke URL yang tidak aman.")
                    }
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Server mengembalikan HTTP ${response.code}.")
                    }

                    val body = response.body ?: throw IllegalStateException("Respon server kosong.")
                    val contentType = response.header("Content-Type").orEmpty().lowercase()
                    if (contentType.contains("text/html")) {
                        throw IllegalStateException("Tautan mengembalikan halaman HTML, bukan file media.")
                    }
                    if (contentType.contains("application/json") && !expectedMime.startsWith("application/json")) {
                        throw IllegalStateException("Server mengembalikan JSON error, bukan file yang diminta.")
                    }
                    if (!isCompatibleContentType(expectedMime, contentType, acceptedContentTypes)) {
                        throw IllegalStateException(
                            "Tipe konten server (${contentType.substringBefore(';')}) tidak cocok dengan file yang diminta ($expectedMime)."
                        )
                    }

                    // For explicitly accepted image variants, preserve the server's real
                    // format instead of writing WebP/PNG bytes into a JPEG file.
                    val actualMime = contentType.substringBefore(';').trim().lowercase()
                    val downloadMime = if (
                        expectedMime.startsWith("image/") &&
                        actualMime in acceptedContentTypes.map { it.substringBefore(';').trim().lowercase() }.toSet()
                    ) actualMime else expectedMime
                    val downloadFileName = ensureExtension(safeName, downloadMime)

                    val totalLength = body.contentLength()
                    val hasLength = totalLength > 0
                    publish {
                        it.copy(
                            status = DownloadStatus.DOWNLOADING,
                            statusMessage = "Mengunduh file...",
                            totalBytesFormatted = if (hasLength) formatBytes(totalLength) else "Ukuran tidak diketahui",
                            indeterminate = !hasLength
                        )
                    }

                    val output = MediaStoreSaver.beginDownload(
                        context = context,
                        fileName = safeName,
                        mimeType = expectedMime,
                        subDirectory = outputDirectory ?: outputDirectoryForTitle(title)
                    ) ?: throw IllegalStateException(
                        "Tidak dapat membuat file tujuan. Periksa izin penyimpanan dan ruang kosong."
                    )
                    pending = output

                    var downloadedBytes = 0L
                    val signatureBuffer = ByteArray(512)
                    var signatureSize = 0
                    var lastProgressTime = System.currentTimeMillis()
                    var bytesSinceLastSample = 0L

                    body.byteStream().use { input ->
                        val buffer = ByteArray(32 * 1024)
                        var bytesRead = readChunk(input, buffer)
                        while (isActive && activeDownloadId == downloadId && bytesRead != -1) {
                            val signatureCopy = minOf(bytesRead, signatureBuffer.size - signatureSize)
                            if (signatureCopy > 0) {
                                System.arraycopy(buffer, 0, signatureBuffer, signatureSize, signatureCopy)
                                signatureSize += signatureCopy
                            }

                            output.output.write(buffer, 0, bytesRead)
                            downloadedBytes += bytesRead
                            bytesSinceLastSample += bytesRead

                            val now = System.currentTimeMillis()
                            val delta = now - lastProgressTime
                            if (delta >= 400) {
                                val speedBytesPerSec = (bytesSinceLastSample * 1000.0 / delta).toLong()
                                lastProgressTime = now
                                bytesSinceLastSample = 0L

                                val pct = if (hasLength) {
                                    ((downloadedBytes * 100) / totalLength).toInt().coerceIn(0, 100)
                                } else 0

                                publish {
                                    it.copy(
                                        progress = if (hasLength) (downloadedBytes.toFloat() / totalLength).coerceIn(0f, 1f) else 0f,
                                        progressPercent = pct,
                                        speedFormatted = formatSpeed(speedBytesPerSec),
                                        bytesDownloadedFormatted = formatBytes(downloadedBytes),
                                        statusMessage = if (hasLength) "Mengunduh... $pct%" else "Mengunduh... ${formatBytes(downloadedBytes)}"
                                    )
                                }
                            }
                            bytesRead = readChunk(input, buffer)
                        }
                        output.output.flush()
                    }

                    if (!isActive || activeDownloadId != downloadId) {
                        output.abort()
                        pending = null
                        return@launch
                    }
                    if (downloadedBytes <= 0L) {
                        throw IllegalStateException("Server tidak mengirim data file.")
                    }
                    if (hasLength && downloadedBytes != totalLength) {
                        throw IllegalStateException(
                            "Unduhan tidak lengkap: diterima ${formatBytes(downloadedBytes)} dari ${formatBytes(totalLength)}."
                        )
                    }

                    val firstBytes = String(signatureBuffer, 0, signatureSize, Charsets.ISO_8859_1)
                        .trimStart()
                        .lowercase()
                    if (firstBytes.startsWith("<html") || firstBytes.startsWith("<!doctype html") ||
                        firstBytes.contains("<html", ignoreCase = true)
                    ) {
                        throw IllegalStateException("File yang diterima berisi halaman HTML, bukan file unduhan.")
                    }
                    if (!matchesFileSignature(downloadMime, signatureBuffer.copyOf(signatureSize))) {
                        throw IllegalStateException("Isi file tidak sesuai dengan format $downloadMime.")
                    }

                    output.commit()
                    pending = null
                    val finalUri = output.uri
                    val finalName = MediaStoreSaver.displayName(context, finalUri) ?: safeName
                    val finalSize = MediaStoreSaver.fileSize(context, finalUri)

                    publish {
                        it.copy(
                            fileName = downloadFileName,
                            isDownloading = false,
                            progress = 1f,
                            progressPercent = 100,
                            speedFormatted = "Selesai",
                            bytesDownloadedFormatted = formatBytes(finalSize),
                            indeterminate = false,
                            status = DownloadStatus.COMPLETED,
                            statusMessage = "File tersimpan di Penyimpanan Internal/${outputDirectoryForTitle(title)}.",
                            downloadedFile = output.file,
                            downloadedUri = finalUri,
                            downloadedName = finalName
                        )
                    }

                    withContext(Dispatchers.Main) {
                        if (activeDownloadId == downloadId) {
                            Toast.makeText(
                                context,
                                "Tersimpan: Penyimpanan Internal/${outputDirectoryForTitle(title)}/$finalName",
                                Toast.LENGTH_LONG
                            ).show()
                            onSuccess(finalUri)
                        }
                    }
                }
            } catch (e: Exception) {
                pending?.abort()
                val cancelled = e is CancellationException || !isActive || activeDownloadId != downloadId
                if (cancelled) {
                    publish {
                        it.copy(
                            isDownloading = false,
                            status = DownloadStatus.IDLE,
                            indeterminate = false,
                            statusMessage = "Unduhan dibatalkan."
                        )
                    }
                } else {
                    publish {
                        it.copy(
                            isDownloading = false,
                            indeterminate = false,
                            status = DownloadStatus.ERROR,
                            statusMessage = "Gagal mengunduh: ${e.message}",
                            errorMessage = e.message ?: "Terjadi kesalahan saat mengunduh."
                        )
                    }
                    withContext(Dispatchers.Main) {
                        if (activeDownloadId == downloadId) {
                            Toast.makeText(context, "Gagal mengunduh: ${e.message}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            } finally {
                if (activeCall === currentCall) activeCall = null
                DownloadService.finish(context)
            }
        }
        synchronized(downloadLock) {
            if (activeDownloadId == downloadId) activeJob = job else job.cancel()
        }
    }


    /**
     * Saves a file produced by the hidden resolver WebView through the same
     * public Downloads/IO-Tools destination and progress state as network downloads.
     */
    fun startDownloadFromFile(
        context: Context,
        sourceFile: File,
        suggestedFileName: String,
        title: String,
        mimeType: String = "application/octet-stream",
        preserveCaptureProgress: Boolean = false,
        onSuccess: (Uri) -> Unit = {}
    ) {
        val existingCapture = _downloadState.value
        val continuingCapture = preserveCaptureProgress &&
            existingCapture.status == DownloadStatus.DOWNLOADING &&
            existingCapture.title.startsWith("TeraBox ·")
        if (!continuingCapture) cancelDownload()
        val downloadId = synchronized(downloadLock) {
            downloadSequence.incrementAndGet().also { activeDownloadId = it }
        }
        val safeName = MediaStoreSaver.sanitizeFileName(suggestedFileName, "terabox_file")
        if (!sourceFile.isFile || sourceFile.length() <= 0L) {
            _downloadState.value = AppDownloadState(
                fileName = safeName, title = title, status = DownloadStatus.ERROR,
                statusMessage = "File hasil resolver tidak tersedia.",
                errorMessage = "File sementara kosong atau sudah tidak ada."
            )
            return
        }
        if (continuingCapture) {
            _downloadState.value = existingCapture.copy(
                fileName = safeName, title = title, progress = 1f, progressPercent = 100,
                indeterminate = false, statusMessage = "File diterima. Menyimpan ke Penyimpanan Internal/${outputDirectoryForTitle(title)}..."
            )
        } else {
            _downloadState.value = AppDownloadState(
                isDownloading = true, fileName = safeName, title = title,
                progress = 0f, progressPercent = 0, speedFormatted = "Menyiapkan file...",
                bytesDownloadedFormatted = "0 B", totalBytesFormatted = formatBytes(sourceFile.length()),
                status = DownloadStatus.DOWNLOADING, statusMessage = "Menyimpan hasil resolver...",
                indeterminate = false
            )
        }
        try {
            if (!continuingCapture) DownloadService.start(context, title)
        } catch (error: Exception) {
            _downloadState.value = _downloadState.value.copy(
                isDownloading = false, status = DownloadStatus.ERROR, indeterminate = false,
                statusMessage = "Layanan unduhan gagal dimulai.",
                errorMessage = error.message ?: "Tidak dapat menjalankan layanan unduhan."
            )
            return
        }
        val job = CoroutineScope(Dispatchers.IO).launch {
            var pending: MediaStoreSaver.PendingOutput? = null
            try {
                val total = sourceFile.length()
                val output = MediaStoreSaver.beginDownload(context, safeName, mimeType, outputDirectory ?: outputDirectoryForTitle(title))
                    ?: throw IllegalStateException("Tidak dapat membuat file tujuan di Penyimpanan Internal/${outputDirectoryForTitle(title)}.")
                pending = output
                var copied = 0L
                val signature = ByteArray(512)
                var signatureSize = 0
                sourceFile.inputStream().buffered().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (!isActive || activeDownloadId != downloadId) throw CancellationException("Unduhan dibatalkan.")
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (signatureSize < signature.size) {
                            val take = minOf(count, signature.size - signatureSize)
                            System.arraycopy(buffer, 0, signature, signatureSize, take)
                            signatureSize += take
                        }
                        output.output.write(buffer, 0, count)
                        copied += count
                        val percent = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                        if (activeDownloadId == downloadId && !continuingCapture) {
                            _downloadState.value = _downloadState.value.copy(
                                progress = (copied.toFloat() / total).coerceIn(0f, 1f),
                                progressPercent = percent,
                                bytesDownloadedFormatted = formatBytes(copied),
                                statusMessage = "Menyimpan hasil resolver... $percent%"
                            )
                            DownloadService.update(context, title, "Menyimpan hasil resolver... $percent%", percent)
                        }
                    }
                }
                if (copied <= 0L || copied != total) throw IllegalStateException("File hasil resolver tidak lengkap.")
                val expected = resolveExpectedMime(safeName, mimeType)
                if (!matchesFileSignature(expected, signature.copyOf(signatureSize))) {
                    throw IllegalStateException("Isi file hasil resolver tidak sesuai dengan format $expected.")
                }
                output.commit()
                pending = null
                sourceFile.delete()
                val uri = output.uri
                val finalName = MediaStoreSaver.displayName(context, uri) ?: safeName
                val finalSize = MediaStoreSaver.fileSize(context, uri)
                if (activeDownloadId == downloadId) {
                    _downloadState.value = _downloadState.value.copy(
                        isDownloading = false, progress = 1f, progressPercent = 100,
                        speedFormatted = "Selesai", bytesDownloadedFormatted = formatBytes(finalSize),
                        indeterminate = false, status = DownloadStatus.COMPLETED,
                        statusMessage = "File tersimpan di Penyimpanan Internal/${outputDirectoryForTitle(title)}.",
                        downloadedFile = output.file, downloadedUri = uri, downloadedName = finalName
                    )
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Tersimpan: Penyimpanan Internal/${outputDirectoryForTitle(title)}/$finalName", Toast.LENGTH_LONG).show()
                        onSuccess(uri)
                    }
                }
            } catch (error: Exception) {
                pending?.abort()
                if (activeDownloadId == downloadId) {
                    val cancelled = error is CancellationException || !isActive
                    _downloadState.value = _downloadState.value.copy(
                        isDownloading = false, indeterminate = false,
                        status = if (cancelled) DownloadStatus.IDLE else DownloadStatus.ERROR,
                        statusMessage = if (cancelled) "Unduhan dibatalkan." else "Gagal menyimpan: ${error.message}",
                        errorMessage = if (cancelled) null else error.message
                    )
                }
                if (error !is CancellationException && isActive) {
                    withContext(Dispatchers.Main) {
                        if (activeDownloadId == downloadId) Toast.makeText(context, "Gagal menyimpan file: ${error.message}", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                DownloadService.finish(context)
            }
        }
        synchronized(downloadLock) {
            if (activeDownloadId == downloadId) activeJob = job else job.cancel()
        }
    }

    fun cancelDownload() {
        synchronized(downloadLock) {
            activeDownloadId = downloadSequence.incrementAndGet()
            if (_downloadState.value.isDownloading) {
                _downloadState.value = _downloadState.value.copy(
                    isDownloading = false,
                    indeterminate = false,
                    status = DownloadStatus.IDLE,
                    statusMessage = "Unduhan dibatalkan."
                )
            }
            activeCall?.cancel()
            activeCall = null
            activeJob?.cancel()
            activeJob = null
        }
    }

    fun resetState() {
        cancelDownload()
        _downloadState.value = AppDownloadState()
    }

    fun playDownloadedVideo(context: Context, uri: Uri, mimeType: String? = null) {
        openUri(context, uri, mimeType, Intent.ACTION_VIEW, "Putar file dengan...")
    }

    fun shareDownloadedVideo(context: Context, uri: Uri, mimeType: String? = null) {
        val mime = mimeType ?: guessMime(MediaStoreSaver.displayName(context, uri) ?: "")
        val shareUri = MediaStoreSaver.shareableUri(context, uri)
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(Intent.EXTRA_SUBJECT, MediaStoreSaver.displayName(context, uri) ?: "File")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "Bagikan file"))
        } catch (e: Exception) {
            Toast.makeText(context, "Gagal membagikan file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    // Compatibility overloads for callers that still hold a legacy File.
    fun playDownloadedVideo(context: Context, file: File) {
        openUri(context, Uri.fromFile(file), guessMime(file.name), Intent.ACTION_VIEW, "Putar file dengan...")
    }

    fun shareDownloadedVideo(context: Context, file: File) {
        val authority = "${context.packageName}.provider"
        val uri = runCatching { FileProvider.getUriForFile(context, authority, file) }.getOrNull() ?: return
        shareDownloadedVideo(context, uri, guessMime(file.name))
    }

    private fun openUri(context: Context, uri: Uri, mimeType: String?, action: String, chooser: String) {
        try {
            val finalUri = if (uri.scheme == "file") MediaStoreSaver.shareableUri(context, uri) else uri
            val mime = mimeType ?: guessMime(uri.lastPathSegment ?: "")
            val intent = Intent(action).apply {
                setDataAndType(finalUri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, chooser))
        } catch (e: Exception) {
            Toast.makeText(context, "Tidak dapat membuka file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    internal fun readChunk(input: InputStream, buffer: ByteArray): Int {
        require(buffer.isNotEmpty()) { "Buffer unduhan tidak boleh kosong." }
        val read = input.read(buffer)
        if (read != 0) return read
        val single = input.read()
        if (single < 0) return -1
        buffer[0] = single.toByte()
        return 1
    }

    internal fun resolveExpectedMime(fileName: String, requestedMime: String): String {
        val normalized = requestedMime.substringBefore(';').trim().lowercase()
        return if (normalized.isBlank() || normalized == "application/octet-stream" ||
            normalized == "binary/octet-stream"
        ) guessMime(fileName) else normalized
    }

    internal fun ensureExtension(name: String, mimeType: String): String {
        val normalizedMime = mimeType.substringBefore(';').trim().lowercase()
        val currentExtension = name.substringAfterLast('.', "").lowercase()
        val currentMime = currentExtension.takeIf { it.isNotBlank() }
            ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it)?.lowercase() }

        if (currentExtension.isNotBlank() &&
            (normalizedMime.isBlank() || normalizedMime == "application/octet-stream" ||
                normalizedMime == "binary/octet-stream" || currentMime == normalizedMime)
        ) return name

        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(normalizedMime)
            ?: when {
                normalizedMime.startsWith("audio/") -> "mp3"
                normalizedMime == "video/webm" -> "webm"
                normalizedMime == "video/x-matroska" -> "mkv"
                normalizedMime.startsWith("video/") -> "mp4"
                normalizedMime.startsWith("image/") -> "jpg"
                normalizedMime == "application/pdf" -> "pdf"
                else -> "bin"
            }

        val baseName = if (currentExtension.isNotBlank()) name.substringBeforeLast('.') else name
        return "$baseName.$extension"
    }

    private fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
            ?: when (ext) {
                "m4a" -> "audio/mp4"
                "mp3" -> "audio/mpeg"
                "webm" -> "video/webm"
                "mkv" -> "video/x-matroska"
                "jpg", "jpeg" -> "image/jpeg"
                "png" -> "image/png"
                "pdf" -> "application/pdf"
                "zip" -> "application/zip"
                else -> "application/octet-stream"
            }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format("%.2f GB", gb)
            mb >= 1.0 -> String.format("%.1f MB", mb)
            kb >= 1.0 -> String.format("%.1f KB", kb)
            else -> "$bytes B"
        }
    }

    private fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0) return "0 KB/s"
        val kb = bytesPerSec / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) String.format("%.1f MB/s", mb) else String.format("%.0f KB/s", kb)
    }
}
