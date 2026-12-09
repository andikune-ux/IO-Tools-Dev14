package dev.andikune.iottools.tools.ucbrowser

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.andikune.iottools.tools.common.AppDownloadManager
import dev.andikune.iottools.tools.common.DownloadStatus
import dev.andikune.iottools.ui.components.CyberTerminalHeader
import dev.andikune.iottools.ui.components.CyberTextField
import dev.andikune.iottools.ui.components.saveToolLinkHistory
import dev.andikune.iottools.ui.theme.SlateCanvas
import dev.andikune.iottools.ui.theme.SlateElevated
import dev.andikune.iottools.ui.theme.TextPrimary
import dev.andikune.iottools.ui.theme.TextSecondary
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private enum class UcDownloaderMode { UC_DRIVE, DIRECT }

private object UcBrowserQueue {
    val active = MutableStateFlow(false)
    val paused = MutableStateFlow(false)
    val cancelAfterCurrent = MutableStateFlow(false)
    val pendingItems = MutableStateFlow<List<UcDriveEntry>>(emptyList())
    val currentItem = MutableStateFlow<UcDriveEntry?>(null)
    val summary = MutableStateFlow<String?>(null)
    val failedIds = MutableStateFlow<List<String>>(emptyList())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

@Composable
fun UcBrowserDownloaderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val globalDownload by AppDownloadManager.downloadState.collectAsState()
    var mode by remember { mutableStateOf(UcDownloaderMode.UC_DRIVE) }

    var shareLink by remember { mutableStateOf("") }
    var passcode by remember { mutableStateOf("") }
    var showPasscode by remember { mutableStateOf(false) }
    var client by remember { mutableStateOf<UcDriveClient?>(null) }
    var pwdId by remember { mutableStateOf<String?>(null) }
    var entries by remember { mutableStateOf<List<UcDriveEntry>>(emptyList()) }
    var folderStack by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var recursiveMode by remember { mutableStateOf(false) }
    var isResolving by remember { mutableStateOf(false) }
    val queueActive by UcBrowserQueue.active.collectAsState()
    val queuePaused by UcBrowserQueue.paused.collectAsState()
    val pendingQueue by UcBrowserQueue.pendingItems.collectAsState()
    val currentQueueItem by UcBrowserQueue.currentItem.collectAsState()
    val queueSummary by UcBrowserQueue.summary.collectAsState()
    val failedIds by UcBrowserQueue.failedIds.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }

    var directLink by remember { mutableStateOf("") }
    var directFileName by remember { mutableStateOf("") }
    var isCheckingDirect by remember { mutableStateOf(false) }
    var directMessage by remember { mutableStateOf<String?>(null) }
    var previewUrl by remember { mutableStateOf<String?>(null) }
    var previewName by remember { mutableStateOf("") }
    var previewMime by remember { mutableStateOf("") }
    var previewLoading by remember { mutableStateOf(false) }

    val isOwnDownload = globalDownload.title.startsWith("UC Drive ·") ||
        globalDownload.title.startsWith("UC Browser ·")
    val isOwnActiveDownload = isOwnDownload && globalDownload.isDownloading
    val isOwnCompleted = isOwnDownload && globalDownload.status == DownloadStatus.COMPLETED
    val isOwnError = isOwnDownload && globalDownload.status == DownloadStatus.ERROR

    LaunchedEffect(Unit) {
        if (shareLink.isBlank()) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val copied = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
            if (UcDriveClient.parseShareId(copied) != null) shareLink = copied
        }
    }

    fun pasteText(onValue: (String) -> Unit) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val copied = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        if (copied.isBlank()) {
            Toast.makeText(context, "Clipboard kosong.", Toast.LENGTH_SHORT).show()
        } else {
            onValue(copied)
        }
    }

    fun loadShare() {
        if (isResolving || queueActive) return
        isResolving = true
        message = "Menghubungkan ke UC Drive dan membaca folder..."
        UcBrowserQueue.summary.value = null
        selectedIds = emptySet()
        recursiveMode = false
        scope.launch {
            try {
                val freshClient = UcDriveClient()
                val listing = freshClient.openShare(shareLink, passcode)
                client = freshClient
                saveToolLinkHistory(context, "ucdrive", shareLink, "UC Drive — ${listing.entries.size} item")
                pwdId = listing.pwdId
                folderStack = emptyList()
                entries = listing.entries
                message = if (freshClient.lastListingTruncated) {
                    "Daftar folder melewati batas 5.000 item; hasil mungkin belum lengkap. Pilih media yang terlihat atau pindah ke subfolder."
                } else {
                    "Folder berhasil dibaca. Pilih video atau foto yang ingin diunduh."
                }
            } catch (failure: Exception) {
                message = failure.message ?: "Gagal membaca tautan UC Drive."
                client = null
                pwdId = null
                entries = emptyList()
            } finally {
                isResolving = false
            }
        }
    }

    fun loadFolder(folderId: String, folderName: String) {
        val activeClient = client ?: return
        val activePwdId = pwdId ?: return
        if (isResolving) return
        isResolving = true
        message = "Membaca isi folder..."
        scope.launch {
            try {
                entries = activeClient.listFolder(activePwdId, folderId)
                folderStack = folderStack + (folderId to folderName)
                selectedIds = emptySet()
                recursiveMode = false
                message = if (activeClient.lastListingTruncated) {
                    "Daftar folder melewati batas 5.000 item; hasil mungkin belum lengkap."
                } else "Folder dibuka."
            } catch (failure: Exception) {
                message = failure.message ?: "Folder tidak dapat dibaca."
            } finally {
                isResolving = false
            }
        }
    }

    fun goBackFolder() {
        val activeClient = client ?: return
        val activePwdId = pwdId ?: return
        if (isResolving || folderStack.isEmpty()) return
        val nextStack = folderStack.dropLast(1)
        val targetId = nextStack.lastOrNull()?.first ?: "0"
        isResolving = true
        scope.launch {
            try {
                entries = activeClient.listFolder(activePwdId, targetId)
                folderStack = nextStack
                selectedIds = emptySet()
                recursiveMode = false
                message = "Kembali ke folder sebelumnya."
            } catch (failure: Exception) {
                message = failure.message ?: "Tidak dapat kembali ke folder."
            } finally {
                isResolving = false
            }
        }
    }

    fun navigateToBreadcrumb(targetIndex: Int) {
        val activeClient = client ?: return
        val activePwdId = pwdId ?: return
        if (isResolving || queueActive) return
        val targetId = if (targetIndex < 0) "0" else folderStack.getOrNull(targetIndex)?.first ?: return
        val nextStack = if (targetIndex < 0) emptyList() else folderStack.take(targetIndex + 1)
        isResolving = true
        scope.launch {
            try {
                entries = activeClient.listFolder(activePwdId, targetId)
                folderStack = nextStack
                selectedIds = emptySet()
                recursiveMode = false
                message = "Folder dibuka."
            } catch (failure: Exception) {
                message = failure.message ?: "Folder tidak dapat dibuka."            } finally {
                isResolving = false
            }
        }
    }

    fun scanSubfolders() {
        val activeClient = client ?: return
        val activePwdId = pwdId ?: return
        if (isResolving || queueActive) return
        val startFolder = folderStack.lastOrNull()?.first ?: "0"
        isResolving = true
        message = "Memindai foto dan video di folder serta seluruh subfolder..."
        scope.launch {
            try {
                val videos = activeClient.listAllVideos(activePwdId, startFolder)
                entries = videos
                selectedIds = videos.map { it.fid }.toSet()
                recursiveMode = true
                message = videos.size.toString() + " foto/video ditemukan termasuk subfolder." +
                    if (activeClient.lastScanTruncated) " Batas pemindaian tercapai; hasil mungkin belum lengkap." else ""
            } catch (failure: Exception) {
                message = failure.message ?: "Pemindaian subfolder gagal."
            } finally {
                isResolving = false
            }
        }
    }

    fun previewEntry(item: UcDriveEntry) {
        val activeClient = client ?: return
        val activePwdId = pwdId ?: return
        if (previewLoading) return
        previewLoading = true
        previewName = item.fileName
        previewMime = UcDriveClient.mimeTypeForFileName(item.fileName)
        scope.launch {
            try {
                val info = activeClient.getDownloadInfo(activePwdId, item.fid, passcode)
                previewUrl = info.url
                previewName = info.fileName.ifBlank { item.fileName }
                previewMime = UcDriveClient.mimeTypeForFileName(previewName)
            } catch (failure: Exception) {
                message = failure.message ?: "Preview media tidak tersedia."
            } finally {
                previewLoading = false
            }
        }
    }

    fun downloadSelected(retryIds: Set<String>? = null) {
        val activeClient = client ?: return
        val activePwdId = pwdId ?: return
        val idsToDownload = retryIds ?: selectedIds
        val chosen = entries.filter { !it.isDirectory && it.fid in idsToDownload }
        if (chosen.isEmpty() || queueActive || globalDownload.isDownloading) return
        UcBrowserQueue.active.value = true
        UcBrowserQueue.paused.value = false
        UcBrowserQueue.cancelAfterCurrent.value = false
        UcBrowserQueue.pendingItems.value = chosen
        UcBrowserQueue.currentItem.value = null
        UcBrowserQueue.failedIds.value = emptyList()
        UcBrowserQueue.summary.value = null
        UcBrowserQueue.scope.launch {
            var completed = 0
            var processed = 0
            val total = chosen.size
            val failures = ArrayList<String>()
            val failedIds = ArrayList<String>()
            while (UcBrowserQueue.pendingItems.value.isNotEmpty() &&
                !UcBrowserQueue.cancelAfterCurrent.value
            ) {
                if (UcBrowserQueue.paused.value) {
                    UcBrowserQueue.paused.first { !it || UcBrowserQueue.cancelAfterCurrent.value }
                    if (UcBrowserQueue.cancelAfterCurrent.value) break
                }
                val item = UcBrowserQueue.pendingItems.value.firstOrNull() ?: break
                UcBrowserQueue.pendingItems.value = UcBrowserQueue.pendingItems.value.drop(1)
                UcBrowserQueue.currentItem.value = item
                processed++
                try {
                    if (AppDownloadManager.downloadState.value.isDownloading) {
                        throw IllegalStateException("Unduhan lain sedang berjalan; item ini dilewati agar tidak bentrok.")
                    }
                    message = "Menyiapkan $processed/$total: ${item.fileName}"
                    val info = activeClient.getDownloadInfo(activePwdId, item.fid, passcode)
                    val name = info.fileName.ifBlank { item.fileName }
                    val mime = UcDriveClient.mimeTypeForFileName(name)
                    val validation = AppDownloadManager.validateDirectFile(info.url, mime)
                    validation.getOrElse { throw it }
                    if (UcBrowserQueue.paused.value) {
                        UcBrowserQueue.paused.first { !it || UcBrowserQueue.cancelAfterCurrent.value }
                    }
                    if (UcBrowserQueue.cancelAfterCurrent.value) {
                        UcBrowserQueue.pendingItems.value = listOf(item) + UcBrowserQueue.pendingItems.value
                        break
                    }
                    val title = "UC Drive · $processed/$total · $name"
                    AppDownloadManager.startDownload(
                        context = context,
                        directUrl = info.url,
                        suggestedFileName = name,
                        title = title,
                        mimeType = mime,
                        outputDirectory = "IO Tools/UC Drive"
                    )
                    if (AppDownloadManager.downloadState.value.title != title) {
                        throw IllegalStateException("Unduhan lain sedang berjalan; item antrean ini tidak dimulai.")
                    }
                    val finalState = AppDownloadManager.downloadState.first {
                        it.title == title &&
                            (it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.ERROR)
                    }
                    if (finalState.status == DownloadStatus.COMPLETED) {
                        completed++
                    } else {
                        failures += name + ": " + (finalState.errorMessage ?: "unduhan gagal")
                        failedIds += item.fid
                    }
                } catch (failure: Exception) {
                    failures += item.fileName + ": " + (failure.message ?: "gagal")
                    failedIds += item.fid
                } finally {
                    UcBrowserQueue.currentItem.value = null
                }
            }
            UcBrowserQueue.failedIds.value = failedIds
            val stopped = UcBrowserQueue.cancelAfterCurrent.value
            val remaining = UcBrowserQueue.pendingItems.value.size
            UcBrowserQueue.summary.value = "$completed dari $total media berhasil diunduh." +
                (if (stopped) " Antrean dihentikan; $remaining media belum diproses." else "") +
                (if (failures.isNotEmpty()) " Gagal: " + failures.take(3).joinToString("; ") else "")
            message = UcBrowserQueue.summary.value
            UcBrowserQueue.pendingItems.value = emptyList()
            UcBrowserQueue.currentItem.value = null
            UcBrowserQueue.paused.value = false
            UcBrowserQueue.active.value = false
        }
    }

    fun checkAndDownloadDirect() {
        val normalized = UcBrowserDownloadService.normalizeDownloadUrl(directLink)
        if (normalized == null) {
            directMessage = "Masukkan tautan HTTPS publik yang valid."
            return
        }
        isCheckingDirect = true
        directMessage = "Memeriksa tautan dan memastikan server mengirim file..."
        scope.launch {
            val mime = UcBrowserDownloadService.mimeTypeForUrl(normalized)
            val result = AppDownloadManager.validateDirectFile(normalized, mime)
            isCheckingDirect = false
            result.onSuccess {
                val resolvedName = directFileName.trim().ifBlank {
                    UcBrowserDownloadService.fileNameFromUrl(normalized)
                }
                saveToolLinkHistory(context, "ucbrowser", normalized, resolvedName)
                val downloadTitle = "UC Browser · " + resolvedName
                AppDownloadManager.startDownload(
                    context = context,
                    directUrl = normalized,
                    suggestedFileName = resolvedName,
                    title = downloadTitle,
                    mimeType = mime,
                    outputDirectory = "IO Tools/UC Browser"
                )
                val startedState = AppDownloadManager.downloadState.value
                directMessage = when {
                    startedState.title == downloadTitle && startedState.status == DownloadStatus.ERROR ->
                        startedState.errorMessage ?: "Layanan unduhan gagal dimulai."
                    startedState.title == downloadTitle && startedState.isDownloading ->
                        "Unduhan dimulai. Pantau progres di bawah."
                    else -> "Permintaan unduhan belum dimulai. Periksa status unduhan dan coba lagi."
                }
            }.onFailure { failure ->
                directMessage = failure.message ?: "Tautan tidak dapat digunakan sebagai file unduhan."
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CyberTerminalHeader(
            title = "UC BROWSER DOWNLOADER",
            subtitle = "UC Drive publik tanpa login dan unduh tautan langsung",
            statusText = when {
                isResolving && message?.contains("memindai", ignoreCase = true) == true -> "SCANNING"
                isResolving -> "LOADING"
                isCheckingDirect -> "CONNECTING"
                queueActive && isOwnActiveDownload -> "DOWNLOADING"
                queueActive -> "QUEUED"
                isOwnActiveDownload && globalDownload.status == DownloadStatus.CONNECTING -> "CONNECTING"
                isOwnActiveDownload -> "DOWNLOADING"
                isOwnCompleted -> "COMPLETED"
                isOwnError -> "FAILED"
                else -> "READY"
            },
            statusColor = if (isOwnError) MaterialTheme.colorScheme.error else Color(0xFF9DCDBF)
        )

        Row(
            modifier = Modifier.fillMaxWidth().background(SlateElevated, RoundedCornerShape(12.dp)).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box(
                modifier = Modifier.weight(1f)
                    .background(if (mode == UcDownloaderMode.UC_DRIVE) Color(0xFF9DCDBF).copy(alpha = 0.22f) else Color.Transparent, RoundedCornerShape(9.dp))
                    .clickable { mode = UcDownloaderMode.UC_DRIVE }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(if (mode == UcDownloaderMode.UC_DRIVE) "✓ UC Drive" else "UC Drive", color = TextPrimary, fontWeight = FontWeight.SemiBold)
            }
            Box(
                modifier = Modifier.weight(1f)
                    .background(if (mode == UcDownloaderMode.DIRECT) Color(0xFF9DCDBF).copy(alpha = 0.22f) else Color.Transparent, RoundedCornerShape(9.dp))
                    .clickable { mode = UcDownloaderMode.DIRECT }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(if (mode == UcDownloaderMode.DIRECT) "✓ Link langsung" else "Link langsung", color = TextPrimary, fontWeight = FontWeight.SemiBold)
            }
        }

        if (mode == UcDownloaderMode.UC_DRIVE) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = SlateElevated)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Icon(
                            imageVector = Icons.Default.Link,
                            contentDescription = null,
                            tint = Color(0xFF9DCDBF)
                        )
                        Text(
                            text = "LINK BERBAGI UC DRIVE",
                            modifier = Modifier.padding(start = 8.dp),
                            color = TextPrimary,                            fontWeight = FontWeight.Bold
                        )
                    }
                    CyberTextField(
                        value = shareLink,
                        onValueChange = { shareLink = it; message = null },
                        label = "Tautan UC Drive",
                        placeholder = "https://drive.ucweb.com/s/...",
                        historyScope = "ucdrive",
                        historyTitle = "UC Drive"
                    )
                    CyberTextField(
                        value = passcode,
                        onValueChange = { passcode = it },
                        label = "Kode akses (jika diminta)",
                        visualTransformation = if (showPasscode) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showPasscode = !showPasscode }) {
                                androidx.compose.material3.Icon(
                                    imageVector = if (showPasscode) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showPasscode) "Sembunyikan kode akses" else "Tampilkan kode akses",
                                    tint = TextSecondary
                                )
                            }
                        }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = { pasteText { shareLink = it; message = null } },
                            modifier = Modifier.weight(1f)
                        ) {
                            androidx.compose.material3.Icon(Icons.Default.ContentPaste, contentDescription = null)
                            Text(" Tempel")
                        }
                        Button(
                            onClick = { loadShare() },
                            enabled = !isResolving && !queueActive && shareLink.isNotBlank(),
                            modifier = Modifier.weight(1.25f)
                        ) {
                            if (isResolving) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            else androidx.compose.material3.Icon(Icons.Default.Refresh, contentDescription = null)
                            Text(" Baca folder")
                        }
                    }
                    Text(
                        text = "Mendukung tautan publik drive.ucweb.com dan uc-share.com. Tidak memakai API key, cookie akun, atau login UC. Folder terkunci tetap memerlukan kode akses.",
                        color = TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (pwdId != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SlateElevated)
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (folderStack.isNotEmpty() && !recursiveMode) {
                                TextButton(onClick = { goBackFolder() }) {
                                    androidx.compose.material3.Icon(Icons.Default.ArrowBack, contentDescription = null)
                                    Text(" Kembali")
                                }
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = selectedIds.size.toString() + " dipilih",
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { navigateToBreadcrumb(-1) }, enabled = !isResolving && !queueActive) {
                                Text("Root")
                            }
                            folderStack.forEachIndexed { index, folder ->
                                Text("›", color = TextSecondary)
                                TextButton(
                                    onClick = { navigateToBreadcrumb(index) },
                                    enabled = !isResolving && !queueActive
                                ) { Text(folder.second, maxLines = 1) }
                            }
                        }
                        Text(
                            text = if (recursiveMode) "SEMUA MEDIA DI SUBFOLDER" else
                                (folderStack.lastOrNull()?.second ?: "ISI FOLDER"),
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TextButton(
                                onClick = {
                                    if (recursiveMode) {
                                        val activeClient = client
                                        val activePwdId = pwdId
                                        if (activeClient != null && activePwdId != null) {
                                            isResolving = true
                                            scope.launch {
                                                try {
                                                    entries = activeClient.listFolder(
                                                        activePwdId,
                                                        folderStack.lastOrNull()?.first ?: "0"
                                                    )
                                                    selectedIds = emptySet()
                                                    recursiveMode = false
                                                    message = "Isi folder saat ini ditampilkan."
                                                } catch (failure: Exception) {
                                                    message = failure.message ?: "Folder tidak dapat dimuat."
                                                } finally {
                                                    isResolving = false
                                                }
                                            }
                                        }
                                    } else {
                                        scanSubfolders()
                                    }
                                },
                                enabled = !isResolving && !queueActive,
                                modifier = Modifier.weight(1f)
                            ) { Text(if (recursiveMode) "Isi folder" else "Pindai subfolder") }
                            TextButton(
                                onClick = {
                                    val videoIds = entries.filter { !it.isDirectory && UcDriveClient.isMediaFile(it.fileName) }
                                        .map { it.fid }.toSet()
                                    selectedIds = if (videoIds.all { it in selectedIds }) emptySet() else videoIds
                                },
                                enabled = entries.any { !it.isDirectory && UcDriveClient.isMediaFile(it.fileName) }
                            ) { Text("Pilih media") }
                        }
                        if (isResolving) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        entries.forEach { item ->
                            if (item.isDirectory && !recursiveMode) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = !isResolving) {
                                            loadFolder(item.fid, item.fileName)
                                        }
                                        .padding(vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    androidx.compose.material3.Icon(
                                        Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = Color(0xFF9DCDBF)
                                    )
                                    Column(modifier = Modifier.weight(1f).padding(start = 10.dp)) {
                                        Text(item.fileName, color = TextPrimary, fontWeight = FontWeight.Medium)
                                        Text("Buka folder", color = TextSecondary, fontSize = 10.sp)
                                    }
                                }
                            } else if (!item.isDirectory && UcDriveClient.isMediaFile(item.fileName)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = item.fid in selectedIds,
                                        onCheckedChange = { checked ->
                                            selectedIds = if (checked) selectedIds + item.fid else selectedIds - item.fid
                                        },
                                        enabled = !queueActive
                                    )
                                    if (item.thumbnailUrl != null) {
                                        AsyncImage(
                                            model = item.thumbnailUrl,
                                            contentDescription = "Thumbnail ${item.fileName}",
                                            modifier = Modifier.size(54.dp),
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        androidx.compose.material3.Icon(
                                            Icons.Default.VideoFile,
                                            contentDescription = null,
                                            tint = Color(0xFF9DCDBF)
                                        )
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    TextButton(onClick = { previewEntry(item) }, enabled = !previewLoading) {
                                        Text(if (previewLoading && previewName == item.fileName) "..." else "Preview")
                                    }
                                }
                            }
                        }
                        if (entries.none { it.isDirectory || (!it.isDirectory && UcDriveClient.isMediaFile(it.fileName)) }) {
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = SlateCanvas),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    androidx.compose.material3.Icon(
                                        Icons.Default.Folder,
                                        contentDescription = null,
                                        tint = TextSecondary,
                                        modifier = Modifier.size(28.dp)
                                    )
                                    Text("Folder ini belum berisi foto atau video yang didukung.", color = TextPrimary, fontWeight = FontWeight.Medium)
                                    Text("Buka subfolder atau gunakan Pindai subfolder untuk mencari media.", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        Button(
                            onClick = { downloadSelected() },
                            enabled = selectedIds.isNotEmpty() && !queueActive &&
                                !isResolving && !globalDownload.isDownloading,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (queueActive) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            else androidx.compose.material3.Icon(Icons.Default.CloudDownload, contentDescription = null)
                            Text(" Unduh " + selectedIds.size + " media")
                        }
                    }
                }
            }

            message?.let { statusMessage ->
                val errorLike = listOf("gagal", "tidak dapat", "ditolak", "kedaluwarsa", "error").any {
                    statusMessage.contains(it, ignoreCase = true)
                }
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = if (errorLike) MaterialTheme.colorScheme.errorContainer else SlateElevated
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {                    Text(
                        statusMessage,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        color = if (errorLike) MaterialTheme.colorScheme.onErrorContainer else TextSecondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            queueSummary?.let { summary ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = SlateElevated),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text(
                        summary,
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        color = Color(0xFF9DCDBF),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            if (queueActive) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TextButton(
                        onClick = { UcBrowserQueue.paused.value = !queuePaused },
                        modifier = Modifier.weight(1f)
                    ) { Text(if (queuePaused) "Lanjutkan" else "Jeda antrean") }
                    TextButton(
                        onClick = {
                            UcBrowserQueue.cancelAfterCurrent.value = true
                            UcBrowserQueue.paused.value = false
                            UcBrowserQueue.pendingItems.value = emptyList()
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("Hentikan antrean") }
                    TextButton(
                        onClick = {
                            UcBrowserQueue.pendingItems.value = UcBrowserQueue.pendingItems.value.drop(1)
                        },
                        enabled = pendingQueue.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) { Text("Lewati berikutnya") }
                }
                if (currentQueueItem != null) {
                    Text("Sedang diproses: " + currentQueueItem!!.fileName, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
                pendingQueue.forEachIndexed { index, queuedItem ->
                    Row(
                        modifier = Modifier.fillMaxWidth().background(SlateElevated, RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text((index + 1).toString() + ". " + queuedItem.fileName, color = TextPrimary, modifier = Modifier.weight(1f), maxLines = 1)
                        TextButton(
                            onClick = {
                                val items = UcBrowserQueue.pendingItems.value.toMutableList()
                                if (index > 0) {
                                    val temp = items[index - 1]
                                    items[index - 1] = items[index]
                                    items[index] = temp
                                    UcBrowserQueue.pendingItems.value = items
                                }
                            },
                            enabled = index > 0
                        ) { Text("↑") }
                        TextButton(
                            onClick = {
                                val items = UcBrowserQueue.pendingItems.value.toMutableList()
                                if (index < items.lastIndex) {
                                    val temp = items[index + 1]
                                    items[index + 1] = items[index]
                                    items[index] = temp
                                    UcBrowserQueue.pendingItems.value = items
                                }
                            },
                            enabled = index < pendingQueue.lastIndex
                        ) { Text("↓") }
                        TextButton(
                            onClick = {
                                UcBrowserQueue.pendingItems.value = UcBrowserQueue.pendingItems.value.filterIndexed { itemIndex, _ -> itemIndex != index }
                            }
                        ) { Text("Hapus") }
                    }
                }
            } else if (failedIds.isNotEmpty() && entries.any { it.fid in failedIds }) {
                TextButton(
                    onClick = { downloadSelected(failedIds.toSet()) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Coba ulang " + failedIds.size + " media gagal") }
            }
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = SlateElevated)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("TAUTAN FILE HTTPS LANGSUNG", color = TextPrimary, fontWeight = FontWeight.Bold)
                    CyberTextField(
                        value = directLink,
                        onValueChange = { directLink = it; directMessage = null },
                        label = "Tempel tautan HTTPS",
                        placeholder = "https://example.com/video.mp4",
                        historyScope = "ucbrowser",
                        historyTitle = "UC Browser"
                    )
                    CyberTextField(
                        value = directFileName,
                        onValueChange = { directFileName = it },
                        label = "Nama file (opsional)"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        TextButton(
                            onClick = { pasteText { directLink = it; directMessage = null } },
                            modifier = Modifier.weight(1f)
                        ) {
                            androidx.compose.material3.Icon(Icons.Default.ContentPaste, contentDescription = null)
                            Text(" Tempel")
                        }
                        Button(
                            onClick = { checkAndDownloadDirect() },
                            enabled = !isCheckingDirect && !globalDownload.isDownloading && directLink.isNotBlank(),
                            modifier = Modifier.weight(1.25f)
                        ) {
                            if (isCheckingDirect) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            else androidx.compose.material3.Icon(Icons.Default.CloudDownload, contentDescription = null)
                            Text(" Unduh")
                        }
                    }
                    directMessage?.let {
                        Text(it, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    }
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
                    modifier = Modifier.padding(14.dp),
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
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 2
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
                            globalDownload.progressPercent.toString() + "% · " +
                                globalDownload.bytesDownloadedFormatted + " / " +
                                globalDownload.totalBytesFormatted + " · " + globalDownload.speedFormatted,
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    } else {
                        Text(
                            globalDownload.errorMessage ?: globalDownload.statusMessage,
                            color = if (isOwnError) MaterialTheme.colorScheme.error else TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (isOwnCompleted && globalDownload.downloadedUri != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(
                                    onClick = {
                                        AppDownloadManager.playDownloadedVideo(context, globalDownload.downloadedUri!!)
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Buka file") }
                                TextButton(
                                    onClick = {
                                        AppDownloadManager.shareDownloadedVideo(context, globalDownload.downloadedUri!!)
                                    },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Bagikan") }
                            }
                        }
                    }
                }
            }
        }

        Text(
            text = "Catatan: hanya file yang dibagikan secara publik dan diizinkan untuk diunduh yang dapat diproses. Tautan China UC Drive (drive.uc.cn) dan file yang dilindungi akses tidak didukung tanpa kode akses yang benar.",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall
        )
    }

    if (previewUrl != null) {
        Dialog(
            onDismissRequest = { previewUrl = null },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                colors = CardDefaults.cardColors(containerColor = SlateElevated),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(previewName, color = TextPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        TextButton(onClick = { previewUrl = null }) { Text("Tutup") }
                    }
                    if (previewMime.startsWith("image/")) {
                        AsyncImage(
                            model = previewUrl,
                            contentDescription = previewName,
                            modifier = Modifier.fillMaxWidth().height(420.dp),
                            contentScale = ContentScale.Fit
                        )
                    } else {
                        AndroidView(
                            modifier = Modifier.fillMaxWidth().height(280.dp),
                            factory = { viewContext ->
                                VideoView(viewContext).apply {
                                    setVideoURI(Uri.parse(previewUrl))
                                    setOnPreparedListener { player ->
                                        player.isLooping = true
                                        start()
                                    }
                                    val controller = MediaController(viewContext)
                                    controller.setAnchorView(this)
                                    setMediaController(controller)
                                }
                            }
                        )
                    }
                }
            }
        }
    }


}