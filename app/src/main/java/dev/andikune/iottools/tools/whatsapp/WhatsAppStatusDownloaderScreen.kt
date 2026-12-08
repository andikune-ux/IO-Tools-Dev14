package dev.andikune.iottools.tools.whatsapp

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import android.widget.Toast
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.viewinterop.AndroidView
import androidx.documentfile.provider.DocumentFile
import coil.compose.AsyncImage
import dev.andikune.iottools.tools.common.MediaStoreSaver
import dev.andikune.iottools.tools.common.DownloadService
import dev.andikune.iottools.ui.components.CyberActionButtonLabel
import dev.andikune.iottools.ui.components.toolkitActionButtonColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.Locale

private enum class WaVariant(val label: String, val preferenceKey: String) {
    PERSONAL("WhatsApp", "wa_status_personal_tree"),
    BUSINESS("WhatsApp Business", "wa_status_business_tree")
}

private data class WaStatusFile(val uri: Uri, val name: String, val mime: String, val size: Long)

private fun defaultMediaTreeUri(variant: WaVariant): Uri {
    val relativePath = when (variant) {
        WaVariant.PERSONAL -> "Android/media/com.whatsapp/WhatsApp/Media"
        WaVariant.BUSINESS -> "Android/media/com.whatsapp.w4b/WhatsApp Business/Media"
    }
    return DocumentsContract.buildTreeDocumentUri(
        "com.android.externalstorage.documents",
        "primary:$relativePath"
    )
}

private fun isDirectStatusesTree(uri: Uri): Boolean = runCatching {
    DocumentsContract.getTreeDocumentId(uri).endsWith("/.Statuses", ignoreCase = true)
}.getOrDefault(false)

@Composable
fun WhatsAppStatusDownloaderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("wa_status_downloader", 0) }
    var variant by rememberSaveable {
        mutableStateOf(
            prefs.getString("wa_status_selected_variant", WaVariant.PERSONAL.name)
                ?.let { saved -> runCatching { WaVariant.valueOf(saved) }.getOrDefault(WaVariant.PERSONAL) }
                ?: WaVariant.PERSONAL
        )
    }
    var mediaFolder by remember(variant) {
        mutableStateOf(prefs.getString(variant.preferenceKey, null)?.let(Uri::parse)?.takeUnless { saved ->
            if (isDirectStatusesTree(saved)) {
                prefs.edit().remove(variant.preferenceKey).apply()
                true
            } else false
        })
    }
    var statuses by remember { mutableStateOf<List<WaStatusFile>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var loading by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<WaStatusFile?>(null) }
    var message by remember { mutableStateOf("Pilih folder Media WhatsApp. Aplikasi akan membaca .Statuses di dalamnya.") }

    fun loadStatuses(uri: Uri?) {
        loading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val selectedFolder = uri?.let { DocumentFile.fromTreeUri(context, it) }
                        ?: throw IllegalStateException("Pilih folder Media WhatsApp.")
                    if (selectedFolder.name == ".Statuses") {
                        throw IllegalStateException("Pilih folder Media WhatsApp, bukan .Statuses. Aplikasi akan membuka .Statuses secara otomatis.")
                    }
                    val statusDir = selectedFolder.findFile(".Statuses")
                        ?: throw IllegalStateException("Folder .Statuses tidak ditemukan di dalam folder yang dipilih. Pilih folder Media WhatsApp.")
                    statusDir.listFiles().filter { file ->
                        file.isFile && (file.type?.startsWith("image/") == true || file.type?.startsWith("video/") == true)
                    }.mapNotNull { file ->
                        val type = file.type ?: return@mapNotNull null
                        WaStatusFile(file.uri, file.name ?: "status", type, file.length())
                    }.sortedByDescending { it.name.lowercase(Locale.ROOT) }
                }
            }
            result.onSuccess { files ->
                statuses = files
                selected = emptySet()
                message = if (files.isEmpty()) "Belum ada foto atau video Status yang tersedia di folder lokal." else "${files.size} Status ditemukan."
            }.onFailure { message = it.message ?: "Gagal membaca folder Status." }
            loading = false
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val pickedFolder = DocumentFile.fromTreeUri(context, uri)
            if (pickedFolder?.name == ".Statuses" || isDirectStatusesTree(uri)) {
                message = "Folder .Statuses tidak dipilih langsung. Pilih folder Media WhatsApp agar pembacaan Story kompatibel."
            } else {
                val permissionSaved = runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }.isSuccess
                if (permissionSaved) {
                    mediaFolder = uri
                    prefs.edit().putString(variant.preferenceKey, uri.toString()).apply()
                    loadStatuses(uri)
                } else {
                    message = "Izin akses folder tidak berhasil disimpan. Pilih folder Media WhatsApp sekali lagi."
                }
            }
        } else {
            message = "Pemilihan folder dibatalkan. Gunakan tombol Pilih folder Media untuk mencoba lagi."
        }
    }

    LaunchedEffect(variant) {
        val savedUri = prefs.getString(variant.preferenceKey, null)?.let(Uri::parse)
        val hasPersistedPermission = savedUri != null &&
            !isDirectStatusesTree(savedUri) &&
            context.contentResolver.persistedUriPermissions.any { permission ->
                permission.uri == savedUri && permission.isReadPermission
            }

        if (hasPersistedPermission && savedUri != null) {
            mediaFolder = savedUri
            loadStatuses(savedUri)
        } else {
            if (savedUri != null) {
                prefs.edit().remove(variant.preferenceKey).apply()
            }
            mediaFolder = null
            statuses = emptyList()
            selected = emptySet()
            message = "Membuka folder Media ${variant.label}. Pilih folder tersebut untuk menyimpan izin akses."
            folderPicker.launch(defaultMediaTreeUri(variant))
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Status WA", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Pilih foto atau video Status untuk dilihat dan diunduh.", style = MaterialTheme.typography.bodyMedium)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            WaVariant.values().forEachIndexed { index, item ->
                SegmentedButton(
                    selected = variant == item,
                    onClick = {
                        variant = item
                        prefs.edit().putString("wa_status_selected_variant", item.name).apply()
                        mediaFolder = prefs.getString(item.preferenceKey, null)?.let(Uri::parse)
                        statuses = emptyList()
                        selected = emptySet()
                        preview = null
                        message = "Membuka folder Media ${item.label}."
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, WaVariant.values().size)
                ) { Text(item.label) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { folderPicker.launch(mediaFolder ?: defaultMediaTreeUri(variant)) }) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                CyberActionButtonLabel(if (mediaFolder == null) "Pilih folder Media" else "Ganti folder")
            }
            IconButton(onClick = { loadStatuses(mediaFolder) }, enabled = mediaFolder != null && !loading) {
                Icon(Icons.Default.Refresh, contentDescription = "Muat ulang")
            }
        }
        Text(message, style = MaterialTheme.typography.bodySmall)
        if (statuses.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} dipilih dari ${statuses.size}", fontWeight = FontWeight.SemiBold)
                TextButton(onClick = {
                    selected = if (selected.size == statuses.size) emptySet() else statuses.map { it.uri.toString() }.toSet()
                }) { CyberActionButtonLabel(if (selected.size == statuses.size) "Batal pilih" else "Pilih semua") }
            }
        }
        if (loading && statuses.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (statuses.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("Belum ada media untuk ditampilkan.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                items(statuses, key = { it.uri.toString() }) { item ->
                    val key = item.uri.toString()
                    val isVideo = item.mime.startsWith("video/")
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Column {
                            Box(
                                Modifier.fillMaxWidth().aspectRatio(0.78f)
                                    .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { preview = item },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isVideo) {
                                    VideoStatusThumbnail(item = item)
                                } else {
                                    AsyncImage(
                                        model = item.uri,
                                        contentDescription = item.name,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop
                                    )
                                }
                                Surface(
                                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(34.dp)
                                        .clickable {
                                            selected = if (key in selected) selected - key else selected + key
                                        },
                                    shape = RoundedCornerShape(50),
                                    color = if (key in selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        if (key in selected) Icon(Icons.Default.CheckCircle, contentDescription = "Dipilih", tint = MaterialTheme.colorScheme.onPrimary)
                                        else Checkbox(checked = false, onCheckedChange = { selected = selected + key }, modifier = Modifier.size(32.dp))
                                    }
                                }
                            }
                            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp)) {
                                Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                Text(if (isVideo) "Video" else "Foto", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
        Button(
            onClick = {
                val chosen = statuses.filter { it.uri.toString() in selected }
                if (chosen.isNotEmpty()) {
                    loading = true
                    try {
                        DownloadService.start(context, "WhatsApp: Menyimpan ${chosen.size} Status")
                    } catch (error: Exception) {
                        loading = false
                        Toast.makeText(context, "Layanan unduhan gagal dimulai: ${error.message}", Toast.LENGTH_LONG).show()
                        return@Button
                    }
                    CoroutineScope(Dispatchers.IO).launch {
                        var saved = 0
                        try {
                            chosen.forEachIndexed { index, item ->
                                DownloadService.update(context, "WhatsApp: Menyimpan Status", "Status ${index + 1} dari ${chosen.size}", ((index * 100) / chosen.size.coerceAtLeast(1)))
                                val ext = item.name.substringAfterLast('.', if (item.mime.startsWith("video/")) "mp4" else "jpg")
                                val safeName = MediaStoreSaver.sanitizeFileName(item.name, "status.$ext")
                                val input = runCatching { context.contentResolver.openInputStream(item.uri) }.getOrNull()
                                if (input != null && MediaStoreSaver.saveStream(context, safeName, item.mime, input, "IO-Tools/WhatsApp Status") != null) saved++
                            }
                            withContext(Dispatchers.Main) {
                                message = "$saved dari ${chosen.size} Status disimpan ke Download/IO-Tools/WhatsApp Status."
                                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                            }
                        } finally {
                            DownloadService.finish(context)
                            withContext(Dispatchers.Main) { loading = false }
                        }
                    }
                }
            },
            enabled = selected.isNotEmpty() && !loading,
            modifier = Modifier.fillMaxWidth(),
            colors = toolkitActionButtonColors()
        ) {
            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else CyberActionButtonLabel("Unduh ${selected.size} Status terpilih")
        }
    }

    preview?.let { item ->
        val isVideo = item.mime.startsWith("video/")
        Dialog(
            onDismissRequest = { preview = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(0.94f),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(item.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        IconButton(onClick = { preview = null }) {
                            Icon(Icons.Default.Close, contentDescription = "Tutup")
                        }
                    }
                    if (isVideo) {
                        key(item.uri) {
                            var videoView by remember { mutableStateOf<VideoView?>(null) }
                            AndroidView(
                                factory = { ctx ->
                                    VideoView(ctx).apply {
                                        videoView = this
                                        setVideoURI(item.uri)
                                        setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                                        setOnPreparedListener { player -> player.isLooping = true; start() }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().aspectRatio(0.62f),
                                onRelease = { it.stopPlayback(); videoView = null }
                            )
                        }
                    } else {
                        AsyncImage(
                            model = item.uri,
                            contentDescription = item.name,
                            modifier = Modifier.fillMaxWidth().aspectRatio(0.72f),
                            contentScale = ContentScale.Fit
                        )
                    }
                }
            }
        }
    }
}


@Composable
private fun VideoStatusThumbnail(item: WaStatusFile) {
    val context = LocalContext.current
    var frame by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.uri) {
        frame = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, item.uri)
                    retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                } finally {
                    retriever.release()
                }
            }.getOrNull()
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (frame != null) {
            Image(
                bitmap = frame!!.asImageBitmap(),
                contentDescription = "Thumbnail video: ${item.name}",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
        }
        Box(
            Modifier.size(54.dp)
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f), RoundedCornerShape(50)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = "Putar video", modifier = Modifier.size(38.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}
