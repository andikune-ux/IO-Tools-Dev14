package dev.andikune.iottools

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import dev.andikune.iottools.tools.common.StorageAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

internal data class UpdateApkProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long
)

internal data class UpdateApkDownloadResult(
    val uri: Uri,
    val file: File?,
    val displayPath: String,
    val version: String
)

internal object UpdateApkDownloader {
    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    suspend fun download(
        context: Context,
        url: String,
        version: String,
        onCallCreated: (Call) -> Unit,
        onProgress: suspend (UpdateApkProgress) -> Unit
    ): UpdateApkDownloadResult = withContext(Dispatchers.IO) {
        require(isTrustedInitialUrl(url)) { "URL APK pembaruan tidak valid." }
        val workDir = File(context.cacheDir, "update-apk").apply {
            if (!exists() && !mkdirs()) error("Tidak dapat membuat folder sementara unduhan.")
        }
        val temp = File(workDir, "IDTools_${safeVersion(version)}.apk.part")
        temp.delete()

        try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/vnd.android.package-archive,application/octet-stream;q=0.9,*/*;q=0.8")
                .header("User-Agent", "iD-Tools-Dev14-Updater")
                .build()
            val call = client.newCall(request)
            onCallCreated(call)

            call.execute().use { response ->
                require(response.isSuccessful) { "Server APK mengembalikan HTTP ${response.code}." }
                require(isTrustedFinalUrl(response.request.url.host)) {
                    "Server mengalihkan unduhan ke host yang tidak diizinkan."
                }
                val body = response.body ?: error("Server tidak mengirim file APK.")
                val mime = response.header("Content-Type").orEmpty().substringBefore(';').lowercase()
                require(mime != "text/html" && !mime.contains("json")) {
                    "Server mengembalikan halaman error, bukan file APK."
                }

                val total = body.contentLength()
                var received = 0L
                var sampleBytes = 0L
                var lastSample = System.currentTimeMillis()
                FileOutputStream(temp).buffered().use { output ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0) continue
                            output.write(buffer, 0, count)
                            received += count
                            sampleBytes += count
                            val now = System.currentTimeMillis()
                            if (now - lastSample >= 400L) {
                                val elapsed = (now - lastSample).coerceAtLeast(1L)
                                val speed = sampleBytes * 1000L / elapsed
                                lastSample = now
                                sampleBytes = 0L
                                withContext(Dispatchers.Main.immediate) {
                                    onProgress(UpdateApkProgress(received, total, speed))
                                }
                            }
                        }
                    }
                    output.flush()
                }
                require(received > 0L) { "Server tidak mengirim data APK." }
                require(total <= 0L || received == total) {
                    "Unduhan APK tidak lengkap: ${formatBytes(received)} dari ${formatBytes(total)}."
                }
                withContext(Dispatchers.Main.immediate) {
                    onProgress(UpdateApkProgress(received, total, 0L))
                }
            }

            validateApk(context, temp, version)
            publishApk(context, temp, version)
        } finally {
            temp.delete()
        }
    }

    private fun publishApk(context: Context, source: File, version: String): UpdateApkDownloadResult {
        val fileName = "IDTools_${safeVersion(version)}.apk"
        if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "IO Tools/Pembaruan Aplikasi")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val uri = context.contentResolver.insert(collection, values)
                ?: error("Android tidak dapat membuat file di IO Tools/Pembaruan Aplikasi.")
            try {
                context.contentResolver.openOutputStream(uri)?.use { output ->
                    source.inputStream().use { it.copyTo(output, 64 * 1024) }
                } ?: error("Tidak dapat membuka file tujuan APK.")
                val completed = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                check(context.contentResolver.update(uri, completed, null, null) > 0) {
                    "APK gagal dipublikasikan ke penyimpanan."
                }
                return UpdateApkDownloadResult(uri, null, "Penyimpanan Internal/IO Tools/Pembaruan Aplikasi/$fileName", version)
            } catch (error: Throwable) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        }

        val directory = StorageAccess.updateDirectory()
        if (!directory.exists() && !directory.mkdirs()) {
            error("Tidak dapat membuat folder IO Tools/Pembaruan Aplikasi.")
        }
        check(directory.isDirectory) { "Lokasi Pembaruan Aplikasi bukan folder." }
        val target = File(directory, fileName)
        val partial = File(directory, "$fileName.part")
        partial.delete()
        source.copyTo(partial, overwrite = true)
        if (target.exists() && !target.delete()) {
            partial.delete()
            error("APK versi sebelumnya tidak dapat diganti.")
        }
        if (!partial.renameTo(target)) {
            partial.delete()
            error("Gagal menyimpan APK ke folder Pembaruan Aplikasi.")
        }
        return UpdateApkDownloadResult(
            Uri.fromFile(target),
            target,
            "Penyimpanan Internal/IO Tools/Pembaruan Aplikasi/$fileName",
            version
        )
    }

    private fun validateApk(context: Context, file: File, expectedVersion: String) {
        require(file.isFile && file.length() > 0L) { "File APK kosong." }
        ZipFile(file).use { zip ->
            require(zip.getEntry("AndroidManifest.xml") != null && zip.getEntry("classes.dex") != null) {
                "Struktur file tidak valid sebagai APK Android."
            }
        }
        @Suppress("DEPRECATION")
        val archive = context.packageManager.getPackageArchiveInfo(
            file.absolutePath,
            PackageManager.GET_SIGNING_CERTIFICATES
        ) ?: error("APK tidak dapat dibaca atau tanda tangannya tidak valid.")
        require(archive.packageName == context.packageName) {
            "APK berasal dari aplikasi lain (${archive.packageName})."
        }
        val actualVersion = archive.versionName.orEmpty().removePrefix("v").removePrefix("V")
        val wantedVersion = expectedVersion.removePrefix("v").removePrefix("V")
        require(actualVersion == wantedVersion || wantedVersion.startsWith("$actualVersion-")) {
            "Versi APK tidak cocok. Diharapkan $wantedVersion, diterima $actualVersion."
        }
    }

    private fun isTrustedInitialUrl(raw: String): Boolean = runCatching {
        val url = java.net.URL(raw)
        url.protocol == "https" && url.host.equals("github.com", true) &&
            url.path.startsWith("/andikune-ux/IO-Tools-Dev14/releases/download/")
    }.getOrDefault(false)

    private fun isTrustedFinalUrl(host: String): Boolean {
        val allowed = setOf(
            "github.com",
            "release-assets.githubusercontent.com",
            "objects.githubusercontent.com",
            "github-releases.githubusercontent.com"
        )
        return host.lowercase() in allowed
    }

    private fun safeVersion(version: String): String =
        version.replace("[^a-zA-Z0-9._-]".toRegex(), "_")

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
        else if (mb >= 1.0) String.format(java.util.Locale.US, "%.1f MB", mb)
        else String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    }
}
