package dev.andikune.iottools.tools.youtube

import android.content.Context
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.net.Uri
import android.widget.Toast
import dev.andikune.iottools.tools.common.MediaStoreSaver
import dev.andikune.iottools.tools.common.AppDownloadManager
import dev.andikune.iottools.tools.common.DownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request as OkHttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as ExtractorRequest
import org.schabi.newpipe.extractor.downloader.Response as ExtractorResponse
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.File
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class YouTubeVideoFormat(
    val formatId: String,
    val label: String,
    val resolution: String,
    val ext: String,
    val isAudioOnly: Boolean,
    val hasAudio: Boolean,
    val approximateSize: String,
    val directUrl: String,
    val mimeType: String,
    val audioDirectUrl: String? = null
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

/** Resolves YouTube media streams; IO Tools' existing manager downloads and saves them. */
object YouTubeDownloaderService {

    // Resolve the Android Main dispatcher only when a download callback is actually needed.
    // URL parsing is also used by plain JVM unit tests, where Dispatchers.Main is not installed.
    private val callbackScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val activeProcessId = AtomicReference<String?>(null)
    private val activeMuxJob = AtomicReference<kotlinx.coroutines.Job?>(null)
    private val activeMuxCall = AtomicReference<okhttp3.Call?>(null)

    private val extractorHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val extractorDownloader by lazy { ExtractorHttpDownloader() }

    @Volatile
    private var extractorInitialized = false

    private fun initializeExtractor() {
        if (extractorInitialized) return
        synchronized(this) {
            if (!extractorInitialized) {
                NewPipe.init(extractorDownloader)
                extractorInitialized = true
            }
        }
    }

    private class ExtractorHttpDownloader : Downloader() {
        override fun execute(request: ExtractorRequest): ExtractorResponse {
            val method = request.httpMethod().uppercase()
            val payload = request.dataToSend()
            val body = when (method) {
                "GET", "HEAD" -> null
                else -> (payload ?: ByteArray(0)).toRequestBody(null)
            }
            val builder = OkHttpRequest.Builder().url(request.url()).method(method, body)
            request.headers().forEach { (name, values) ->
                values.forEach { value -> builder.addHeader(name, value) }
            }

            extractorHttpClient.newCall(builder.build()).execute().use { response ->
                return ExtractorResponse(
                    response.code,
                    response.message,
                    response.headers.toMultimap(),
                    response.body?.string().orEmpty(),
                    response.request.url.toString()
                )
            }
        }
    }

    fun extractVideoId(rawUrl: String): String? {
        val clean = rawUrl.trim()
        val idPattern = Regex("^[A-Za-z0-9_-]{11}$")
        if (idPattern.matches(clean)) return clean

        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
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

    suspend fun fetchVideoDetails(rawUrl: String): Result<YouTubeVideoData> = withContext(Dispatchers.IO) {
        val videoId = extractVideoId(rawUrl)
            ?: return@withContext Result.failure(IllegalArgumentException("Tautan YouTube tidak valid."))

        runCatching {
            initializeExtractor()
            val info = StreamInfo.getInfo("https://www.youtube.com/watch?v=" + videoId)
            val duration = info.duration.coerceAtLeast(0L)
            val formats = buildList {
                // Progressive streams contain both video and audio; no fixed resolution cap.
                info.videoStreams
                    .mapNotNull { stream ->
                        stream.url?.takeIf { it.startsWith("https://") }
                            ?.let { videoFormat(stream, duration, it) }
                    }
                    .forEach { add(it) }

                // DASH video-only streams need a compatible audio track.
                val compatibleAudio = info.audioStreams
                    .filter { it.format?.mimeType?.startsWith("audio/mp4") == true }
                    .maxByOrNull { it.averageBitrate.takeIf { rate -> rate > 0 } ?: it.bitrate }
                val audioUrl = compatibleAudio?.url?.takeIf { it.startsWith("https://") }
                val audioBytes = compatibleAudio?.itagItem?.contentLength?.takeIf { it > 0L }
                info.videoOnlyStreams
                    .filter { it.format?.mimeType?.startsWith("video/mp4") == true }
                    .mapNotNull { stream ->
                        val url = stream.url?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                        if (audioUrl == null) return@mapNotNull null
                        videoOnlyFormat(stream, duration, url, audioUrl, audioBytes)
                    }
                    .forEach { add(it) }

                // Keep original audio-only downloads available.
                info.audioStreams
                    .mapNotNull { stream ->
                        stream.url?.takeIf { it.startsWith("https://") }
                            ?.let { audioFormat(stream, duration, it) }
                    }
                    .forEach { add(it) }
            }.distinctBy { it.formatId }
                .sortedWith(
                    compareBy<YouTubeVideoFormat> { it.isAudioOnly }
                        .thenByDescending { resolutionNumber(it.resolution) }
                )

            if (formats.isEmpty()) {
                throw IllegalStateException("Tidak ada stream unduhan yang tersedia untuk video ini.")
            }

            YouTubeVideoData(
                videoId = videoId,
                title = info.name.ifBlank { "YouTube_" + videoId },
                author = info.uploaderName.ifBlank { "YouTube" },
                authorUrl = "",
                thumbnailUrl = info.thumbnails.firstOrNull()?.url.orEmpty(),
                durationSeconds = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                formats = formats,
                directStreamUrl = formats.firstOrNull { !it.isAudioOnly }?.directUrl ?: formats.first().directUrl
            )
        }
    }

    private fun videoFormat(stream: VideoStream, durationSeconds: Long, directUrl: String): YouTubeVideoFormat {
        val mediaFormat = stream.format
        val extension = mediaFormat?.suffix?.ifBlank { "mp4" } ?: "mp4"
        val mimeType = mediaFormat?.mimeType?.ifBlank { "video/mp4" } ?: "video/mp4"
        val resolution = stream.resolution.ifBlank { "Video" }
        return YouTubeVideoFormat(
            formatId = stream.id ?: directUrl,
            label = (mediaFormat?.name ?: extension.uppercase()) + " • " + resolution,
            resolution = resolution,
            ext = extension,
            isAudioOnly = false,
            hasAudio = true,
            approximateSize = stream.itagItem?.contentLength?.takeIf { it > 0L }?.let(::formatExactSize)
                ?: estimateSize(stream.bitrate, durationSeconds),
            directUrl = directUrl,
            mimeType = mimeType
        )
    }

    private fun videoOnlyFormat(
        stream: VideoStream,
        durationSeconds: Long,
        videoUrl: String,
        audioUrl: String,
        audioBytes: Long?
    ): YouTubeVideoFormat {
        val videoBytes = stream.itagItem?.contentLength?.takeIf { it > 0L }
        val combinedBytes = if (videoBytes != null && audioBytes != null) videoBytes + audioBytes else null
        val estimate = combinedBytes?.let(::formatExactSize)
            ?: estimateSize(stream.bitrate.coerceAtLeast(0) + 128_000, durationSeconds)
        val resolution = stream.resolution.ifBlank { "Video" }
        return YouTubeVideoFormat(
            formatId = "mux-" + (stream.id ?: videoUrl),
            label = "MP4 • " + resolution,
            resolution = resolution,
            ext = "mp4",
            isAudioOnly = false,
            hasAudio = true,
            approximateSize = estimate,
            directUrl = videoUrl,
            mimeType = "video/mp4",
            audioDirectUrl = audioUrl
        )
    }

    private fun audioFormat(stream: AudioStream, durationSeconds: Long, directUrl: String): YouTubeVideoFormat {
        val mediaFormat = stream.format
        val extension = mediaFormat?.suffix?.ifBlank { "m4a" } ?: "m4a"
        val mimeType = mediaFormat?.mimeType?.ifBlank { "audio/mp4" } ?: "audio/mp4"
        val bitrate = stream.averageBitrate.takeIf { it > 0 } ?: stream.bitrate
        return YouTubeVideoFormat(
            formatId = stream.id ?: directUrl,
            label = (mediaFormat?.name ?: extension.uppercase()) + " • Audio",
            resolution = "Audio",
            ext = extension,
            isAudioOnly = true,
            hasAudio = false,
            approximateSize = stream.itagItem?.contentLength?.takeIf { it > 0L }?.let(::formatExactSize)
                ?: estimateSize(bitrate, durationSeconds),
            directUrl = directUrl,
            mimeType = mimeType
        )
    }

    private fun formatExactSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(java.util.Locale.US, "%.1f MB", mb)
    }

    private fun estimateSize(bitrate: Int, durationSeconds: Long): String {
        if (bitrate <= 0 || durationSeconds <= 0) return "Tidak diketahui"
        val bytes = bitrate.toLong() * durationSeconds / 8L
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(java.util.Locale.US, "~%.2f GB", mb / 1024.0)
        else String.format(java.util.Locale.US, "~%.1f MB", mb)
    }

    private fun resolutionNumber(resolution: String): Int =
        Regex("(\\d+)").find(resolution)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0

    fun enqueueDownload(
        context: Context,
        format: YouTubeVideoFormat,
        videoTitle: String,
        videoId: String,
        onStarted: (String) -> Unit = {},
        onProgress: (Float, Long) -> Unit = { _, _ -> },
        onFinished: (String, Result<Uri>) -> Unit = { _, _ -> },
        onProgressMessage: (String) -> Unit = {}
    ): String? {
        if (activeProcessId.get() != null) {
            Toast.makeText(context, "Masih ada unduhan YouTube yang berjalan.", Toast.LENGTH_SHORT).show()
            return null
        }
        if (!format.directUrl.startsWith("https://")) {
            Toast.makeText(context, "URL stream tidak valid.", Toast.LENGTH_SHORT).show()
            return null
        }

        val processId = UUID.randomUUID().toString()
        if (!activeProcessId.compareAndSet(null, processId)) return null
        val safeTitle = MediaStoreSaver.sanitizeFileName(videoTitle, "YouTube_" + videoId)
        try {
            DownloadService.start(context, "YouTube: $safeTitle")
        } catch (error: Exception) {
            activeProcessId.compareAndSet(processId, null)
            Toast.makeText(context, "Layanan unduhan latar belakang gagal dimulai: ${error.message}", Toast.LENGTH_LONG).show()
            return null
        }
        onStarted(processId)

        if (format.audioDirectUrl != null) {
            val muxJob = callbackScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                val outcome = runCatching {
                    withContext(Dispatchers.IO) {
                        val freshFormat = refreshSelectedFormat(videoId, format)
                        val freshAudioUrl = freshFormat.audioDirectUrl
                            ?: throw IllegalStateException("Stream audio untuk kualitas ini tidak lagi tersedia. Muat ulang video dan pilih kualitas lain.")
                        val videoTemp = File(context.cacheDir, "yt-video-" + processId + ".tmp")
                        val audioTemp = File(context.cacheDir, "yt-audio-" + processId + ".tmp")
                        val muxTemp = File(context.cacheDir, "yt-mux-" + processId + ".mp4")
                        try {
                            downloadToFile(freshFormat.directUrl, videoTemp, processId, "Video", "video/mp4") { progress, eta, message ->
                                withContext(Dispatchers.Main.immediate) {
                                    onProgress(progress, eta)
                                    onProgressMessage(message)
                                    DownloadService.update(context, "YouTube: $safeTitle", message, progress.takeIf { it >= 0f }?.toInt())
                                }
                            }
                            downloadToFile(freshAudioUrl, audioTemp, processId, "Audio", "audio/mp4") { progress, eta, message ->
                                withContext(Dispatchers.Main.immediate) {
                                    onProgress(progress, eta)
                                    onProgressMessage(message)
                                    DownloadService.update(context, "YouTube: $safeTitle", message, progress.takeIf { it >= 0f }?.toInt())
                                }
                            }
                            withContext(Dispatchers.Main.immediate) {
                                onProgressMessage("Menggabungkan video dan audio...")
                                DownloadService.update(context, "YouTube: $safeTitle", "Menggabungkan video dan audio...", 95)
                                onProgress(95f, -1L)
                            }
                            muxVideoAudio(videoTemp, audioTemp, muxTemp)
                            if (activeProcessId.get() != processId) {
                                throw kotlinx.coroutines.CancellationException("Unduhan dibatalkan.")
                            }
                            val pending = MediaStoreSaver.beginVideoOutput(
                                context, safeTitle + ".mp4", "video/mp4", "IO Tools/YouTube"
                            ) ?: throw IllegalStateException("Tidak dapat membuat file MP4 di MediaStore.")
                            try {
                                muxTemp.inputStream().use { input -> input.copyTo(pending.output) }
                                pending.commit()
                                pending.uri
                            } catch (error: Throwable) {
                                pending.abort()
                                throw error
                            }
                        } finally {
                            videoTemp.delete()
                            audioTemp.delete()
                            muxTemp.delete()
                        }
                    }
                }
                activeMuxJob.set(null)
                activeMuxCall.set(null)
                activeProcessId.compareAndSet(processId, null)
                DownloadService.finish(context)
            onFinished(processId, outcome)
            }
            activeMuxJob.set(muxJob)
            muxJob.start()
            return processId
        }

        val transferJob = callbackScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    val freshFormat = refreshSelectedFormat(videoId, format)
                    val temp = File(context.cacheDir, "yt-media-" + processId + "." + freshFormat.ext)
                    try {
                        downloadToFile(
                            url = freshFormat.directUrl,
                            target = temp,
                            processId = processId,
                            streamLabel = if (freshFormat.isAudioOnly) "Audio" else "Video",
                            expectedMimeType = freshFormat.mimeType
                        ) { progress, eta, message ->
                            withContext(Dispatchers.Main.immediate) {
                                onProgress(progress, eta)
                                onProgressMessage(message)
                                    DownloadService.update(context, "YouTube: $safeTitle", message, progress.takeIf { it >= 0f }?.toInt())
                            }
                        }
                        if (activeProcessId.get() != processId) {
                            throw kotlinx.coroutines.CancellationException("Unduhan dibatalkan.")
                        }
                        val pending = if (freshFormat.isAudioOnly) {
                            MediaStoreSaver.beginAudioOutput(context, safeTitle + "." + freshFormat.ext, freshFormat.mimeType, "IO Tools/YouTube")
                        } else {
                            MediaStoreSaver.beginVideoOutput(context, safeTitle + "." + freshFormat.ext, freshFormat.mimeType, "IO Tools/YouTube")
                        } ?: throw IllegalStateException("Tidak dapat membuat file tujuan di penyimpanan. Periksa ruang kosong.")
                        try {
                            temp.inputStream().buffered().use { input -> input.copyTo(pending.output, 64 * 1024) }
                            pending.commit()
                            pending.uri
                        } catch (error: Throwable) {
                            pending.abort()
                            throw error
                        }
                    } finally {
                        temp.delete()
                    }
                }
            }
            activeMuxJob.set(null)
            activeMuxCall.set(null)
            activeProcessId.compareAndSet(processId, null)
            DownloadService.finish(context)
            onFinished(processId, outcome)
        }
        activeMuxJob.set(transferJob)
        transferJob.start()
        return processId
    }

    private suspend fun refreshSelectedFormat(
        videoId: String,
        selected: YouTubeVideoFormat
    ): YouTubeVideoFormat {
        val latest = fetchVideoDetails("https://www.youtube.com/watch?v=$videoId")
            .getOrElse { error ->
                throw IllegalStateException(
                    "Gagal memperbarui alamat stream YouTube: ${error.message ?: "coba lagi"}"
                )
            }
        return latest.formats.firstOrNull {
            it.formatId == selected.formatId &&
                it.isAudioOnly == selected.isAudioOnly &&
                it.resolution == selected.resolution
        } ?: latest.formats.firstOrNull {
            it.isAudioOnly == selected.isAudioOnly &&
                it.resolution == selected.resolution &&
                it.ext == selected.ext &&
                it.mimeType.substringBefore(';') == selected.mimeType.substringBefore(';') &&
                (it.audioDirectUrl != null) == (selected.audioDirectUrl != null)
        } ?: throw IllegalStateException(
            "Kualitas ${selected.label} sudah tidak tersedia. Muat ulang video lalu pilih kualitas lain."
        )
    }

    private suspend fun downloadToFile(
        url: String,
        target: File,
        processId: String,
        streamLabel: String,
        expectedMimeType: String,
        onProgress: suspend (Float, Long, String) -> Unit
    ) {
        val parsed = runCatching { URI(url) }.getOrNull()
        val host = parsed?.host?.lowercase().orEmpty()
        val trustedHost = host == "googlevideo.com" || host.endsWith(".googlevideo.com") ||
            host == "youtube.com" || host.endsWith(".youtube.com") ||
            host == "googleusercontent.com" || host.endsWith(".googleusercontent.com")
        require(parsed != null && parsed.scheme.equals("https", ignoreCase = true) && trustedHost && parsed.userInfo == null) {
            "URL stream YouTube tidak valid atau bukan berasal dari server media YouTube."
        }

        var downloaded = 0L
        var totalBytes = -1L
        var lastUpdate = System.currentTimeMillis()
        var bytesSinceUpdate = 0L
        var firstResponseContentType = ""
        var rangeRequests = 0
        var expectedResponseBytes = -1L

        while (true) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (activeProcessId.get() != processId) {
                throw kotlinx.coroutines.CancellationException("Unduhan dibatalkan.")
            }
            val builder = OkHttpRequest.Builder()
                .url(url)
                .header("Referer", "https://www.youtube.com/")
                .header("Origin", "https://www.youtube.com")
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36")
                .header("Accept", "*/*")
                .get()
            if (downloaded > 0L) builder.header("Range", "bytes=$downloaded-")
            val call = extractorHttpClient.newCall(builder.build())
            activeMuxCall.set(call)
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IllegalStateException("Server YouTube menolak unduhan $streamLabel (HTTP ${response.code}).")
                    }
                    val body = response.body ?: throw IllegalStateException("Server YouTube tidak mengirim data $streamLabel.")
                    val contentType = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    if (contentType == "text/html" || contentType.contains("json") || contentType.startsWith("text/")) {
                        throw IllegalStateException("Server mengirim halaman error, bukan file $streamLabel.")
                    }
                    if (firstResponseContentType.isBlank()) firstResponseContentType = contentType

                    val isPartial = response.code == 206
                    val contentRange = response.header("Content-Range")
                    if (isPartial) {
                        val match = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
                            .matchEntire(contentRange.orEmpty())
                            ?: throw IllegalStateException("Server mengirim potongan stream tanpa informasi Content-Range yang valid.")
                        val start = match.groupValues[1].toLong()
                        val end = match.groupValues[2].toLong()
                        val total = match.groupValues[3].toLongOrNull() ?: -1L
                        expectedResponseBytes = end - start + 1L
                        if (start != downloaded || end < start) {
                            throw IllegalStateException("Rentang data YouTube tidak berurutan; unduhan dihentikan agar file tidak rusak.")
                        }
                        if (total <= 0L) {
                            throw IllegalStateException("Server tidak memberi ukuran total untuk potongan stream $streamLabel.")
                        }
                        totalBytes = total
                    } else {
                        if (downloaded > 0L) {
                            throw IllegalStateException("Server YouTube mengabaikan permintaan lanjutan; unduhan tidak aman untuk digabung.")
                        }
                        totalBytes = body.contentLength()
                    }

                    val append = downloaded > 0L
                    val stream = if (append) java.io.FileOutputStream(target, true) else target.outputStream()
                    stream.buffered().use { output ->
                            body.byteStream().buffered().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                var responseBytes = 0L
                                while (true) {
                                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                                    if (activeProcessId.get() != processId) {
                                        throw kotlinx.coroutines.CancellationException("Unduhan dibatalkan.")
                                    }
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (count == 0) continue
                                    output.write(buffer, 0, count)
                                    downloaded += count
                                    responseBytes += count
                                    bytesSinceUpdate += count
                                    val now = System.currentTimeMillis()
                                    if (now - lastUpdate >= 400) {
                                        val elapsed = (now - lastUpdate).coerceAtLeast(1L)
                                        val speed = bytesSinceUpdate * 1000L / elapsed
                                        val eta = if (totalBytes > 0L && speed > 0L) ((totalBytes - downloaded).coerceAtLeast(0L) / speed) else -1L
                                        val percent = if (totalBytes > 0L) (downloaded * 100f / totalBytes).coerceIn(0f, 100f) else -1f
                                        val currentMb = downloaded / (1024 * 1024)
                                        val totalMb = totalBytes / (1024 * 1024)
                                        val message = if (totalBytes > 0L) {
                                            "Mengunduh $streamLabel: $currentMb MB / $totalMb MB"
                                        } else {
                                            "Mengunduh $streamLabel: $currentMb MB diterima"
                                        }
                                        onProgress(percent, eta, message)
                                        lastUpdate = now
                                        bytesSinceUpdate = 0L
                                    }
                                }
                                output.flush()
                                if (isPartial && responseBytes != expectedResponseBytes) {
                                    throw IllegalStateException("Data potongan $streamLabel tidak lengkap.")
                                }
                            }
                    }

                    if (!isPartial || totalBytes <= 0L || downloaded >= totalBytes) break
                    rangeRequests++
                    if (rangeRequests > 1000) throw IllegalStateException("Terlalu banyak potongan saat mengunduh $streamLabel.")
                }
            } finally {
                activeMuxCall.compareAndSet(call, null)
            }
        }

        if (downloaded <= 0L || !target.exists() || target.length() != downloaded) {
            throw IllegalStateException("File $streamLabel kosong atau tidak lengkap.")
        }
        if (totalBytes > 0L && downloaded != totalBytes) {
            throw IllegalStateException("Unduhan $streamLabel belum lengkap: $downloaded dari $totalBytes byte.")
        }
        validateDownloadedStream(target, expectedMimeType, firstResponseContentType)
        onProgress(100f, 0L, "Stream $streamLabel selesai: ${downloaded / (1024 * 1024)} MB.")
    }

    private fun validateDownloadedStream(file: File, expectedMimeType: String, actualMimeType: String) {
        val header = ByteArray(32)
        val count = file.inputStream().use { it.read(header) }
        if (count < 8) throw IllegalStateException("Data unduhan terlalu kecil untuk menjadi file media.")
        val type = expectedMimeType.substringBefore(';').lowercase()
        fun asciiAt(offset: Int, value: String): Boolean =
            count >= offset + value.length &&
                value.indices.all { header[offset + it].toInt().toChar() == value[it] }
        fun byteAt(index: Int) = header[index].toInt() and 0xff
        val valid = when {
            type == "video/mp4" || type == "audio/mp4" ->
                asciiAt(4, "ftyp") || asciiAt(4, "styp")
            type == "video/webm" || type == "audio/webm" ->
                byteAt(0) == 0x1a && byteAt(1) == 0x45 && byteAt(2) == 0xdf && byteAt(3) == 0xa3
            type == "audio/mpeg" ->
                asciiAt(0, "ID3") || (byteAt(0) == 0xff && (byteAt(1) and 0xe0) == 0xe0)
            type == "audio/aac" -> byteAt(0) == 0xff && (byteAt(1) == 0xf1 || byteAt(1) == 0xf9)
            else -> !actualMimeType.startsWith("text/") && !actualMimeType.contains("json")
        }
        if (!valid) throw IllegalStateException("Data yang diterima bukan file media ${type.ifBlank { "yang valid" }}.")
    }

    private fun muxVideoAudio(videoFile: File, audioFile: File, outputFile: File) {
        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val videoTrack = (0 until videoExtractor.trackCount).firstOrNull {
                videoExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: throw IllegalStateException("Track video tidak ditemukan.")
            val audioTrack = (0 until audioExtractor.trackCount).firstOrNull {
                audioExtractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException("Track audio tidak ditemukan.")
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outVideo = muxer.addTrack(videoExtractor.getTrackFormat(videoTrack))
            val outAudio = muxer.addTrack(audioExtractor.getTrackFormat(audioTrack))
            muxer.start()
            copyTrack(videoExtractor, videoTrack, muxer, outVideo)
            copyTrack(audioExtractor, audioTrack, muxer, outAudio)
            muxer.stop()
        } finally {
            runCatching { muxer?.release() }
            videoExtractor.release()
            audioExtractor.release()
        }
    }

    private fun copyTrack(extractor: MediaExtractor, trackIndex: Int, muxer: MediaMuxer, outputTrack: Int) {
        extractor.selectTrack(trackIndex)
        val format = extractor.getTrackFormat(trackIndex)
        val maxInputSize = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(256 * 1024) else 2 * 1024 * 1024
        val buffer = java.nio.ByteBuffer.allocate(maxInputSize)
        val info = android.media.MediaCodec.BufferInfo()
        while (true) {
            buffer.clear()
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            val sampleFlags = extractor.sampleFlags
            if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) == 0) {
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                info.flags = sampleFlags.toCodecBufferFlags()
                muxer.writeSampleData(outputTrack, buffer, info)
            }
            extractor.advance()
        }
        extractor.unselectTrack(trackIndex)
    }

    fun cancelDownload(processId: String) {
        if (activeProcessId.get() == processId) {
            activeMuxCall.getAndSet(null)?.cancel()
            activeMuxJob.getAndSet(null)?.cancel()
            AppDownloadManager.cancelDownload()
            activeProcessId.compareAndSet(processId, null)
        }
    }

    fun openInYouTube(context: Context, videoId: String) {
        val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:" + videoId)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(appIntent) }.onFailure {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + videoId)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }

    fun shareVideo(context: Context, videoId: String, title: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, "Tonton video YouTube: " + title + "\nhttps://youtu.be/" + videoId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(Intent.createChooser(shareIntent, "Bagikan Video YouTube")) }
            .onFailure { Toast.makeText(context, "Gagal membagikan link: " + it.message, Toast.LENGTH_SHORT).show() }
    }
}


private fun Int.toCodecBufferFlags(): Int {
    var flags = 0
    if ((this and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
        flags = flags or android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        (this and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0
    ) {
        flags = flags or android.media.MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
    }
    return flags
}
