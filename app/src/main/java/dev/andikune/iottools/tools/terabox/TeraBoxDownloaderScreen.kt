package dev.andikune.iottools.tools.terabox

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.andikune.iottools.tools.common.AppDownloadManager
import dev.andikune.iottools.tools.common.DownloadStatus
import dev.andikune.iottools.ui.components.CyberTextField
import dev.andikune.iottools.ui.components.DownloadProgressCard
import dev.andikune.iottools.ui.components.saveToolLinkHistory
import dev.andikune.iottools.ui.theme.AccentCyan
import dev.andikune.iottools.ui.theme.AccentEmerald
import dev.andikune.iottools.ui.theme.AccentRose
import dev.andikune.iottools.ui.theme.SlateBorder
import dev.andikune.iottools.ui.theme.SlateCanvas
import dev.andikune.iottools.ui.theme.SlateElevated
import dev.andikune.iottools.ui.theme.TextPrimary
import dev.andikune.iottools.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@Composable
fun TeraBoxDownloaderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<TeraBoxFile>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val downloadState by AppDownloadManager.downloadState.collectAsState()

    fun pasteLink() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
        if (pasted.isBlank()) Toast.makeText(context, "Clipboard kosong.", Toast.LENGTH_SHORT).show()
        else link = pasted.trim()
    }

    fun resolveLink() {
        if (!TeraBoxResolver.isSupportedUrl(link)) {
            error = "Masukkan link berbagi TeraBox yang valid."
            files = emptyList()
            return
        }
        scope.launch {
            loading = true
            error = null
            files = emptyList()
            val result = TeraBoxResolver.resolve(link)
            loading = false
            result.onSuccess { resolved ->
                files = resolved
                saveToolLinkHistory(context, "terabox", link, "${resolved.size} file ditemukan")
                Toast.makeText(context, "${resolved.size} file ditemukan.", Toast.LENGTH_SHORT).show()
            }.onFailure { failure ->
                error = failure.message ?: "Gagal membaca link TeraBox."
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(SlateCanvas).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Link, contentDescription = null, tint = AccentCyan)
                    Text(" TERABOX DOWNLOADER", color = TextPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge)
                }
                Text(
                    "Unduh file dari tautan berbagi publik tanpa login dan tanpa API Key.",
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = SlateElevated), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CyberTextField(
                        value = link,
                        onValueChange = { link = it; error = null },
                        modifier = Modifier.fillMaxWidth(),
                        label = "Link berbagi TeraBox",
                        placeholder = "https://www.terabox.com/s/...",
                        historyScope = "terabox",
                        historyTitle = "TeraBox"
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = ::pasteLink, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.ContentPaste, contentDescription = null)
                            Text(" Tempel")
                        }
                        Button(
                            onClick = ::resolveLink,
                            enabled = !loading,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color.Black)
                        ) {
                            if (loading) CircularProgressIndicator(Modifier.height(16.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, contentDescription = null)
                            Text(if (loading) " Memeriksa" else " Ambil File")
                        }
                    }
                    Text(
                        "Tidak mendukung file privat, link berkata sandi, CAPTCHA, atau penelusuran folder pada tahap ini.",
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                    error?.let { Text(it, color = AccentRose, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        item { DownloadProgressCard() }
        if (files.isNotEmpty()) {
            item {
                Text("FILE DITEMUKAN · ${files.size}", color = AccentEmerald, fontWeight = FontWeight.Bold)
            }
            items(files) { file ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = SlateElevated),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Folder, contentDescription = null, tint = AccentCyan)
                            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                Text(file.name, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${file.extension.uppercase()} · ${TeraBoxResolver.formatSize(file.sizeBytes)}",
                                    color = TextSecondary,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Button(
                            onClick = {
                                val safeBase = file.name.substringBeforeLast('.', file.name)
                                    .replace(Regex("[^A-Za-z0-9._ -]"), "_").take(90).ifBlank { "terabox_file" }
                                AppDownloadManager.startDownload(
                                    context = context,
                                    directUrl = file.directUrl,
                                    suggestedFileName = "$safeBase.${file.extension}",
                                    title = "TeraBox · ${file.name}",
                                    mimeType = file.mimeType,
                                    customHeaders = mapOf(
                                        "Referer" to "https://www.terabox.com/",
                                        "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
                                    )
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = AccentEmerald, contentColor = Color.Black)
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null)
                            Text(" Unduh File")
                        }
                    }
                }
            }
        }
    }
}
