package dev.andikune.iottools.tools.terabox

import android.content.Context
import android.util.Base64
import android.webkit.JavascriptInterface
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Receives a Blob from the resolver page in bounded Base64 chunks.
 * The browser never has to serialize the entire media file into one JS string.
 */
internal class TeraBoxBlobBridge(
    context: Context,
    private val onBegin: (String, String, Long) -> Unit = { _, _, _ -> },
    private val onProgress: (String, Long, Long) -> Unit = { _, _, _ -> },
    private val onFailure: (String, String) -> Unit = { _, _ -> }
) {
    private val cacheDir = File(context.cacheDir, "terabox-resolver").apply { mkdirs() }
    private val sequence = AtomicLong()
    private var output: FileOutputStream? = null
    private var writingFile: File? = null
    @Volatile var completedFile: File? = null
        private set
    @Volatile var fileName: String = "terabox_file"
        private set
    @Volatile var mimeType: String = "application/octet-stream"
        private set
    @Volatile var expectedSize: Long = -1L
        private set
    @Volatile var failure: String? = null
        private set

    @Synchronized
    @JavascriptInterface
    fun begin(name: String?, mime: String?, size: String?): Boolean {
        return try {
            output?.close()
            writingFile?.delete()
            completedFile?.delete()
            fileName = name.orEmpty().take(180).ifBlank { "terabox_file" }
            mimeType = mime.orEmpty().substringBefore(';').take(100).ifBlank { "application/octet-stream" }
            expectedSize = size?.toLongOrNull()?.coerceAtLeast(-1L) ?: -1L
            if (expectedSize > 1_073_741_824L) throw IllegalArgumentException("Ukuran Blob melebihi batas 1 GB.")
            val file = File(cacheDir, "blob_${sequence.incrementAndGet()}.part")
            output = FileOutputStream(file)
            writingFile = file
            completedFile = null
            failure = null
            onBegin(fileName, mimeType, expectedSize)
            true
        } catch (error: Exception) {
            failure = error.message ?: "Gagal menyiapkan file sementara."
            onFailure(fileName, failure.orEmpty())
            false
        }
    }

    @Synchronized
    @JavascriptInterface
    fun append(chunkBase64: String?): Boolean {
        return try {
            val stream = output ?: return false
            val encoded = chunkBase64.orEmpty()
            if (encoded.length > 100_000) throw IllegalArgumentException("Potongan data terlalu besar.")
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            val currentLength = writingFile?.length() ?: 0L
            if (currentLength + bytes.size > 1_073_741_824L ||
                (expectedSize >= 0L && currentLength + bytes.size > expectedSize)
            ) throw IllegalArgumentException("Ukuran data Blob melebihi ukuran yang dilaporkan.")
            stream.write(bytes)
            onProgress(fileName, currentLength + bytes.size, expectedSize)
            true
        } catch (error: Exception) {
            failure = error.message ?: "Gagal menerima potongan file."
            onFailure(fileName, failure.orEmpty())
            false
        }
    }

    @Synchronized
    @JavascriptInterface
    fun finish(): Boolean {
        return try {
            val stream = output ?: return false
            stream.flush()
            stream.fd.sync()
            stream.close()
            output = null
            val file = writingFile ?: return false
            if (!file.isFile || file.length() <= 0L) throw IllegalStateException("Hasil Blob kosong.")
            if (expectedSize >= 0L && file.length() != expectedSize) {
                throw IllegalStateException("Transfer Blob tidak lengkap: ${file.length()} dari $expectedSize byte.")
            }
            completedFile = file
            writingFile = null
            onProgress(fileName, file.length(), file.length())
            true
        } catch (error: Exception) {
            failure = error.message ?: "Gagal menyelesaikan file Blob."
            onFailure(fileName, failure.orEmpty())
            runCatching { output?.close() }
            output = null
            writingFile?.delete()
            writingFile = null
            false
        }
    }

    @Synchronized
    @JavascriptInterface
    fun fail(message: String?) {
        failure = message?.take(500)?.ifBlank { null } ?: "JavaScript gagal mengambil Blob unduhan."
        onFailure(fileName, failure.orEmpty())
        runCatching { output?.close() }
        output = null
        writingFile?.delete()
        writingFile = null
    }

    private val networkDiagnostics = ArrayDeque<String>()

    @Synchronized
    @JavascriptInterface
    fun recordNetworkDiagnostic(kind: String?, method: String?, safeUrl: String?, status: String?, detail: String?) {
        val cleanUrl = safeUrl.orEmpty().take(220).replace(Regex("[?#].*$"), "")
        val cleanDetail = detail.orEmpty().take(420)
            .replace(Regex("(?i)(authorization|cookie|set-cookie|token|access_token|refresh_token|password|passwd|api[_-]?key)(\\s*[:=]\\s*)[^,;\\s]+"), "$1$2[redacted]")
            .replace(Regex("(?i)bearer\\s+[A-Za-z0-9._~-]+"), "Bearer [redacted]")
        val suffix = if (cleanDetail.isBlank()) "" else " · " + cleanDetail
        val line = "[" + kind.orEmpty().take(24) + "] " + method.orEmpty().take(12) + " " + cleanUrl + " · HTTP " + status.orEmpty().take(8) + suffix
        synchronized(networkDiagnostics) {
            if (networkDiagnostics.size >= 12) networkDiagnostics.removeFirst()
            networkDiagnostics.addLast(line.take(700))
        }
    }

    @Synchronized
    fun networkDiagnosticSnapshot(): String = synchronized(networkDiagnostics) { networkDiagnostics.joinToString("\\n") }

    @Synchronized
    fun close() {
        runCatching { output?.close() }
        output = null
        writingFile?.delete()
        writingFile = null
    }
}
