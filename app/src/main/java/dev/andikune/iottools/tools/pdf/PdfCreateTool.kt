package dev.andikune.iottools.tools.pdf

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.Icon
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import coil.compose.AsyncImage
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.andikune.iottools.tools.common.MediaStoreSaver
import dev.andikune.iottools.ui.components.CyberButton
import dev.andikune.iottools.ui.components.CyberCard
import dev.andikune.iottools.ui.components.CyberSecondaryButton
import dev.andikune.iottools.ui.theme.AccentCyan
import dev.andikune.iottools.ui.theme.AccentEmerald
import dev.andikune.iottools.ui.theme.AccentRose
import dev.andikune.iottools.ui.theme.TextPrimary
import dev.andikune.iottools.ui.theme.TextSecondary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun PdfCreateTool() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val files = remember { mutableStateListOf<Uri>() }
    var outputName by remember { mutableStateOf("Dokumen_Baru.pdf") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Uri?>(null) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var pageSize by remember { mutableStateOf("A4") }
    var landscape by remember { mutableStateOf(false) }
    var margin by remember { mutableIntStateOf(1) }
    var createJob by remember { mutableStateOf<Job?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { selected ->
        if (selected.isNotEmpty()) {
            selected.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            val additions = selected.filter { it !in files }
            if (files.size + additions.size > 50) error = "Maksimal 50 file dalam satu proses."
            else {
                files.addAll(additions)
                error = null
                result = null
            }
        }
    }

    fun displayName(uri: Uri): String =
        MediaStoreSaver.displayName(context, uri) ?: uri.lastPathSegment ?: "File"

    fun move(index: Int, delta: Int) {
        val next = index + delta
        if (next in files.indices) {
            val item = files.removeAt(index)
            files.add(next, item)
        }
    }

    CyberCard(borderColor = AccentCyan) {
        Text("Buat PDF", color = TextPrimary, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        Text("Gabungkan PDF, foto, dan teks menjadi satu dokumen. Urutan daftar menentukan urutan halaman.", color = TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        CyberSecondaryButton(
            text = if (files.isEmpty()) "TAMBAH FILE" else "TAMBAH FILE LAGI (${files.size})",
            onClick = { if (!busy) picker.launch(arrayOf("*/*")) }
        )
        if (files.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${files.size} file dipilih", color = TextSecondary, fontSize = 10.sp)
                TextButton(onClick = { if (!busy) { files.clear(); result = null; previewBitmap = null; error = null } }, enabled = !busy) {
                    Text("HAPUS SEMUA", color = AccentRose, fontSize = 10.sp)
                }
            }
            files.forEachIndexed { index, uri ->
                val name = displayName(uri)
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val supported = PdfCreateEngine.supportedExtension(name)
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    if (ext in setOf("jpg", "jpeg", "png", "webp", "bmp")) {
                        AsyncImage(
                            model = uri,
                            contentDescription = name,
                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(7.dp)),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            imageVector = if (ext == "pdf") Icons.Default.PictureAsPdf else Icons.Default.Description,
                            contentDescription = null,
                            tint = if (supported) AccentCyan else AccentRose
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(name, color = TextPrimary, fontSize = 11.sp, maxLines = 1)
                        Text(if (supported) "Siap diproses" else "Format belum didukung", color = if (supported) AccentEmerald else AccentRose, fontSize = 9.sp)
                    }
                    IconButton(onClick = { move(index, -1) }, enabled = !busy && index > 0) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "Naik", tint = TextSecondary)
                    }
                    IconButton(onClick = { move(index, 1) }, enabled = !busy && index < files.lastIndex) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "Turun", tint = TextSecondary)
                    }
                    IconButton(onClick = { files.removeAt(index); result = null; previewBitmap = null }, enabled = !busy) {
                        Icon(Icons.Default.Delete, contentDescription = "Hapus", tint = AccentRose)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Ukuran halaman", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("A4", "A5", "Letter", "Legal").forEach { size ->
                FilterChip(selected = pageSize == size, onClick = { pageSize = size }, label = { Text(size, fontSize = 10.sp) })
            }
        }
        Text("Orientasi", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = !landscape, onClick = { landscape = false }, label = { Text("Portrait", fontSize = 10.sp) })
            FilterChip(selected = landscape, onClick = { landscape = true }, label = { Text("Landscape", fontSize = 10.sp) })
        }
        Text("Margin", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Tanpa" to 0, "Normal" to 1, "Lebar" to 2).forEach { option ->
                FilterChip(selected = margin == option.second, onClick = { margin = option.second }, label = { Text(option.first, fontSize = 10.sp) })
            }
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = outputName, onValueChange = { outputName = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nama file PDF") })
        Spacer(Modifier.height(12.dp))
        CyberButton(
            text = if (busy) "MEMBUAT PDF..." else "BUAT PDF",
            enabled = !busy && files.isNotEmpty() && files.all { PdfCreateEngine.supportedExtension(displayName(it)) } && outputName.isNotBlank(),
            onClick = {
                if (busy) return@CyberButton
                busy = true
                error = null
                result = null
                previewBitmap = null
                progress = 0
                val ordered = files.toList()
                createJob = scope.launch {
                    try {
                        val created = PdfCreateEngine.create(context, ordered, outputName.trim(), pageSize, landscape, margin) { value -> progress = value }
                        result = created
                        previewBitmap = runCatching { PdfCreateEngine.renderFirstPage(context, created) }.getOrNull()
                    } catch (e: CancellationException) {
                        error = "Pembuatan PDF dibatalkan."
                        throw e
                    } catch (e: Exception) {
                        error = e.message ?: "Gagal membuat PDF."
                    } finally {
                        busy = false
                        createJob = null
                    }
                }
            }
        )
        if (busy) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(progress = progress / 100f, modifier = Modifier.fillMaxWidth())
            Text("Memproses PDF... $progress%", color = TextSecondary, fontSize = 10.sp)
            CyberSecondaryButton(text = "BATALKAN", onClick = { createJob?.cancel() })
        }
        if (error != null) {
            Spacer(Modifier.height(8.dp))
            Text(error!!, color = AccentRose, fontSize = 11.sp)
        }
        if (result != null) {
            Spacer(Modifier.height(8.dp))
            Text("PDF berhasil dibuat: ${MediaStoreSaver.displayName(context, result!!) ?: "Dokumen_Baru.pdf"}", color = AccentEmerald, fontSize = 11.sp)
            if (previewBitmap != null) {
                Spacer(Modifier.height(8.dp))
                Text("Pratinjau halaman pertama", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                Image(
                    bitmap = previewBitmap!!.asImageBitmap(),
                    contentDescription = "Pratinjau PDF",
                    modifier = Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Fit
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CyberSecondaryButton(
                    text = "BUKA PDF",
                    onClick = {
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(result?.let { MediaStoreSaver.shareableUri(context, it) }, "application/pdf")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { context.startActivity(intent) }
                            .onFailure { error = "Tidak ada aplikasi untuk membuka PDF." }
                    }
                )
                CyberSecondaryButton(
                    text = "BAGIKAN",
                    onClick = {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, result?.let { MediaStoreSaver.shareableUri(context, it) })
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Bagikan PDF"))
                    }
                )
            }
        }
        Text("Ukuran halaman, orientasi, dan margin berlaku untuk foto serta teks. Halaman PDF mempertahankan ukuran dan orientasi aslinya.", color = TextSecondary, fontSize = 10.sp)
        Text("Format saat ini: PDF, JPG, JPEG, PNG, WebP, BMP, TXT, CSV. DOC/DOCX, XLS/XLSX, PPT/PPTX, RTF, TIFF, dan HEIC belum didukung karena belum tersedia mesin konversi lokal yang aman dan ringan.", color = TextSecondary, fontSize = 10.sp)
    }
}
