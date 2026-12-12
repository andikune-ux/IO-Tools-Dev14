package dev.andikune.iottools

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private data class SecurityFinding(
    val category: String, val title: String, val detail: String,
    val severity: String, val packageName: String? = null, val filePath: String? = null
)
private data class SecurityScanResult(
    val findings: List<SecurityFinding>, val appCount: Int, val fileCount: Int,
    val notes: List<String>, val fileAccess: Boolean
) {
    val highCount get() = findings.count { it.severity == "Tinggi" }
    val reviewCount get() = findings.count { it.severity == "Perlu ditinjau" }
}

private fun scanSecurityLocally(context: Context): SecurityScanResult {
    val pm = context.packageManager
    val findings = mutableListOf<SecurityFinding>()
    val notes = mutableListOf<String>()
    val packages = runCatching { pm.getInstalledPackages(PackageManager.GET_PERMISSIONS) }.getOrDefault(emptyList())
    val sensitive = mapOf(
        "android.permission.READ_SMS" to "SMS", "android.permission.SEND_SMS" to "kirim SMS",
        "android.permission.READ_CALL_LOG" to "riwayat panggilan", "android.permission.READ_CONTACTS" to "kontak",
        "android.permission.RECORD_AUDIO" to "mikrofon", "android.permission.CAMERA" to "kamera",
        "android.permission.ACCESS_FINE_LOCATION" to "lokasi presisi",
        "android.permission.MANAGE_EXTERNAL_STORAGE" to "semua file",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "instalasi APK",
        "android.permission.SYSTEM_ALERT_WINDOW" to "overlay"
    )
    packages.forEach { info ->
        val app = info.applicationInfo ?: return@forEach
        val pkg = info.packageName
        if (pkg == context.packageName) return@forEach
        val system = app.flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        if (system) return@forEach
        val installer = runCatching { if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName else pm.getInstallerPackageName(pkg) }.getOrNull()
        val permissions = info.requestedPermissions.orEmpty().mapNotNull { sensitive[it] }.distinct()
        val risky = permissions.size >= 4 || (permissions.size >= 3 && permissions.any { it == "SMS" || it == "semua file" || it == "instalasi APK" })
        if (installer != "com.android.vending" && risky) {
            val label = runCatching { pm.getApplicationLabel(app).toString() }.getOrDefault(pkg)
            findings += SecurityFinding("Izin aplikasi", label, "Sumber pemasang tidak terverifikasi dan meminta izin sensitif: " + permissions.joinToString(", ") + ". Perlu dicocokkan dengan fungsi aplikasi.", "Sedang", pkg)
        }
    }
    val modulePaths = listOf("/data/adb/modules", "/data/adb/magisk", "/system/framework/XposedBridge.jar").filter { File(it).exists() }
    if (modulePaths.isNotEmpty()) findings += SecurityFinding("Modul / modifikasi sistem", "Indikator modul terdeteksi", "Modul tidak otomatis berbahaya. Periksa asal dan modul yang aktif: " + modulePaths.joinToString(", "), "Sedang")
    if (Build.TAGS?.contains("test-keys", ignoreCase = true) == true) findings += SecurityFinding("Integritas sistem", "Firmware menggunakan test-keys", "Dapat menandakan firmware pengujian atau modifikasi; bukan bukti malware.", "Sedang")
    val canScanFiles = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()
    var fileCount = 0
    if (canScanFiles) {
        val roots = listOf(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)).distinctBy { it.absolutePath }
        val tokens = listOf("keylogger", "stealer", "trojan", "backdoor", "ransom")
        var visited = 0
        roots.forEach { root -> if (root.exists()) root.walkTopDown().forEach fileLoop@{ file ->
            if (visited >= 2500) return@fileLoop
            visited++
            if (!file.isFile) return@fileLoop
            fileCount++
            val token = tokens.firstOrNull { file.name.lowercase(Locale.ROOT).contains(it) }
            if (token != null) findings += SecurityFinding("File perlu diperiksa", file.name, "Nama file memuat pola mencurigakan: " + token + ". Nama bukan bukti malware; verifikasi sebelum menghapus.", "Sedang", filePath = file.absolutePath)
        } }
    }
    if (!canScanFiles) notes += "Pemindaian file dilewati karena izin penyimpanan belum tersedia."
    if (findings.isEmpty()) notes += "Tidak ditemukan indikator ancaman dari pemeriksaan lokal yang tersedia."
    return SecurityScanResult(findings.distinctBy { it.category + ":" + it.packageName + ":" + it.filePath + ":" + it.title }, packages.size, fileCount, notes, canScanFiles)
}
@Composable
fun SecurityCheckHomeCard(onClick: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF31516B), RoundedCornerShape(20.dp))) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).background(Color(0xFF213B53), CircleShape), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Shield, null, tint = Color(0xFF8ED9BD), modifier = Modifier.size(23.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("CEK KEAMANAN", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text("Periksa aplikasi, izin, file, dan sistem", color = Color(0xFF9BAEC3), fontSize = 11.sp)
            }
            Button(onClick = onClick, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF24513F))) {
                Text("Periksa", fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun SecurityCheckScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SecurityScanResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingDelete by remember { mutableStateOf<SecurityFinding?>(null) }
    var selectedCategory by remember { mutableStateOf("Sedang") }
    fun startScan() {
        if (scanning) return
        scanning = true
        error = null
        scope.launch {
            try { result = withContext(Dispatchers.IO) { scanSecurityLocally(context) } }
            catch (e: Exception) { error = e.message ?: "Pemindaian gagal." }
            finally { scanning = false }
        }
    }
    val findings = result?.findings.orEmpty()
    val dangerous = findings.filter { it.severity == "Berbahaya" }
    val medium = findings.filter { it.severity == "Sedang" }
    val selected = when (selectedCategory) { "Berbahaya" -> dangerous; "Sedang" -> medium; else -> emptyList() }
    val safeCount = if (result != null && dangerous.isEmpty() && medium.isEmpty()) 1 else 0
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF0A1422)) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Security, null, tint = Color(0xFF8ED9BD), modifier = Modifier.size(25.dp))
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text("CEK KEAMANAN", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text("Analisis lokal • tanpa unggah data", color = Color(0xFF9BAEC3), fontSize = 11.sp)
                    }
                    TextButton(onClick = onClose) { Text("Tutup") }
                }
                Spacer(Modifier.height(12.dp))
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text(when { scanning -> "Sedang memindai perangkat…"; result == null -> "Periksa keamanan perangkat"; dangerous.isNotEmpty() -> dangerous.size.toString() + " temuan berbahaya"; medium.isNotEmpty() -> medium.size.toString() + " temuan perlu ditinjau"; else -> "Tidak ditemukan indikator ancaman" }, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xFF8ED9BD))
                        Button(onClick = { startScan() }, enabled = !scanning, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF24513F))) {
                            if (scanning) CircularProgressIndicator(Modifier.size(17.dp), color = Color.White, strokeWidth = 2.dp) else Icon(Icons.Default.Security, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(7.dp))
                            Text(if (result == null) "Pindai Manual" else "Pindai Ulang")
                        }
                        result?.let { Text(it.appCount.toString() + " aplikasi diperiksa • " + it.fileCount + " file diperiksa", color = Color(0xFF9BAEC3), fontSize = 10.sp) }
                    }
                }
                error?.let { Text(it, color = Color(0xFFFFB4A9), fontSize = 12.sp, modifier = Modifier.padding(vertical = 8.dp)) }
                if (result == null) {
                    Text("Tekan Pindai Manual untuk memulai pemeriksaan. Pemindaian offline menggunakan indikator lokal, bukan verifikasi antivirus berbasis signature atau reputasi cloud.", color = Color(0xFF9BAEC3), fontSize = 12.sp, modifier = Modifier.padding(top = 12.dp))
                } else {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                        if (dangerous.isNotEmpty()) {
                            item { Text("ANCAMAN — TINDAK LANJUT", color = Color(0xFFFF8A80), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
                            items(dangerous) { finding -> SecurityFindingCard(finding,
                                onUninstall = { pkg -> runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                                onDetails = { pkg -> runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                                onDelete = { pendingDelete = finding }) }
                        }
                        item {
                            Text("KATEGORI KEAMANAN", color = Color(0xFF8ED9BD), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("Berbahaya", "Sedang", "Aman").forEach { category ->
                                    val count = when (category) { "Berbahaya" -> dangerous.size; "Sedang" -> medium.size; else -> safeCount }
                                    val tint = when (category) { "Berbahaya" -> Color(0xFFFF8A80); "Sedang" -> Color(0xFFFFD18A); else -> Color(0xFF8ED9BD) }
                                    val active = selectedCategory == category
                                    Surface(onClick = { selectedCategory = category }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp), color = if (active) tint.copy(alpha = 0.20f) else Color(0xFF14283A), border = androidx.compose.foundation.BorderStroke(1.dp, if (active) tint else Color(0xFF29435A))) {
                                        Column(Modifier.padding(vertical = 10.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(category, color = tint, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            Text(count.toString(), color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                        if (selectedCategory == "Aman") {
                            item { Text(if (safeCount > 0) "Tidak ditemukan indikator ancaman dalam pemeriksaan ini." else "Tidak ada item yang perlu ditampilkan pada kategori Aman.", color = Color(0xFFB9C9D8), fontSize = 12.sp) }
                        } else if (selected.isEmpty()) {
                            item { Text(if (selectedCategory == "Berbahaya") "Tidak ada temuan berbahaya yang terverifikasi." else "Tidak ada temuan sedang.", color = Color(0xFFB9C9D8), fontSize = 12.sp) }
                        } else {
                            items(selected) { finding -> SecurityFindingCard(finding,
                                onUninstall = { pkg -> runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                                onDetails = { pkg -> runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                                onDelete = { pendingDelete = finding }) }
                        }
                        item { Text("CATATAN PEMINDAIAN", color = Color(0xFF8ED9BD), fontSize = 10.sp, fontWeight = FontWeight.Bold); result!!.notes.forEach { Text("• " + it, color = Color(0xFFB9C9D8), fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp)) } }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF213B53))) { Text("Keamanan", fontSize = 11.sp) }
                    Button(onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF213B53))) { Text("Aksesibilitas", fontSize = 11.sp) }
                }
            }
        }
    }
    pendingDelete?.let { finding -> AlertDialog(onDismissRequest = { pendingDelete = null }, title = { Text("Hapus file?") }, text = { Text("Hapus " + finding.title + " dari penyimpanan? Tindakan ini tidak dapat dibatalkan.") }, confirmButton = { TextButton(onClick = {
        val deleted = finding.filePath?.let { runCatching { File(it).delete() }.getOrDefault(false) } == true
        pendingDelete = null
        if (deleted) startScan() else error = "File tidak dapat dihapus. Periksa izin penyimpanan."
    }) { Text("Hapus") } }, dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Batal") } }) }
}

@Composable
private fun SecurityFindingCard(finding: SecurityFinding, onUninstall: (String) -> Unit, onDetails: (String) -> Unit, onDelete: () -> Unit) {
    val tint = if (finding.severity == "Berbahaya") Color(0xFFFF8A80) else Color(0xFFFFD18A)
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF29435A), RoundedCornerShape(14.dp))) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (finding.severity == "Berbahaya") Icons.Default.Warning else Icons.Default.Apps, null, tint = tint, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(7.dp)); Text(finding.category.uppercase(Locale.ROOT), color = tint, fontSize = 9.sp, fontWeight = FontWeight.Bold); Spacer(Modifier.weight(1f)); Text(finding.severity, color = tint, fontSize = 9.sp)
            }
            Text(finding.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(finding.detail, color = Color(0xFFB9C9D8), fontSize = 11.sp)
            Row {
                finding.packageName?.let { pkg -> TextButton(onClick = { onUninstall(pkg) }) { Icon(Icons.Default.Delete, null, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(4.dp)); Text("Uninstall", fontSize = 10.sp) }; TextButton(onClick = { onDetails(pkg) }) { Text("Detail aplikasi", fontSize = 10.sp) } }
                if (finding.filePath != null) TextButton(onClick = onDelete) { Icon(Icons.Default.Delete, null, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(4.dp)); Text("Hapus file", fontSize = 10.sp) }
            }
        }
    }
}
