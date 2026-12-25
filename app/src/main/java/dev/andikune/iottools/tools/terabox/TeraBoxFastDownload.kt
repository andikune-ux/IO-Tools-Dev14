package dev.andikune.iottools.tools.terabox

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaMuxer
import dev.andikune.iottools.tools.common.VideoDownloadHelper
import java.io.File
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * A FastDL link carries the encrypted (Base64) TeraBox HLS manifest in its
 * `data` query parameter. The website normally merges the HLS segments with
 * ffmpeg.wasm, which cannot run inside Android WebView because multithreaded
 * WebAssembly needs SharedArrayBuffer/cross-origin isolation. This resolver
 * performs the same job with the native HTTP client and media muxer instead.
 */
data class TeraBoxFastDlRequest(
    val fastDlUrl: String,
    val manifestUrl: String,
    val fileName: String
)

data class TeraBoxFastDlFile(
    val file: File,
    val fileName: String,
    val mimeType: String
)

internal data class TeraBoxHlsVariant(val bandwidth: Int, val url: String)

internal data class TeraBoxHlsByteRange(val length: Long, val offset: Long?)

internal data class TeraBoxHlsSegment(
    val url: String,
    val keyUrl: String? = null,
    val ivHex: String? = null,
    val byteRange: TeraBoxHlsByteRange? = null,
    val sequence: Long = 0L
)

internal data class TeraBoxHlsPlaylist(
    val variants: List<TeraBoxHlsVariant> = emptyList(),
    val segments: List<TeraBoxHlsSegment> = emptyList(),
    val mapUri: String? = null
)

object TeraBoxFastDownload {
    private const val FAST_DL_HOST = "fastdl.teradownloader.com"
    private const val TERAFILE_HOST = "play.terafile.workers.dev"
    private const val REFERER = "https://fastdl.teradownloader.com/"
    private const val ORIGIN = "https://fastdl.teradownloader.com"
    private const val MAX_FILE_BYTES = 1_500_000_000L
    private const val MAX_SEGMENTS = 2_000
    private const val SEGMENT_CONCURRENCY = 4
    private const val SEGMENT_RETRIES = 3

    /**
     * Indonesian ISPs often hijack DNS for `*.workers.dev` and point it at a
     * block page (for example 16.78.17.99), which makes the native downloader
     * time out even though the same host works in Chrome's secure DNS. Resolve
     * that host through DNS-over-HTTPS instead of the system resolver.
     */
    private val dohClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val dohCache = ConcurrentHashMap<String, List<InetAddress>>()

    private val mediaClient by lazy {
        VideoDownloadHelper.client.newBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    return if (hostname.endsWith(".workers.dev", ignoreCase = true) ||
                        hostname.equals("workers.dev", ignoreCase = true)
                    ) {
                        resolveWorkersHost(hostname)
                    } else {
                        VideoDownloadHelper.client.dns.lookup(hostname)
                    }
                }
            })
            .build()
    }

    private fun resolveWorkersHost(hostname: String): List<InetAddress> {
        dohCache[hostname]?.let { return it }
        val resolved = resolveWithDoh(hostname)
        if (resolved.isNotEmpty()) {
            dohCache[hostname] = resolved
            return resolved
        }
        val system = runCatching { VideoDownloadHelper.client.dns.lookup(hostname) }
            .getOrDefault(emptyList())
        val usable = system.filter {
            VideoDownloadHelper.isPublicAddress(it) && !isBlockPageAddress(it)
        }
        if (usable.isEmpty()) {
            throw UnknownHostException(
                "DNS $hostname dialihkan oleh operator. Aktifkan DNS privat/DoH atau VPN, lalu coba lagi."
            )
        }
        return usable
    }

    private fun isBlockPageAddress(address: InetAddress): Boolean {
        val host = address.hostAddress.orEmpty()
        return host.startsWith("16.78.17.") || host.startsWith("202.134.1.")
    }

    private fun resolveWithDoh(hostname: String): List<InetAddress> {
        val endpoints = listOf(
            "https://1.1.1.1/dns-query",
            "https://1.0.0.1/dns-query",
            "https://8.8.8.8/resolve",
            "https://8.8.4.4/resolve"
        )
        val encodedName = URLEncoder.encode(hostname, "UTF-8")
        for (endpoint in endpoints) {
            val addresses = runCatching {
                val request = Request.Builder()
                    .url("$endpoint?name=$encodedName&type=A")
                    .header("Accept", "application/dns-json")
                    .build()
                dohClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use emptyList<InetAddress>()
                    val body = response.body?.string().orEmpty()
                    val json = JSONObject(body)
                    if (json.optInt("Status", -1) != 0) return@use emptyList<InetAddress>()
                    val answers = json.optJSONArray("Answer") ?: return@use emptyList<InetAddress>()
                    buildList {
                        for (index in 0 until answers.length()) {
                            val answer = answers.optJSONObject(index) ?: continue
                            if (answer.optInt("type", 0) != 1) continue
                            val value = answer.optString("data")
                            if (value.isBlank()) continue
                            val address = runCatching { InetAddress.getByName(value) }.getOrNull()
                            if (address != null) add(address)
                        }
                    }
                }
            }.getOrDefault(emptyList())
            val publicAddresses = addresses.filter { VideoDownloadHelper.isPublicAddress(it) }
            if (publicAddresses.isNotEmpty()) return publicAddresses
        }
        return emptyList()
    }

    fun isFastDlUrl(raw: String): Boolean {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", true) &&
            uri.host.equals(FAST_DL_HOST, true) &&
            queryValue(uri, "data") != null
    }

    fun decodeFastDlUrl(raw: String): TeraBoxFastDlRequest? {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", true)) return null
        if (!uri.host.equals(FAST_DL_HOST, true)) return null
        val encoded = queryValue(uri, "data") ?: return null
        val manifest = decodeBase64(encoded) ?: return null
        val manifestUri = runCatching { URI(manifest) }.getOrNull() ?: return null
        if (!manifestUri.scheme.equals("https", true)) return null
        if (!manifestUri.host.equals(TERAFILE_HOST, true)) return null
        if (manifestUri.userInfo != null) return null
        val path = manifestUri.path.orEmpty().lowercase(Locale.ROOT)
        if (!path.endsWith(".vdo")) return null
        val fileName = decodeFileName(queryValue(uri, "filename")) ?: defaultFileName(manifestUri)
        return TeraBoxFastDlRequest(raw.trim(), manifest, fileName)
    }

    /**
     * Downloads the FastDL HLS manifest and every segment, then merges the
     * result into an MP4 (falling back to a concatenated MPEG-TS file when the
     * device media muxer cannot remux it).
     */
    suspend fun download(
        context: Context,
        request: TeraBoxFastDlRequest,
        onProgress: (downloadedBytes: Long, stage: String) -> Unit = { _, _ -> }
    ): Result<TeraBoxFastDlFile> = withContext(Dispatchers.IO) {
        val cacheRoot = File(context.cacheDir, "terabox-fastdl").apply { mkdirs() }
        // Drop leftovers from interrupted runs, but never touch a directory that
        // may still be feeding an in-flight save into the download manager.
        val staleBefore = System.currentTimeMillis() - 10 * 60_000L
        runCatching {
            cacheRoot.listFiles()?.forEach { leftover ->
                if (leftover.lastModified() < staleBefore) leftover.deleteRecursively()
            }
        }
        val workDir = File(cacheRoot, "run-${System.currentTimeMillis()}")
        try {
            workDir.mkdirs()

            onProgress(0L, "Mengambil informasi video dari server TeraBox…")
            var playlist = fetchPlaylist(request.manifestUrl)
                ?: error("Server TeraBox tidak mengirim playlist video yang valid.")
            if (playlist.segments.isEmpty() && playlist.variants.isNotEmpty()) {
                onProgress(0L, "Memilih kualitas video terbaik…")
                val best = playlist.variants.maxByOrNull { it.bandwidth } ?: error("Playlist video kosong.")
                playlist = fetchPlaylist(best.url) ?: error("Playlist segmen video tidak valid.")
            }
            val segments = playlist.segments
            if (segments.isEmpty()) error("Playlist video tidak berisi segmen yang bisa diunduh.")
            if (segments.size > MAX_SEGMENTS) error("Playlist video terlalu besar untuk diproses.")

            onProgress(0L, "Mengunduh ${segments.size} segmen video…")
            val parts = downloadSegments(segments, workDir) { downloaded ->
                onProgress(downloaded, "Mengunduh segmen video… ${formatBytes(downloaded)}")
            }
            val totalBytes = parts.sumOf { it.length() }
            if (totalBytes <= 0L) error("Segmen video kosong.")
            if (totalBytes > MAX_FILE_BYTES) error("Ukuran video melebihi batas 1,5 GB.")

            onProgress(totalBytes, "Menggabungkan segmen video…")
            val merged = File(workDir, "merged.bin")
            merged.outputStream().buffered().use { output ->
                parts.forEach { part ->
                    part.inputStream().use { input -> input.copyTo(output) }
                }
            }
            parts.forEach { it.delete() }
            if (merged.length() <= 0L) error("Hasil penggabungan segmen kosong.")

            val header = ByteArray(16)
            val headerSize = merged.inputStream().use { it.read(header) }
            val alreadyMp4 = headerSize >= 8 && String(header, 4, 4, Charsets.ISO_8859_1) == "ftyp"
            val mp4Name = ensureMp4Name(request.fileName)

            if (alreadyMp4) {
                val output = File(workDir, mp4Name)
                if (!merged.renameTo(output)) {
                    merged.copyTo(output, overwrite = true)
                    merged.delete()
                }
                onProgress(output.length(), "Unduhan native selesai.")
                return@withContext Result.success(TeraBoxFastDlFile(output, output.name, "video/mp4"))
            }

            onProgress(merged.length(), "Mengubah video ke format MP4…")
            val remuxed = File(workDir, mp4Name)
            if (remuxToMp4(merged, remuxed) && remuxed.length() > 0L) {
                merged.delete()
                onProgress(remuxed.length(), "Unduhan native selesai.")
                return@withContext Result.success(TeraBoxFastDlFile(remuxed, remuxed.name, "video/mp4"))
            }

            // Some devices lack an MPEG-TS extractor. Keep the merged stream
            // playable instead of failing the whole download.
            remuxed.delete()
            val tsName = request.fileName.substringBeforeLast('.', request.fileName) + ".ts"
            val tsFile = File(workDir, tsName)
            if (!merged.renameTo(tsFile)) {
                merged.copyTo(tsFile, overwrite = true)
                merged.delete()
            }
            onProgress(tsFile.length(), "Unduhan native selesai (format TS).")
            Result.success(TeraBoxFastDlFile(tsFile, tsFile.name, "application/octet-stream"))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            workDir.deleteRecursively()
            throw cancelled
        } catch (failure: Throwable) {
            workDir.deleteRecursively()
            Result.failure(failure)
        }
    }

    private fun fetchPlaylist(url: String): TeraBoxHlsPlaylist? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", VideoDownloadHelper.DEFAULT_USER_AGENT)
            .header("Accept", "application/vnd.apple.mpegurl,application/x-mpegURL,*/*")
            .header("Referer", REFERER)
            .header("Origin", ORIGIN)
            .build()
        mediaClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val snippet = runCatching { response.body?.string().orEmpty().take(180) }.getOrDefault("")
                error(
                    "Server TeraBox mengembalikan HTTP ${response.code}" +
                        if (snippet.isBlank()) "." else ": ${snippet.replace(Regex("\\s+"), " ")}."
                )
            }
            val text = response.body?.string().orEmpty()
            if (!text.trimStart().startsWith("#EXTM3U")) {
                val snippet = text.trim().replace(Regex("\\s+"), " ").take(200)
                error(
                    if (snippet.contains("expire", true) || snippet.contains("error_code", true)) {
                        "Link TeraBox sudah kedaluwarsa. Ulangi proses dari halaman TeraDownloader."
                    } else {
                        "Respons server bukan playlist video: $snippet"
                    }
                )
            }
            return parsePlaylist(text, url)
        }
    }

    private suspend fun downloadSegments(
        segments: List<TeraBoxHlsSegment>,
        workDir: File,
        onProgress: (Long) -> Unit
    ): List<File> = coroutineScope {
        val semaphore = Semaphore(SEGMENT_CONCURRENCY)
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val downloaded = AtomicLong()
        segments.mapIndexed { index, segment ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val key = segment.keyUrl?.let { keyUrl ->
                        keyCache.getOrPut(keyUrl) { fetchAesKey(keyUrl) }
                    }
                    val part = downloadSegment(segment, index, workDir, key)
                    onProgress(downloaded.addAndGet(part.length()))
                    part
                }
            }
        }.awaitAll()
    }

    private fun downloadSegment(
        segment: TeraBoxHlsSegment,
        index: Int,
        workDir: File,
        key: ByteArray?
    ): File {
        val part = File(workDir, "seg-${index.toString().padStart(4, '0')}.part")
        var lastError: Throwable? = null
        for (attempt in 1..SEGMENT_RETRIES) {
            try {
                val builder = Request.Builder()
                    .url(segment.url)
                    .header("User-Agent", VideoDownloadHelper.DEFAULT_USER_AGENT)
                    .header("Accept", "*/*")
                    .header("Referer", REFERER)
                    .header("Origin", ORIGIN)
                segment.byteRange?.let { range ->
                    val start = range.offset ?: 0L
                    builder.header("Range", "bytes=$start-${start + range.length - 1}")
                }
                mediaClient.newCall(builder.build()).execute().use { response ->
                    if (!response.isSuccessful) error("server mengembalikan HTTP ${response.code}")
                    val raw = response.body?.bytes() ?: error("respons segmen kosong")
                    if (raw.isEmpty()) error("segmen kosong")
                    if (isServerErrorPayload(raw)) {
                        error("link TeraBox sudah kedaluwarsa; ulangi dari halaman TeraDownloader")
                    }
                    val data = if (segment.keyUrl != null) {
                        requireNotNull(key) { "kunci enkripsi segmen tidak tersedia" }
                        decryptAes128(raw, key, segment.ivHex, segment.sequence)
                    } else {
                        raw
                    }
                    part.outputStream().buffered().use { it.write(data) }
                    return part
                }
            } catch (failure: Throwable) {
                lastError = failure
                if (attempt < SEGMENT_RETRIES) {
                    runCatching { Thread.sleep(400L * attempt) }
                }
            }
        }
        throw IllegalStateException(
            "Gagal mengunduh segmen ${index + 1}: ${lastError?.message ?: "kesalahan jaringan"}"
        )
    }

    private fun fetchAesKey(url: String): ByteArray {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", VideoDownloadHelper.DEFAULT_USER_AGENT)
            .header("Accept", "*/*")
            .header("Referer", REFERER)
            .header("Origin", ORIGIN)
            .build()
        mediaClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Kunci enkripsi video gagal diambil (HTTP ${response.code}).")
            val key = response.body?.bytes() ?: ByteArray(0)
            require(key.size == 16) { "Kunci enkripsi video tidak valid." }
            return key
        }
    }

    private fun isServerErrorPayload(bytes: ByteArray): Boolean {
        val prefix = String(bytes, 0, minOf(bytes.size, 320), Charsets.ISO_8859_1).trimStart()
        return prefix.startsWith("{") && (prefix.contains("error_code") || prefix.contains("error_msg"))
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, ivHex: String?, sequence: Long): ByteArray {
        require(key.size == 16) { "Kunci AES-128 tidak valid." }
        val iv = if (!ivHex.isNullOrBlank()) {
            hexToBytes(ivHex).also { require(it.size == 16) { "IV AES tidak valid." } }
        } else {
            ByteArray(16).also { buffer ->
                var value = sequence
                for (i in 15 downTo 0) {
                    buffer[i] = (value and 0xff).toByte()
                    value = value ushr 8
                }
            }
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun remuxToMp4(input: File, output: File): Boolean {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var started = false
        return try {
            extractor.setDataSource(input.absolutePath)
            if (extractor.trackCount <= 0) return false
            val activeMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = activeMuxer
            val trackMap = LinkedHashMap<Int, Int>()
            for (track in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(track)
                val mime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                extractor.selectTrack(track)
                trackMap[track] = activeMuxer.addTrack(format)
            }
            if (trackMap.isEmpty()) return false
            activeMuxer.start()
            started = true
            val buffer = java.nio.ByteBuffer.allocateDirect(1 shl 20)
            val info = MediaCodec.BufferInfo()
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) break
                val outTrack = trackMap[extractor.sampleTrackIndex]
                if (outTrack == null) {
                    extractor.advance()
                    continue
                }
                info.offset = 0
                info.size = size
                info.presentationTimeUs = extractor.sampleTime
                val sampleFlags = extractor.sampleFlags
                // MediaExtractor and MediaCodec use different flag contracts.
                // Encrypted samples cannot be safely remuxed without their crypto metadata.
                if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) return false
                var codecFlags = 0
                if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
                }
                if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
                    if (android.os.Build.VERSION.SDK_INT < 26) return false
                    codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
                }
                info.flags = codecFlags
                activeMuxer.writeSampleData(outTrack, buffer, info)
                extractor.advance()
            }
            activeMuxer.stop()
            started = false
            output.length() > 0L
        } catch (_: Throwable) {
            false
        } finally {
            if (started) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            if (output.length() <= 0L) output.delete()
        }
    }

    private fun queryValue(uri: URI, key: String): String? =
        uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { part ->
            if (!part.substringBefore('=').equals(key, true)) return@firstNotNullOfOrNull null
            val value = part.substringAfter('=', "")
            runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }?.takeIf { it.isNotBlank() }

    private fun decodeBase64(encoded: String): String? {
        val normalized = encoded.trim()
            .replace(' ', '+')
            .replace("\n", "")
            .replace("\r", "")
        return sequenceOf(Base64.getDecoder(), Base64.getUrlDecoder())
            .mapNotNull { decoder ->
                runCatching { String(decoder.decode(normalized), Charsets.UTF_8).trim() }.getOrNull()
            }
            .firstOrNull { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    private fun decodeFileName(raw: String?): String? {
        var value = raw?.takeIf { it.isNotBlank() } ?: return null
        repeat(3) {
            value = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
        }
        value = value.substringAfterLast('/').substringAfterLast('\\').trim()
        if (value.isBlank() || value.length > 180) return null
        val cleaned = value.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.')
        return cleaned.ifBlank { null }
    }

    private fun defaultFileName(manifest: URI): String {
        val candidate = manifest.path.orEmpty().substringAfterLast('/').substringBeforeLast('.')
        val safe = candidate.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim('_', '.', ' ')
        return if (safe.length in 3..80) "$safe.mp4" else "terabox_file.mp4"
    }

    private fun ensureMp4Name(name: String): String {
        val base = name.substringBeforeLast('.', name).ifBlank { "terabox_file" }
        return "$base.mp4"
    }

    private fun hexToBytes(value: String): ByteArray {
        val clean = value.removePrefix("0x").removePrefix("0X")
        require(clean.length % 2 == 0) { "Nilai hex tidak valid." }
        return ByteArray(clean.length / 2) { index ->
            clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return when {
            mb >= 1024.0 -> String.format(Locale.ROOT, "%.2f GB", mb / 1024.0)
            mb >= 1.0 -> String.format(Locale.ROOT, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.ROOT, "%.0f KB", kb)
            else -> "$bytes B"
        }
    }

    internal fun parsePlaylist(text: String, baseUrl: String): TeraBoxHlsPlaylist? {
        if (!text.contains("#EXTM3U")) return null
        val variants = mutableListOf<TeraBoxHlsVariant>()
        val segments = mutableListOf<TeraBoxHlsSegment>()
        var keyUrl: String? = null
        var ivHex: String? = null
        var mapUri: String? = null
        var pendingRange: TeraBoxHlsByteRange? = null
        var pendingBandwidth: Int? = null
        var mediaSequence = 0L
        var segmentIndex = 0L

        text.lineSequence().map { it.trim() }.forEach { line ->
            when {
                line.isBlank() -> Unit
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(':').trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    pendingBandwidth = Regex("BANDWIDTH=(\\d+)", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("METHOD=([^,\\s]+)", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
                    if (method == "AES-128") {
                        val uri = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.get(1)
                            ?: Regex("URI=([^,\\s]+)").find(line)?.groupValues?.get(1)
                        keyUrl = uri?.let { resolveUrl(baseUrl, it) }
                        ivHex = Regex("IV=0x([0-9A-Fa-f]+)").find(line)?.groupValues?.get(1)
                    } else if (method == "NONE") {
                        keyUrl = null
                        ivHex = null
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val uri = Regex("URI=\"([^\"]+)\"").find(line)?.groupValues?.get(1)
                        ?: Regex("URI=([^,\\s]+)").find(line)?.groupValues?.get(1)
                    mapUri = uri?.let { resolveUrl(baseUrl, it) }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val value = line.substringAfter(':')
                    val length = value.substringBefore('@').trim().toLongOrNull()
                    val offset = value.substringAfter('@', "").trim().toLongOrNull()
                    pendingRange = length?.let { TeraBoxHlsByteRange(it, offset) }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val bandwidth = pendingBandwidth
                    if (bandwidth != null) {
                        variants.add(TeraBoxHlsVariant(bandwidth, resolveUrl(baseUrl, line)))
                        pendingBandwidth = null
                    } else {
                        segments.add(
                            TeraBoxHlsSegment(
                                url = resolveUrl(baseUrl, line),
                                keyUrl = keyUrl,
                                ivHex = ivHex,
                                byteRange = pendingRange,
                                sequence = mediaSequence + segmentIndex
                            )
                        )
                        pendingRange = null
                        segmentIndex += 1
                    }
                }
            }
        }
        return TeraBoxHlsPlaylist(variants, segments, mapUri)
    }

    internal fun resolveUrl(baseUrl: String, reference: String): String = runCatching {
        URI(baseUrl).resolve(reference.trim()).toString()
    }.getOrElse { reference }
}
