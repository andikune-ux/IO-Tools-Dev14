package dev.andikune.iottools.tools.pdf

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import java.util.Calendar
import java.util.Locale
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.andikune.iottools.tools.common.MediaStoreSaver
import dev.andikune.iottools.ui.components.*
import dev.andikune.iottools.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun PdfTools(initialSubTool: Int = 5) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeSubTool by remember { mutableIntStateOf(initialSubTool) }
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    val mergeUris = remember { mutableStateListOf<Uri>() }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var lastOutputs by remember { mutableStateOf<List<Uri>>(emptyList()) }

    var pageRange by remember { mutableStateOf("") }
    var rotateDegrees by remember { mutableIntStateOf(90) }
    var userPassword by remember { mutableStateOf("") }
    var ownerPassword by remember { mutableStateOf("") }
    var compressProfile by remember { mutableIntStateOf(1) }
    var wordlistUri by remember { mutableStateOf<Uri?>(null) }
    var recoveryMode by remember { mutableIntStateOf(0) }
    var numberStart by remember { mutableStateOf("000000") }
    var numberEnd by remember { mutableStateOf("999999") }
    var recoveryProgress by remember { mutableStateOf("") }
    var recoveryDone by remember { mutableIntStateOf(0) }
    var recoveryTotal by remember { mutableIntStateOf(0) }
    var recoveryStartedAt by remember { mutableStateOf(0L) }
    var recoveryElapsedMs by remember { mutableStateOf(0L) }
    var recoveredPassword by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(busy, activeSubTool) {
        while (busy && activeSubTool == 6) {
            if (recoveryStartedAt > 0L) {
                recoveryElapsedMs = (System.currentTimeMillis() - recoveryStartedAt).coerceAtLeast(0L)
            }
            delay(1000)
        }
    }

    val singlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            selectedUri = uri
            status = null
            error = null
            recoveredPassword = null
            recoveryProgress = ""
            recoveryTotal = 0
            lastOutputs = emptyList()
        }
    }
    val wordlistPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            wordlistUri = uri
            status = null
            error = null
        }
    }
    val mergePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            val additions = uris.filter { it !in mergeUris }
            if (mergeUris.size + additions.size > 50) {
                error = "Maksimal 50 file dalam satu proses."
            } else {
                mergeUris.addAll(additions)
                error = null
            }
            status = null
            lastOutputs = emptyList()
        }
    }

    fun sourceName(uri: Uri?): String =
        uri?.let { MediaStoreSaver.displayName(context, it) } ?: "Belum ada file"

    fun outputBase(uri: Uri?): String =
        sourceName(uri).substringBeforeLast('.', "dokumen").ifBlank { "dokumen" }

    fun moveMergeUri(index: Int, offset: Int) {
        val target = index + offset
        if (target in mergeUris.indices) {
            val item = mergeUris.removeAt(index)
            mergeUris.add(target, item)
            lastOutputs = emptyList()
            status = null
        }
    }

    fun runOperation(block: suspend () -> List<Uri>) {
        if (busy) return
        busy = true
        error = null
        status = null
        lastOutputs = emptyList()
        scope.launch {
            try {
                val outputs = block()
                lastOutputs = outputs
                val detail = status
                val completion = if (outputs.size == 1) {
                    "Selesai. File disimpan di Penyimpanan Internal/IO Tools/PDF Tools/${MediaStoreSaver.displayName(context, outputs.first()) ?: ""}"
                } else {
                    "Selesai. ${outputs.size} file PDF disimpan di Download/IO-Tools."
                }
                status = if (detail.isNullOrBlank()) completion else "$completion\n$detail"
            } catch (e: Exception) {
                error = e.message ?: "Operasi PDF gagal."
            } finally {
                if (initialSubTool == 6 && recoveryStartedAt > 0L) {
                    recoveryElapsedMs = (System.currentTimeMillis() - recoveryStartedAt).coerceAtLeast(0L)
                }
                busy = false
            }
        }
    }

    // Urutan tampilan berbeda dari indeks operasi agar logika fitur tetap stabil.
    val subtools = listOf(
        5 to ("Buat" to Icons.Default.PictureAsPdf),
        0 to ("Gabung" to Icons.Default.CallMerge),
        1 to ("Pisah" to Icons.Default.CallSplit),
        2 to ("Putar" to Icons.Default.RotateRight),
        3 to ("Kunci" to Icons.Default.Lock),
        4 to ("Kompres" to Icons.Default.Compress)
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            CyberTerminalHeader(
                title = if (initialSubTool == 6) "Bypass PDF" else "Dokumen PDF",
                subtitle = if (initialSubTool == 6) "Pemulihan password PDF secara lokal" else "Pemrosesan lokal nyata dengan PDFBox-Android",
                statusText = "OFFLINE",
                statusColor = AccentAmber
            )
        }

        if (initialSubTool != 6) item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                subtools.forEach { (toolIndex, pair) ->
                    FilterChip(
                        selected = activeSubTool == toolIndex,
                        onClick = {
                            activeSubTool = toolIndex
                            status = null
                            error = null
                            lastOutputs = emptyList()
                        },
                        label = { Text(pair.first) },
                        leadingIcon = { Icon(pair.second, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                }
            }
        }

        item {
            CyberCard(borderColor = if (activeSubTool == 3 || activeSubTool == 6) AccentAmber else SlateBorder) {
                if (activeSubTool == 6) {
                    Text("Pulihkan Password PDF", color = TextPrimary, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Cari password PDF secara lokal menggunakan wordlist atau rentang angka. Hasil yang berhasil akan disimpan sebagai PDF tanpa password.",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberSecondaryButton(
                        text = if (selectedUri == null) "PILIH PDF TERKUNCI" else sourceName(selectedUri),
                        onClick = { if (!busy) singlePicker.launch(arrayOf("application/pdf")) }
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FilterChip(
                            selected = recoveryMode == 0,
                            onClick = { recoveryMode = 0; recoveryProgress = ""; recoveredPassword = null },
                            label = { Text("Tanggal lahir") }
                        )
                        FilterChip(
                            selected = recoveryMode == 1,
                            onClick = { recoveryMode = 1; recoveryProgress = ""; recoveredPassword = null },
                            label = { Text("Wordlist") }
                        )
                        FilterChip(
                            selected = recoveryMode == 2,
                            onClick = { recoveryMode = 2; recoveryProgress = ""; recoveredPassword = null },
                            label = { Text("Rentang angka") }
                        )
                    }
                    if (recoveryMode == 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Wordlist tanggal dibuat otomatis: 01-01-1960 sampai 31-12-2027 (format DDMMYYYY, termasuk tahun kabisat).",
                            color = TextSecondary,
                            fontSize = 10.sp
                        )
                    } else if (recoveryMode == 1) {
                        Spacer(modifier = Modifier.height(8.dp))
                        CyberSecondaryButton(
                            text = if (wordlistUri == null) "PILIH WORDLIST (.TXT)" else sourceName(wordlistUri),
                            onClick = { if (!busy) wordlistPicker.launch(arrayOf("text/plain", "text/*", "application/octet-stream")) }
                        )
                        Text(
                            "Satu kandidat password per baris. Proses dibatasi maksimal 100.000 kandidat.",
                            color = TextSecondary,
                            fontSize = 10.sp
                        )
                    } else {
                        Spacer(modifier = Modifier.height(8.dp))
                        CyberTextField(
                            value = numberStart,
                            onValueChange = { numberStart = it.filter(Char::isDigit).take(6) },
                            label = "Angka awal",
                            placeholder = "0"
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        CyberTextField(
                            value = numberEnd,
                            onValueChange = { numberEnd = it.filter(Char::isDigit).take(6) },
                            label = "Angka akhir",
                            placeholder = "9999"
                        )
                        Text(
                            "Rentang 6 digit: 000000–999999. Nol di depan dipertahankan.",
                            color = TextSecondary,
                            fontSize = 10.sp
                        )
                    }
                    if (busy && activeSubTool == 6) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                color = AccentCyan,
                                strokeWidth = 3.dp
                            )
                            Column(Modifier.weight(1f)) {
                                Text("SEDANG MENCARI PASSWORD", color = AccentCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                Text("Proses berjalan di perangkat", color = TextSecondary, fontSize = 10.sp)
                            }
                        }
                    }
                    if (recoveryTotal > 0 || recoveryProgress.isNotBlank()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "Kandidat: $recoveryProgress",
                            color = AccentCyan,
                            fontSize = 11.sp
                        )
                        Text(
                            "Durasi: ${formatRecoveryDuration(recoveryElapsedMs)}",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                        val attemptsPerSecond = if (recoveryElapsedMs > 0L) {
                            recoveryDone * 1000.0 / recoveryElapsedMs
                        } else 0.0
                        Text(
                            "Kecepatan: ${String.format(Locale.US, "%.1f", attemptsPerSecond)} password/detik",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                        val remaining = if (attemptsPerSecond > 0.0 && recoveryTotal >= recoveryDone) {
                            (((recoveryTotal - recoveryDone) / attemptsPerSecond) * 1000.0).toLong()
                        } else null
                        Text(
                            "Estimasi sisa: ${remaining?.let(::formatRecoveryDuration) ?: "Menghitung..."}",
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    recoveredPassword?.let { password ->
                        Spacer(modifier = Modifier.height(10.dp))
                        Text("PASSWORD DITEMUKAN", color = AccentEmerald, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = SlateCanvas,
                            shape = RoundedCornerShape(10.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, AccentEmerald.copy(alpha = 0.55f))
                        ) {
                            Text(
                                if (password.isEmpty()) "(password kosong)" else password,
                                modifier = Modifier.padding(12.dp),
                                color = TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        TextButton(
                            onClick = {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("Password PDF", password))
                                Toast.makeText(context, "Password disalin", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Text("SALIN PASSWORD", color = AccentEmerald, fontSize = 10.sp)
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    CyberButton(
                        text = if (busy) "MENCARI PASSWORD..." else "MULAI PEMULIHAN",
                        enabled = !busy && selectedUri != null && (recoveryMode != 1 || wordlistUri != null),
                        onClick = {
                            val uri = selectedUri ?: return@CyberButton
                            recoveredPassword = null
                            recoveryProgress = "0 / 0"
                            recoveryDone = 0
                            recoveryTotal = 0
                            recoveryStartedAt = System.currentTimeMillis()
                            recoveryElapsedMs = 0L
                            runOperation {
                                val candidates = when (recoveryMode) {
                                    0 -> withContext(Dispatchers.Default) { buildBirthdayCandidates().asSequence() }
                                    1 -> {
                                        val listUri = wordlistUri ?: throw IllegalArgumentException("Pilih file wordlist terlebih dahulu.")
                                        withContext(Dispatchers.IO) {
                                            context.contentResolver.openInputStream(listUri)?.bufferedReader()?.useLines { lines ->
                                                lines.map { it.trimEnd('\r') }.filter { it.isNotEmpty() }.distinct().take(99_999).toList().asSequence()
                                            } ?: throw IllegalStateException("Wordlist tidak dapat dibaca.")
                                        }
                                    }
                                    else -> {
                                        val start = numberStart.toLongOrNull()
                                            ?: throw IllegalArgumentException("Angka awal tidak valid.")
                                        val end = numberEnd.toLongOrNull()
                                            ?: throw IllegalArgumentException("Angka akhir tidak valid.")
                                        if (start < 0 || end > 999_999 || end < start || end - start >= 1_000_000) {
                                            throw IllegalArgumentException("Rentang harus berada di antara 000000–999999 dan maksimal 1.000.000 kandidat.")
                                        }
                                        (start..end).asSequence().map { it.toString().padStart(6, '0') }
                                    }
                                }
                                val candidateCount = candidates.count()
                                recoveryTotal = candidateCount + 1
                                val result = PdfEngine.recoverPassword(
                                    context,
                                    uri,
                                    candidates,
                                    candidateCount,
                                    "${outputBase(uri)}_unlocked.pdf"
                                ) { done, total ->
                                    recoveryDone = done
                                    recoveryTotal = total
                                    recoveryProgress = "$done / $total"
                                }
                                recoveredPassword = result.second
                                recoveryElapsedMs = (System.currentTimeMillis() - recoveryStartedAt).coerceAtLeast(0L)
                                status = "Password ditemukan · ${result.third} percobaan · durasi ${formatRecoveryDuration(recoveryElapsedMs)}."
                                listOf(result.first)
                            }
                        }
                    )
                } else if (activeSubTool == 5) {
                    PdfCreateTool()
                } else if (activeSubTool == 0) {
                    Text("Gabungkan PDF", color = TextPrimary, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("Pilih PDF, foto, TXT, CSV, RTF, DOCX, XLSX, atau PPTX. Isi teks diekstrak menjadi halaman PDF sesuai urutan file.", color = TextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberSecondaryButton(
                        text = if (mergeUris.isEmpty()) "TAMBAH FILE" else "TAMBAH FILE LAGI (${mergeUris.size})",
                        onClick = { if (!busy) mergePicker.launch(arrayOf("*/*")) }
                    )
                    if (mergeUris.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${mergeUris.size} file dipilih · urutan menentukan halaman", color = TextSecondary, fontSize = 10.sp)
                            TextButton(onClick = {
                                if (!busy) {
                                    mergeUris.clear()
                                    status = null
                                    error = null
                                    lastOutputs = emptyList()
                                }
                            }, enabled = !busy) {
                                Text("HAPUS SEMUA", color = AccentRose, fontSize = 10.sp)
                            }
                        }
                        mergeUris.forEachIndexed { index, uri ->
                            val name = sourceName(uri)
                            val supported = PdfCreateEngine.supportedExtension(name)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        (index + 1).toString() + ". " + name,
                                        color = TextPrimary,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        if (supported) "Siap dikonversi / digabung" else "Format belum didukung",
                                        color = if (supported) AccentEmerald else AccentRose,
                                        fontSize = 9.sp
                                    )
                                }
                                IconButton(onClick = { moveMergeUri(index, -1) }, enabled = !busy && index > 0) {
                                    Icon(Icons.Default.ArrowUpward, contentDescription = "Naik", tint = TextSecondary)
                                }
                                IconButton(onClick = { moveMergeUri(index, 1) }, enabled = !busy && index < mergeUris.lastIndex) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = "Turun", tint = TextSecondary)
                                }
                                IconButton(onClick = {
                                    mergeUris.removeAt(index)
                                    status = null
                                    lastOutputs = emptyList()
                                }, enabled = !busy) {
                                    Icon(Icons.Default.Delete, contentDescription = "Hapus file", tint = AccentRose)
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberButton(
                        text = if (busy) "MEMPROSES..." else "GABUNGKAN SEKARANG",
                        enabled = !busy && mergeUris.isNotEmpty() && mergeUris.all { PdfCreateEngine.supportedExtension(sourceName(it)) },
                        onClick = {
                            runOperation {
                                listOf(PdfCreateEngine.create(context, mergeUris.toList(), "Gabungan_${System.currentTimeMillis()}.pdf"))
                            }
                        }
                    )
                } else {
                    Text(
                        when (activeSubTool) {
                            1 -> "Pisahkan PDF"
                            2 -> "Putar Halaman"
                            3 -> "Kunci PDF"
                            else -> "Kompres PDF"
                        },
                        color = TextPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        when (activeSubTool) {
                            1 -> "Kosongkan rentang untuk memisahkan setiap halaman menjadi file sendiri."
                            2 -> "Rotasi diterapkan ke seluruh halaman."
                            3 -> "PDF dienkripsi AES-256. Password tidak disimpan di perangkat."
                            else -> "Setiap halaman dirender ulang sebagai JPEG lalu disusun menjadi PDF baru."
                        },
                        color = TextSecondary,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberSecondaryButton(
                        text = if (selectedUri == null) "PILIH FILE PDF" else sourceName(selectedUri),
                        onClick = { if (!busy) singlePicker.launch(arrayOf("application/pdf")) }
                    )

                    if (activeSubTool == 1) {
                        Spacer(modifier = Modifier.height(12.dp))
                        CyberTextField(
                            value = pageRange,
                            onValueChange = { pageRange = it },
                            label = "Rentang halaman",
                            placeholder = "contoh: 1-3, 5, 8-10 (kosong = semua halaman)"
                        )
                    }

                    if (activeSubTool == 2) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(90, 180, 270).forEach { degree ->
                                FilterChip(
                                    selected = rotateDegrees == degree,
                                    onClick = { rotateDegrees = degree },
                                    label = { Text("$degree°") }
                                )
                            }
                        }
                    }

                    if (activeSubTool == 3) {
                        Spacer(modifier = Modifier.height(12.dp))
                        CyberTextField(
                            value = userPassword,
                            onValueChange = { userPassword = it },
                            label = "Password pengguna (min. 8 karakter)",
                            placeholder = "Wajib diisi",
                            visualTransformation = PasswordVisualTransformation()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        CyberTextField(
                            value = ownerPassword,
                            onValueChange = { ownerPassword = it },
                            label = "Password owner (opsional)",
                            placeholder = "Kosongkan = sama dengan password pengguna",
                            visualTransformation = PasswordVisualTransformation()
                        )
                    }

                    if (activeSubTool == 4) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf("Kecil" to 0, "Sedang" to 1, "Tinggi" to 2).forEach { profile ->
                                FilterChip(
                                    selected = compressProfile == profile.second,
                                    onClick = { compressProfile = profile.second },
                                    label = { Text(profile.first) }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    CyberButton(
                        text = if (busy) "MEMPROSES..." else when (activeSubTool) {
                            1 -> "PISAHKAN PDF"
                            2 -> "PUTAR PDF"
                            3 -> "KUNCI PDF"
                            else -> "KOMPRES PDF"
                        },
                        enabled = !busy && selectedUri != null,
                        onClick = {
                            val uri = selectedUri ?: return@CyberButton
                            runOperation {
                                when (activeSubTool) {
                                    1 -> PdfEngine.split(
                                        context,
                                        uri,
                                        pageRange,
                                        "${outputBase(uri)}_split.pdf"
                                    )
                                    2 -> listOf(
                                        PdfEngine.rotate(
                                            context,
                                            uri,
                                            rotateDegrees,
                                            "${outputBase(uri)}_rotated.pdf"
                                        )
                                    )
                                    3 -> try {
                                        listOf(
                                            PdfEngine.protect(
                                                context,
                                                uri,
                                                userPassword,
                                                ownerPassword,
                                                "${outputBase(uri)}_locked.pdf"
                                            )
                                        )
                                    } finally {
                                        userPassword = ""
                                        ownerPassword = ""
                                    }
                                    else -> {
                                        val (dpi, quality) = when (compressProfile) {
                                            0 -> 72 to 35
                                            2 -> 160 to 60
                                            else -> 120 to 45
                                        }
                                        val result = PdfEngine.compress(
                                            context,
                                            uri,
                                            dpi,
                                            quality,
                                            "${outputBase(uri)}_compressed.pdf"
                                        )
                                        val before = result.second
                                        val after = withContext(Dispatchers.IO) {
                                            MediaStoreSaver.fileSize(context, result.first)
                                        }
                                        if (before > 0) {
                                            status = "Ukuran: ${formatBytes(before)} → ${formatBytes(after)}"
                                        }
                                        listOf(result.first)
                                    }
                                }
                            }
                        }
                    )
                }
            }
        }

        if (status != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AccentEmerald.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = AccentEmerald)
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(status!!, color = AccentEmerald, fontSize = 12.sp)
                    }
                }
            }
        }

        if (error != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = AccentRoseSoft,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(error!!, color = AccentRose, fontSize = 12.sp, modifier = Modifier.padding(14.dp))
                }
            }
        }

        if (lastOutputs.isNotEmpty()) {
            item {
                CyberCard(borderColor = AccentCyan) {
                    Text("Hasil", color = TextPrimary, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    lastOutputs.forEach { uri ->
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.PictureAsPdf, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                MediaStoreSaver.displayName(context, uri) ?: uri.lastPathSegment ?: "PDF",
                                color = TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { sharePdf(context, uri) }) {
                                Icon(Icons.Default.Share, contentDescription = "Bagikan", tint = AccentCyan, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun sharePdf(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/pdf"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan PDF"))
}

private fun buildBirthdayCandidates(): List<String> {
    val calendar = Calendar.getInstance().apply {
        clear()
        set(1960, Calendar.JANUARY, 1, 0, 0, 0)
    }
    val endExclusive = Calendar.getInstance().apply {
        clear()
        set(2028, Calendar.JANUARY, 1, 0, 0, 0)
    }
    val candidates = ArrayList<String>(24_837)
    while (calendar.before(endExclusive)) {
        candidates += String.format(
            Locale.US,
            "%02d%02d%04d",
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.YEAR)
        )
        calendar.add(Calendar.DAY_OF_MONTH, 1)
    }
    return candidates
}

private fun formatRecoveryDuration(milliseconds: Long): String {
    val seconds = (milliseconds / 1000L).coerceAtLeast(0L)
    val hours = seconds / 3600L
    val minutes = (seconds % 3600L) / 60L
    val remainingSeconds = seconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, remainingSeconds)
    } else {
        String.format(Locale.US, "%02d:%02d", minutes, remainingSeconds)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0) return "0 B"
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format("%.2f MB", mb)
        kb >= 1.0 -> String.format("%.1f KB", kb)
        else -> "$bytes B"
    }
}
