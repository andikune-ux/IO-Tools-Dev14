package dev.andikune.iottools.tools.common

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class DownloadSource(val title: String, val folder: String)
private data class DownloadEntry(val uri: Uri, val name: String, val mime: String, val size: Long, val modified: Long)

private val downloadSources = listOf(
    DownloadSource("TikTok Downloader", "TikTok"),
    DownloadSource("Status WhatsApp", "SWhatsApp"),
    DownloadSource("YouTube Downloader", "YouTube"),
    DownloadSource("Instagram Reels", "Instagram"),
    DownloadSource("TeraBox Downloader", "TeraBox"),
    DownloadSource("UC Browser Downloader", "UC Browser"),
    DownloadSource("Facebook Downloader", "Facebook"),
    DownloadSource("X Downloader", "X"),
    DownloadSource("Telegram Downloader", "Telegram"),
    DownloadSource("Dokumen PDF", "PDF Tools"),
    DownloadSource("Lainnya", "Lainnya")
)

@Composable
fun GlobalDownloadManagerScreen() {
    val context = LocalContext.current
    var selectedSource by remember { mutableStateOf<DownloadSource?>(null) }
    var entries by remember { mutableStateOf<List<DownloadEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(selectedSource) {
        val source = selectedSource ?: return@LaunchedEffect
        loading = true
        entries = withContext(Dispatchers.IO) {
            val result = mutableListOf<DownloadEntry>()
            val collection = MediaStore.Files.getContentUri("external")
            val projection = arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.MIME_TYPE,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.DATE_MODIFIED
            )
            val relativePath = if (Build.VERSION.SDK_INT >= 29) MediaStore.MediaColumns.RELATIVE_PATH else null
            val selection = if (relativePath != null) "${relativePath} LIKE ?" else null
            val args = if (selection != null) arrayOf("%IO Tools/${source.folder}/%") else null
            runCatching {
                context.contentResolver.query(
                    collection, projection, selection, args,
                    "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = cursor.getString(nameCol) ?: "File"
                        val mime = cursor.getString(mimeCol) ?: "application/octet-stream"
                        val uri = ContentUris.withAppendedId(collection, id)
                        result += DownloadEntry(uri, name, mime, cursor.getLong(sizeCol), cursor.getLong(dateCol))
                    }
                }
            }
            result
        }
        loading = false
    }

    Column(Modifier.fillMaxSize().background(Color(0xFFF7F8FA)).padding(16.dp)) {
        if (selectedSource == null) {
            Text("Download Manager", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color(0xFF20242C))
            Spacer(Modifier.height(14.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(downloadSources) { source ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable { selectedSource = source },
                        color = Color.White, shape = RoundedCornerShape(10.dp),
                        tonalElevation = 1.dp
                    ) {
                        Text(source.title, modifier = Modifier.padding(horizontal = 14.dp, vertical = 15.dp),
                            fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Color(0xFF252A33))
                    }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { selectedSource = null }) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Kembali")
                }
                Text(selectedSource!!.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color(0xFF20242C))
            }
            Spacer(Modifier.height(8.dp))
            when {
                loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                entries.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Belum ada hasil unduhan", color = Color(0xFF777F8B), fontSize = 13.sp)
                }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    items(entries, key = { it.uri.toString() }) { entry ->
                        DownloadEntryRow(entry) {
                            val intent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(entry.uri, entry.mime)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            runCatching { context.startActivity(Intent.createChooser(intent, "Buka file")) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadEntryRow(entry: DownloadEntry, onOpen: () -> Unit) {
    val context = LocalContext.current
    val thumbnail by produceState<android.graphics.Bitmap?>(initialValue = null, entry.uri) {
        if (Build.VERSION.SDK_INT >= 29 && (entry.mime.startsWith("image/") || entry.mime.startsWith("video/"))) {
            value = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.loadThumbnail(entry.uri, android.util.Size(160, 120), null) }.getOrNull()
            }
        }
    }
    Surface(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        color = Color.White, shape = RoundedCornerShape(11.dp), tonalElevation = 1.dp) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(76.dp, 62.dp).background(Color(0xFFE9EDF2), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center) {
                if (thumbnail != null) Image(thumbnail!!.asImageBitmap(), contentDescription = entry.name,
                    modifier = Modifier.fillMaxSize())
                else Icon(
                    when {
                        entry.mime.startsWith("video/") -> Icons.Default.PlayCircle
                        entry.mime.startsWith("image/") -> Icons.Default.Image
                        else -> Icons.Default.InsertDriveFile
                    }, contentDescription = null, tint = Color(0xFF697586), modifier = Modifier.size(28.dp)
                )
                if (entry.mime.startsWith("video/")) Icon(Icons.Default.PlayCircle, contentDescription = "Putar",
                    tint = Color.White, modifier = Modifier.size(25.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF252A33), maxLines = 2)
                Spacer(Modifier.height(4.dp))
                Text("${entry.mime} • ${formatDownloadSize(entry.size)}",
                    fontSize = 10.sp, color = Color(0xFF77808D), maxLines = 1)
            }
            Icon(Icons.Default.OpenInNew, contentDescription = "Preview", tint = Color(0xFF77808D))
        }
    }
}

private fun formatDownloadSize(size: Long): String = when {
    size >= 1024L * 1024L * 1024L -> String.format("%.1f GB", size / (1024.0 * 1024.0 * 1024.0))
    size >= 1024L * 1024L -> String.format("%.1f MB", size / (1024.0 * 1024.0))
    size >= 1024L -> String.format("%.0f KB", size / 1024.0)
    else -> "$size B"
}
