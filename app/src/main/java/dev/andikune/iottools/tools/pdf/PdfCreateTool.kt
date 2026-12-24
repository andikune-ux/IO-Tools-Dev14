package dev.andikune.iottools.tools.pdf

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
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

@Composable
fun PdfCreateTool() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val photos = remember { mutableStateListOf<Uri>() }
    var editorText by remember { mutableStateOf("") }
    var outputName by remember { mutableStateOf("Dokumen_Baru.pdf") }
    var pageSize by remember { mutableStateOf("A4") }
    var landscape by remember { mutableStateOf(false) }
    var margin by remember { mutableIntStateOf(1) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Uri?>(null) }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var createJob by remember { mutableStateOf<Job?>(null) }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { selected ->
        if (selected.isNotEmpty()) {
            selected.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            val additions = selected.filter { it !in photos }
            if (photos.size + additions.size > 50) {
                error = "Maksimal 50 foto dalam satu dokumen."
            } else {
                photos.addAll(additions)
                error = null
                result = null
                previewBitmap = null
            }
        }
    }

    fun movePhoto(index: Int, offset: Int) {
        val target = index + offset
        if (target in photos.indices) {
            val item = photos.removeAt(index)
            photos.add(target, item)
            result = null
            previewBitmap = null
        }
    }

    CyberCard(borderColor = AccentCyan) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.PictureAsPdf, contentDescription = null, tint = AccentCyan)
            Text("Buat PDF", color = TextPrimary, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Tulis isi dokumen, tambahkan foto, lalu susun menjadi satu PDF. Ini editor dokumen, bukan konverter file.",
            color = TextSecondary,
            fontSize = 11.sp
        )

        Spacer(Modifier.height(12.dp))
        Text("Isi dokumen", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
        OutlinedTextField(
            value = editorText,
            onValueChange = {
                editorText = it
                result = null
                previewBitmap = null
            },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text("Mulai ketik isi dokumen di sini...") },
            minLines = 7,
            maxLines = 16,
            enabled = !busy
        )

        Spacer(Modifier.height(12.dp))
        CyberSecondaryButton(
            text = if (photos.isEmpty()) "TAMBAH FOTO" else "TAMBAH FOTO LAGI (" + photos.size + ")",
            onClick = { if (!busy) photoPicker.launch(arrayOf("image/*")) }
        )
        if (photos.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(photos.size.toString() + " foto · urutan menjadi urutan halaman", color = TextSecondary, fontSize = 10.sp)
                TextButton(onClick = {
                    if (!busy) {
                        photos.clear()
                        result = null
                        previewBitmap = null
                    }
                }, enabled = !busy) {
                    Text("HAPUS SEMUA", color = AccentRose, fontSize = 10.sp)
                }
            }
            photos.forEachIndexed { index, uri ->
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AsyncImage(
                        model = uri,
                        contentDescription = "Foto " + (index + 1),
                        modifier = Modifier.size(54.dp).clip(RoundedCornerShape(7.dp)),
                        contentScale = ContentScale.Crop
                    )
                    Column(Modifier.weight(1f)) {
                        Text("Foto " + (index + 1), color = TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        Text(MediaStoreSaver.displayName(context, uri) ?: "Gambar", color = TextSecondary, fontSize = 9.sp, maxLines = 1)
                    }
                    IconButton(onClick = { movePhoto(index, -1) }, enabled = !busy && index > 0) {
                        Icon(Icons.Default.ArrowUpward, contentDescription = "Naik", tint = TextSecondary)
                    }
                    IconButton(onClick = { movePhoto(index, 1) }, enabled = !busy && index < photos.lastIndex) {
                        Icon(Icons.Default.ArrowDownward, contentDescription = "Turun", tint = TextSecondary)
                    }
                    IconButton(onClick = {
                        photos.removeAt(index)
                        result = null
                        previewBitmap = null
                    }, enabled = !busy) {
                        Icon(Icons.Default.Delete, contentDescription = "Hapus foto", tint = AccentRose)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Text("Ukuran halaman", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("A4", "A5", "Letter", "Legal").forEach { size ->
                FilterChip(selected = pageSize == size, onClick = { pageSize = size }, enabled = !busy, label = { Text(size, fontSize = 10.sp) })
            }
        }
        Text("Orientasi", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = !landscape, onClick = { landscape = false }, enabled = !busy, label = { Text("Portrait", fontSize = 10.sp) })
            FilterChip(selected = landscape, onClick = { landscape = true }, enabled = !busy, label = { Text("Landscape", fontSize = 10.sp) })
        }
        Text("Margin", color = TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Tanpa" to 0, "Normal" to 1, "Lebar" to 2).forEach { option ->
                FilterChip(selected = margin == option.second, onClick = { margin = option.second }, enabled = !busy, label = { Text(option.first, fontSize = 10.sp) })
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = outputName,
            onValueChange = { outputName = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = !busy,
            label = { Text("Nama file PDF") }
        )
        Spacer(Modifier.height(12.dp))
        CyberButton(
            text = if (busy) "MEMBUAT PDF..." else "BUAT PDF",
            enabled = !busy && (editorText.isNotBlank() || photos.isNotEmpty()) && outputName.isNotBlank(),
            onClick = {
                if (busy) return@CyberButton
                busy = true
                error = null
                result = null
                previewBitmap = null
                progress = 0
                val textSnapshot = editorText
                val photoSnapshot = photos.toList()
                val nameSnapshot = outputName.trim()
                val sizeSnapshot = pageSize
                val landscapeSnapshot = landscape
                val marginSnapshot = margin
                createJob = scope.launch {
                    try {
                        val created = PdfCreateEngine.createFromEditor(
                            context,
                            textSnapshot,
                            photoSnapshot,
                            nameSnapshot,
                            sizeSnapshot,
                            landscapeSnapshot,
                            marginSnapshot
                        ) { value -> progress = value }
                        result = created
                        previewBitmap = runCatching {
                            PdfCreateEngine.renderFirstPage(context, created)
                        }.getOrNull()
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
            Text("Memproses dokumen... " + progress + "%", color = TextSecondary, fontSize = 10.sp)
            CyberSecondaryButton(text = "BATALKAN", onClick = { createJob?.cancel() })
        }
        if (error != null) {
            Spacer(Modifier.height(8.dp))
            Text(error ?: "", color = AccentRose, fontSize = 11.sp)
        }
        if (result != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                "PDF berhasil dibuat: " + (MediaStoreSaver.displayName(context, result!!) ?: "Dokumen_Baru.pdf"),
                color = AccentEmerald,
                fontSize = 11.sp
            )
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
                CyberSecondaryButton(text = "BUKA PDF", onClick = {
                    val uri = result ?: return@CyberSecondaryButton
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(MediaStoreSaver.shareableUri(context, uri), "application/pdf")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { context.startActivity(intent) }
                        .onFailure { error = "Tidak ada aplikasi untuk membuka PDF." }
                })
                CyberSecondaryButton(text = "BAGIKAN", onClick = {
                    val uri = result ?: return@CyberSecondaryButton
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, MediaStoreSaver.shareableUri(context, uri))
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "Bagikan PDF"))
                })
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Teks dibuat sebagai halaman awal, lalu setiap foto menjadi halaman berikutnya. Format foto: JPG, JPEG, PNG, WebP, dan BMP.",
            color = TextSecondary,
            fontSize = 10.sp
        )
    }
}
