package dev.andikune.iottools

import android.content.Context
import dev.andikune.iottools.tools.common.DownloadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call
import java.util.concurrent.atomic.AtomicReference

internal data class UpdateApkUiState(
    val isDownloading: Boolean = false,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val bytesPerSecond: Long = 0L,
    val result: UpdateApkDownloadResult? = null,
    val errorMessage: String? = null
)

/**
 * Application-scoped updater state and job. It is deliberately independent
 * from any Compose screen lifecycle so navigation does not cancel an APK transfer.
 */
internal object UpdateApkDownloadController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(UpdateApkUiState())
    val state = mutableState.asStateFlow()

    private val activeCall = AtomicReference<Call?>(null)
    private var activeJob: Job? = null

    fun start(context: Context, url: String, version: String) {
        if (mutableState.value.isDownloading) return
        val appContext = context.applicationContext
        mutableState.value = UpdateApkUiState(isDownloading = true)
        try {
            DownloadService.start(appContext, "Pembaruan iD-Tools Dev14")
        } catch (error: Exception) {
            mutableState.value = UpdateApkUiState(
                errorMessage = "Layanan unduhan tidak dapat dimulai: ${error.message ?: "kesalahan tidak diketahui"}"
            )
            return
        }

        activeJob = scope.launch {
            try {
                val saved = UpdateApkDownloader.download(
                    context = appContext,
                    url = url,
                    version = version,
                    onCallCreated = { activeCall.set(it) }
                ) { progress ->
                    mutableState.value = mutableState.value.copy(
                        downloadedBytes = progress.downloadedBytes,
                        totalBytes = progress.totalBytes,
                        bytesPerSecond = progress.bytesPerSecond
                    )
                    val message = if (progress.totalBytes > 0L) {
                        "Mengunduh APK: ${formatBytes(progress.downloadedBytes)} / ${formatBytes(progress.totalBytes)}"
                    } else {
                        "Mengunduh APK: ${formatBytes(progress.downloadedBytes)}"
                    }
                    val percent = if (progress.totalBytes > 0L) {
                        ((progress.downloadedBytes * 100L) / progress.totalBytes).toInt().coerceIn(0, 100)
                    } else null
                    DownloadService.update(appContext, "Pembaruan iD-Tools Dev14", message, percent)
                }
                mutableState.value = mutableState.value.copy(
                    isDownloading = false,
                    result = saved,
                    errorMessage = null
                )
            } catch (cancelled: CancellationException) {
                mutableState.value = mutableState.value.copy(
                    isDownloading = false,
                    errorMessage = "Unduhan APK dibatalkan."
                )
            } catch (error: Exception) {
                mutableState.value = mutableState.value.copy(
                    isDownloading = false,
                    errorMessage = "Gagal mengunduh APK: ${error.message ?: "kesalahan tidak diketahui"}"
                )
            } finally {
                activeCall.set(null)
                activeJob = null
                DownloadService.finish(appContext)
            }
        }
    }

    fun cancel() {
        activeCall.getAndSet(null)?.cancel()
        activeJob?.cancel()
    }

    private fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val mb = bytes / (1024.0 * 1024.0)
        return when {
            mb >= 1024.0 -> String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
            mb >= 1.0 -> String.format(java.util.Locale.US, "%.1f MB", mb)
            else -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        }
    }
}
