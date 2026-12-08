package dev.andikune.iottools.tools.ucbrowser

import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.andikune.iottools.tools.common.AppDownloadManager
import dev.andikune.iottools.tools.common.DownloadStatus
import dev.andikune.iottools.ui.components.CyberTerminalHeader
import dev.andikune.iottools.ui.theme.SlateCanvas
import dev.andikune.iottools.ui.theme.SlateElevated
import dev.andikune.iottools.ui.theme.TextPrimary
import dev.andikune.iottools.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@Composable
fun UcBrowserDownloaderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val globalDownload by AppDownloadManager.downloadState.collectAsState()
    var link by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var isChecking by remember { mutableStateOf(false) }
    var checkedUrl by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    val isOwnDownload = globalDownload.title.startsWith("UC Browser ·")
    val isOwnActiveDownload = isOwnDownload && globalDownload.isDownloading
    val isOwnCompleted = isOwnDownload && globalDownload.status == DownloadStatus.COMPLETED
    val isOwnError = isOwnDownload && globalDownload.status == DownloadStatus.ERROR

    fun pasteLink() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val copied = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        if (copied.isBlank()) {
            Toast.makeText(context, "Clipboard kosong.", Toast.LENGTH_SHORT).show()
        } else {
            link = copied
            checkedUrl = null
            message = null
        }
    }

    fun checkAndDownload() {
        val normalized = UcBrowserDownloadService.normalizeDownloadUrl(link)
        if (normalized == null) {
            message = "Masukkan tautan HTTPS publik yang valid."
            return
        }
        isChecking = true
        message = "Memeriksa tautan dan memastikan server mengirim file..."
        checkedUrl = null
        scope.launch {
            val mime = UcBrowserDownloadService.mimeTypeForUrl(normalized)
            val result = AppDownloadManager.validateDirectFile(normalized, mime)
            isChecking = false
            result.onSuccess {
                checkedUrl = normalized
                message = "Tautan siap diunduh."
                val resolvedName = fileName.trim().ifBlank {
                    UcBrowserDownloadService.fileNameFromUrl(normalized)
                }
                AppDownloadManager.startDownload(
                    context = context,
                    directUrl = normalized,
                    suggestedFileName = resolvedName,
                    title = "UC Browser · $resolvedName",
                    mimeType = mime
                )
            }.onFailure { failure ->
                message = failure.message ?: "Tautan tidak dapat digunakan sebagai file unduhan."
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CyberTerminalHeader(
            title = "UC BROWSER DOWNLOADER",
            subtitle = "Unduh file dari tautan langsung dengan pengelola unduhan",
            statusText = if (isOwnActiveDownload) "DOWNLOADING" else "READY",
            statusColor = Color(0xFF9DCDBF)
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = SlateElevated)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Icon(
                        imageVector = Icons.Default.Link,
                        contentDescription = null,
                        tint = Color(0xFF9DCDBF)
                    )
                    Text(
                        text = "TAUTAN UNDUHAN",
                        modifier = Modifier.padding(start = 8.dp),
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedTextField(
                    value = link,
                    onValueChange = {
                        link = it
                        checkedUrl = null
                        message = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Tempel tautan HTTPS") },
                    placeholder = { Text("https://example.com/file.zip") },
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4
                )
                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Nama file (opsional)") },
                    placeholder = { Text("Otomatis dari tautan") },
                    singleLine = true
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TextButton(
                        onClick = { pasteLink() },
                        modifier = Modifier.weight(1f)
                    ) {
                        androidx.compose.material3.Icon(Icons.Default.ContentPaste, contentDescription = null)
                        Text(" Tempel")
                    }
                    Button(
                        onClick = { checkAndDownload() },
                        enabled = !isChecking && !isOwnActiveDownload && link.isNotBlank(),
                        modifier = Modifier.weight(1.25f)
                    ) {
                        if (isChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.height(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            androidx.compose.material3.Icon(Icons.Default.CloudDownload, contentDescription = null)
                            Text(" Unduh")
                        }
                    }
                }
                message?.let {
                    Text(
                        text = it,
                        color = if (checkedUrl != null) Color(0xFF9DCDBF) else TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        if (isOwnActiveDownload || isOwnCompleted || isOwnError) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = SlateElevated)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = when (globalDownload.status) {
                            DownloadStatus.CONNECTING -> "Menghubungkan ke server"
                            DownloadStatus.DOWNLOADING -> "Sedang mengunduh"
                            DownloadStatus.COMPLETED -> "Unduhan selesai"
                            DownloadStatus.ERROR -> "Unduhan gagal"
                            else -> "Status unduhan"
                        },
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = globalDownload.fileName,
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (globalDownload.indeterminate) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (isOwnActiveDownload) {
                        LinearProgressIndicator(
                            progress = { globalDownload.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (isOwnActiveDownload) {
                        Text(
                            text = "${globalDownload.progressPercent}% · ${globalDownload.bytesDownloadedFormatted} / ${globalDownload.totalBytesFormatted} · ${globalDownload.speedFormatted}",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    } else {
                        Text(
                            text = globalDownload.errorMessage ?: globalDownload.statusMessage,
                            color = if (isOwnError) MaterialTheme.colorScheme.error else TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }

        Text(
            text = "Catatan: tautan halaman berbagi yang meminta login, kode akses, atau proses khusus tidak selalu merupakan tautan file langsung. Tool ini memvalidasi file sebelum memulai unduhan dan tidak melewati autentikasi atau proteksi layanan.",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall
        )
    }
}
