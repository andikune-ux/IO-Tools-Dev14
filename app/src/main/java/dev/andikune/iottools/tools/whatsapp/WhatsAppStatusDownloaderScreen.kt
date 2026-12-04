package dev.andikune.iottools.tools.whatsapp

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import coil.compose.AsyncImage
import dev.andikune.iottools.tools.common.MediaStoreSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    var variant by remember { mutableStateOf(WaVariant.PERSONAL) }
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
    var message by remember { mutableStateOf("Pilih folder Media WhatsApp. Aplikasi akan membaca .Statuses di dalamnya.") }

    fun loadStatuses(uri: Uri?) {
        loading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val selectedFolder = uri?.let { DocumentFile.fromTreeUri(context, it) }
                        ?: throw IllegalStateException("Pilih folder .Statuses WhatsApp.")
                    // Gunakan Media sebagai titik akses yang kompatibel; baca .Statuses di dalamnya.
                    if (selectedFolder.name == ".Statuses") {
                        throw IllegalStateException("Pilih folder Media WhatsApp, bukan .Statuses. Aplikasi akan membuka .Statuses secara otomatis.")
                    }
                    val statusDir = selectedFolder.findFile(".Statuses")
                        ?: throw IllegalStateException("Folder .Statuses tidak ditemukan di dalam folder yang dipilih. Pilih folder Media WhatsApp.")
                    statusDir.listFiles().filter { file ->
                        file.isFile && (file.type?.startsWith("image/") == true || file.type?.startsWith("video/") == true)
                    }
                        .mapNotNull { file ->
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
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                mediaFolder = uri
                prefs.edit().putString(variant.preferenceKey, uri.toString()).apply()
                loadStatuses(uri)
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Status WA", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text("Ambil foto dan video Status yang sudah tersedia di penyimpanan perangkat.", style = MaterialTheme.typography.bodyMedium)
        Text("Pilih folder Media ${variant.label}. Foto dan video akan dibaca otomatis dari subfolder .Statuses.", style = MaterialTheme.typography.bodySmall)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            WaVariant.values().forEachIndexed { index, item ->
                SegmentedButton(
                    selected = variant == item,
                    onClick = {
                        variant = item
                        mediaFolder = prefs.getString(item.preferenceKey, null)?.let(Uri::parse)
                        statuses = emptyList()
                        selected = emptySet()
                        message = "Pilih folder Media ${item.label}. Aplikasi akan mencari .Statuses di dalamnya."
                    },
                    shape = SegmentedButtonDefaults.itemShape(index, WaVariant.values().size)
                ) { Text(item.label) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { folderPicker.launch(mediaFolder ?: defaultMediaTreeUri(variant)) }) {
                Icon(Icons.Default.FolderOpen, contentDescription = null)
                Spacer(Modifier.width(6.dp))
                Text(if (mediaFolder == null) "Pilih folder Media" else "Ganti folder")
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
                }) { Text(if (selected.size == statuses.size) "Batal pilih" else "Pilih semua") }
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(statuses, key = { it.uri.toString() }) { item ->
                val key = item.uri.toString()
                Card {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(model = item.uri, contentDescription = item.name, modifier = Modifier.size(64.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(item.name, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                            Text(if (item.mime.startsWith("video/")) "Video" else "Foto", style = MaterialTheme.typography.labelSmall)
                        }
                        Checkbox(checked = key in selected, onCheckedChange = { checked ->
                            selected = if (checked) selected + key else selected - key
                        })
                    }
                }
            }
        }
        Button(
            onClick = {
                val chosen = statuses.filter { it.uri.toString() in selected }
                if (chosen.isNotEmpty()) {
                    loading = true
                    scope.launch {
                        var saved = 0
                        chosen.forEach { item ->
                            val ext = item.name.substringAfterLast('.', if (item.mime.startsWith("video/")) "mp4" else "jpg")
                            val safeName = MediaStoreSaver.sanitizeFileName(item.name, "status.$ext")
                            val input = runCatching { context.contentResolver.openInputStream(item.uri) }.getOrNull()
                            if (input != null && MediaStoreSaver.saveStream(context, safeName, item.mime, input, "IO-Tools/WhatsApp Status") != null) saved++
                        }
                        message = "$saved dari ${chosen.size} Status disimpan ke Download/IO-Tools/WhatsApp Status."
                        loading = false
                    }
                }
            },
            enabled = selected.isNotEmpty() && !loading,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text("Unduh ${selected.size} Status terpilih")
        }
    }
}
