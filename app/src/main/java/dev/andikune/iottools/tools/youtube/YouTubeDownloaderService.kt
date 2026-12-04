package dev.andikune.iottools.tools.youtube

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import dev.andikune.iottools.tools.common.AppDownloadManager
import dev.andikune.iottools.tools.common.DownloadStatus
import dev.andikune.iottools.tools.common.MediaStoreSaver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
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
    val mimeType: String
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

                // Audio remains in its original container; no MP3 conversion.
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
            approximateSize = stream.itagItem?.contentLength?.takeIf { it > 0L }?.let(::formatExactSize)\n                ?: estimateSize(stream.bitrate, durationSeconds),
            directUrl = directUrl,
            mimeType = mimeType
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
            approximateSize = stream.itagItem?.contentLength?.takeIf { it > 0L }?.let(::formatExactSize)\n                ?: estimateSize(bitrate, durationSeconds),
            directUrl = directUrl,
            mimeType = mimeType
        )
    }

    private fun formatExactSize(bytes: Long): String {\n        val mb = bytes / (1024.0 * 1024.0)\n        return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)\n        else String.format(java.util.Locale.US, "%.1f MB", mb)\n    }\n\n    private fun estimateSize(bitrate: Int, durationSeconds: Long): String {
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
        onFinished: (String, Result<Uri>) -> Unit = { _, _ -> }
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
        onStarted(processId)

        AppDownloadManager.resetState()
        AppDownloadManager.startDownload(
            context = context,
            directUrl = format.directUrl,
            suggestedFileName = safeTitle + "." + format.ext,
            title = videoTitle,
            mimeType = format.mimeType,
            customHeaders = mapOf("Referer" to "https://www.youtube.com/")
        )

        callbackScope.launch {
            val terminal = AppDownloadManager.downloadState
                .onEach { state ->
                    if (activeProcessId.get() == processId) {
                        onProgress(if (state.indeterminate) -1f else state.progressPercent.toFloat(), -1L)
                    }
                }
                .first { state ->
                    state.status == DownloadStatus.COMPLETED ||
                        state.status == DownloadStatus.ERROR ||
                        (state.status == DownloadStatus.IDLE && !state.isDownloading)
                }

            if (activeProcessId.compareAndSet(processId, null)) {
                val outcome = if (terminal.status == DownloadStatus.COMPLETED && terminal.downloadedUri != null) {
                    Result.success(terminal.downloadedUri)
                } else {
                    Result.failure(IllegalStateException(
                        terminal.errorMessage ?: terminal.statusMessage.ifBlank { "Unduhan dibatalkan." }
                    ))
                }
                onFinished(processId, outcome)
            }
        }
        return processId
    }

    fun cancelDownload(processId: String) {
        if (activeProcessId.get() == processId) AppDownloadManager.cancelDownload()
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
