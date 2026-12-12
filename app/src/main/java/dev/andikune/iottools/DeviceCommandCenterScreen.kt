package dev.andikune.iottools

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.telephony.TelephonyManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SystemUpdateAlt
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import dev.andikune.iottools.tools.common.DownloadService
import dev.andikune.iottools.tools.common.StorageAccess
import java.net.NetworkInterface
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

private val DashboardCard = Color(0xFF121D2D)
private val DashboardBorder = Color(0xFF263B55)
private val DashboardCyan = Color(0xFF65D5F5)
private val DashboardGreen = Color(0xFF63D6A3)
private val DashboardAmber = Color(0xFFFFC46B)
private val DashboardPurple = Color(0xFFB9A0FF)

private data class DeviceSnapshot(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val apiLevel: Int,
    val securityPatch: String,
    val kernel: String,
    val cpuCores: Int,
    val cpuArchitecture: String,
    val cpuMaxFrequency: String,
    val totalRam: Long,
    val availableRam: Long,
    val totalStorage: Long,
    val availableStorage: Long,
    val batteryPercent: Int,
    val batteryTemperature: String,
    val charging: Boolean,
    val screenResolution: String,
    val density: String,
    val refreshRate: String,
    val networkType: String,
    val localIp: String,
    val uptime: String
)

private data class SavedUpdateApk(val file: File) {
    val name: String get() = file.name
    val size: Long get() = file.length()
}

private data class WeatherSnapshot(
    val city: String,
    val temperature: Double,
    val feelsLike: Double,
    val humidity: Int,
    val windSpeed: Double,
    val description: String,
    val isDay: Boolean
)

private data class NetworkSpeedTestResult(
    val downloadMbps: Double,
    val uploadMbps: Double,
    val pingMs: Double,
    val jitterMs: Double,
    val dataUsedBytes: Long,
    val measuredAt: Long
)

private const val NETWORK_SPEED_TEST_PREFS = "network_speed_test"

private val speedTestClient = OkHttpClient.Builder()
    .connectTimeout(12, TimeUnit.SECONDS)
    .readTimeout(25, TimeUnit.SECONDS)
    .callTimeout(60, TimeUnit.SECONDS)
    .build()

private fun loadNetworkSpeedTestResult(context: Context): NetworkSpeedTestResult? {
    val prefs = context.getSharedPreferences(NETWORK_SPEED_TEST_PREFS, Context.MODE_PRIVATE)
    if (!prefs.contains("download_mbps")) return null
    return NetworkSpeedTestResult(
        downloadMbps = prefs.getFloat("download_mbps", 0f).toDouble(),
        uploadMbps = prefs.getFloat("upload_mbps", 0f).toDouble(),
        pingMs = prefs.getFloat("ping_ms", 0f).toDouble(),
        jitterMs = prefs.getFloat("jitter_ms", 0f).toDouble(),
        dataUsedBytes = prefs.getLong("data_used_bytes", 0L),
        measuredAt = prefs.getLong("measured_at", 0L)
    )
}

private fun saveNetworkSpeedTestResult(context: Context, result: NetworkSpeedTestResult) {
    context.getSharedPreferences(NETWORK_SPEED_TEST_PREFS, Context.MODE_PRIVATE).edit()
        .putFloat("download_mbps", result.downloadMbps.toFloat())
        .putFloat("upload_mbps", result.uploadMbps.toFloat())
        .putFloat("ping_ms", result.pingMs.toFloat())
        .putFloat("jitter_ms", result.jitterMs.toFloat())
        .putLong("data_used_bytes", result.dataUsedBytes)
        .putLong("measured_at", result.measuredAt)
        .apply()
}

private suspend fun executeSpeedTestRequest(request: Request): Pair<Long, Long> =
    suspendCancellableCoroutine { continuation ->
        val call = speedTestClient.newCall(request)
        val startedAt = android.os.SystemClock.elapsedRealtime()
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                try {
                    response.use {
                        if (!it.isSuccessful) error("Server pengujian merespons HTTP ${it.code}.")
                        var receivedBytes = 0L
                        it.body?.byteStream()?.use { input ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                receivedBytes += count
                            }
                        }
                        val elapsedMs = (android.os.SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1L)
                        if (continuation.isActive) continuation.resumeWith(Result.success(receivedBytes to elapsedMs))
                    }
                } catch (e: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(e)
                }
            }
        })
    }

private suspend fun runNetworkSpeedTest(
    onStage: (String) -> Unit,
    onProgress: (Float) -> Unit
): NetworkSpeedTestResult {
    val startedAt = android.os.SystemClock.elapsedRealtime()
    var dataUsed = 0L
    val pingSamples = mutableListOf<Double>()

    repeat(4) { index ->
        onStage("Mengukur ping • ${index + 1}/4")
        val request = Request.Builder()
            .url("https://speed.cloudflare.com/__down?bytes=1&probe=${System.nanoTime()}")
            .header("Cache-Control", "no-cache")
            .build()
        val (received, elapsedMs) = executeSpeedTestRequest(request)
        dataUsed += received + 1L
        if (index > 0) pingSamples += elapsedMs.toDouble()
        onProgress(0.06f + (index + 1) * 0.035f)
    }

    val downloadSpeeds = mutableListOf<Double>()
    val downloadSizes = listOf(1_000_000L, 8_000_000L)
    downloadSizes.forEachIndexed { index, bytes ->
        onStage(if (index == 0) "Mengukur download • tahap awal" else "Mengukur download • pengukuran utama")
        val request = Request.Builder()
            .url("https://speed.cloudflare.com/__down?bytes=$bytes&probe=${System.nanoTime()}")
            .header("Cache-Control", "no-cache")
            .build()
        val (received, elapsedMs) = executeSpeedTestRequest(request)
        if (received <= 0L) error("Data download kosong dari server pengujian.")
        dataUsed += received
        downloadSpeeds += received * 8.0 / (elapsedMs * 1_000.0)
        onProgress(0.20f + (index + 1) * 0.17f)
    }

    val uploadSpeeds = mutableListOf<Double>()
    val uploadSizes = listOf(1_000_000, 4_000_000)
    uploadSizes.forEachIndexed { index, bytes ->
        onStage(if (index == 0) "Mengukur upload • tahap awal" else "Mengukur upload • pengukuran utama")
        val payload = ByteArray(bytes)
        val body = payload.toRequestBody("application/octet-stream".toMediaType())
        val request = Request.Builder()
            .url("https://speed.cloudflare.com/__up?bytes=$bytes")
            .post(body)
            .header("Cache-Control", "no-cache")
            .build()
        val (_, elapsedMs) = executeSpeedTestRequest(request)
        dataUsed += bytes.toLong()
        uploadSpeeds += bytes * 8.0 / (elapsedMs * 1_000.0)
        onProgress(0.54f + (index + 1) * 0.22f)
    }

    val jitter = pingSamples.zipWithNext { first, second -> kotlin.math.abs(second - first) }
        .average().takeIf { it.isFinite() } ?: 0.0
    onStage("Menyelesaikan hasil pengujian")
    onProgress(1f)
    return NetworkSpeedTestResult(
        downloadMbps = downloadSpeeds.maxOrNull() ?: error("Pengukuran download tidak menghasilkan data."),
        uploadMbps = uploadSpeeds.maxOrNull() ?: error("Pengukuran upload tidak menghasilkan data."),
        pingMs = pingSamples.minOrNull() ?: 0.0,
        jitterMs = jitter,
        dataUsedBytes = dataUsed,
        measuredAt = System.currentTimeMillis()
    )
}

private val weatherClient = OkHttpClient.Builder()
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(8, TimeUnit.SECONDS)
    .callTimeout(15, TimeUnit.SECONDS)
    .build()

@Composable
fun DeviceCommandCenterScreen(onUpdateDialogVisibility: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(readDeviceSnapshot(context)) }
    var city by remember { mutableStateOf("Jakarta") }
    var weather by remember { mutableStateOf<WeatherSnapshot?>(null) }
    var weatherLoading by remember { mutableStateOf(false) }
    var weatherError by remember { mutableStateOf<String?>(null) }
    var currentTime by remember { mutableStateOf(System.currentTimeMillis()) }
    var networkExpanded by remember { mutableStateOf(false) }
    var downloadSpeedMbps by remember { mutableStateOf(0.0) }
    var uploadSpeedMbps by remember { mutableStateOf(0.0) }
    var networkRxBytes by remember { mutableStateOf(TrafficStats.getTotalRxBytes()) }
    var networkTxBytes by remember { mutableStateOf(TrafficStats.getTotalTxBytes()) }
    var networkDetails by remember { mutableStateOf(readNetworkDetails(context)) }
    var speedTestResult by remember { mutableStateOf(loadNetworkSpeedTestResult(context)) }
    var showSpeedTestDialog by remember { mutableStateOf(false) }
    var showDeviceDetails by remember { mutableStateOf(false) }
    var showSecurityCheck by remember { mutableStateOf(false) }
    var showUniversalFastCharging by remember { mutableStateOf(false) }
    var speedTestRunning by remember { mutableStateOf(false) }
    var speedTestStage by remember { mutableStateOf("Menyiapkan pengujian") }
    var speedTestProgress by remember { mutableStateOf(0f) }
    var speedTestError by remember { mutableStateOf<String?>(null) }
    var speedTestJob by remember { mutableStateOf<Job?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var updateCheckResult by remember { mutableStateOf<UpdateCheckResult?>(null) }
    var updateCheckError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(showUpdateDialog) {
        onUpdateDialogVisibility(showUpdateDialog)
    }
    DisposableEffect(Unit) {
        onDispose { onUpdateDialogVisibility(false) }
    }
    val updateDownloadState by UpdateApkDownloadController.state.collectAsState()
    var savedApks by remember { mutableStateOf<List<SavedUpdateApk>>(emptyList()) }
    val updatePrefs = remember { context.getSharedPreferences("idtools_update_prefs", Context.MODE_PRIVATE) }

    fun startNetworkSpeedTest() {
        if (speedTestRunning) return
        speedTestError = null
        speedTestProgress = 0f
        speedTestStage = "Menyiapkan pengujian"
        showSpeedTestDialog = true
        speedTestRunning = true
        speedTestJob = scope.launch {
            try {
                val result = runNetworkSpeedTest(
                    onStage = { speedTestStage = it },
                    onProgress = { speedTestProgress = it.coerceIn(0f, 1f) }
                )
                speedTestResult = result
                saveNetworkSpeedTestResult(context, result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                speedTestError = e.message ?: "Pengujian kecepatan gagal. Periksa koneksi internet."
            } finally {
                speedTestRunning = false
                speedTestJob = null
            }
        }
    }

    suspend fun checkForUpdates(showResult: Boolean = true) {
        if (isCheckingUpdate) return
        isCheckingUpdate = true
        updateCheckError = null
        updateCheckResult = null
        try {
            val result = withContext(Dispatchers.IO) { UpdateChecker.check(BuildConfig.VERSION_NAME) }
            updateCheckResult = result
            if (result.updateAvailable && updatePrefs.getString("skipped_version", null) != result.latestVersion) {
                onUpdateDialogVisibility(true)
                showUpdateDialog = true
            } else if (showResult) {
                onUpdateDialogVisibility(true)
                showUpdateDialog = true
            }
            updatePrefs.edit().putLong("last_check_ms", System.currentTimeMillis()).apply()
        } catch (e: Exception) {
            updateCheckError = e.message ?: "Tidak dapat menghubungi GitHub."
            if (showResult) {
                onUpdateDialogVisibility(true)
                showUpdateDialog = true
            }
        } finally {
            isCheckingUpdate = false
        }
    }

    fun beginUpdateDownload() {
        val result = updateCheckResult ?: return
        val url = result.apkDownloadUrl ?: return
        if (!StorageAccess.hasDirectFileAccess(context)) {
            StorageAccess.requestDirectFileAccess(context)
            updateCheckError = "Izin penyimpanan diperlukan. Aktifkan izin tersebut, lalu tekan Unduh APK lagi."
            return
        }
        updateCheckError = null
        UpdateApkDownloadController.start(context, url, result.latestVersion)
    }

    fun installSavedApk(saved: SavedUpdateApk) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Toast.makeText(context, "Aktifkan izin instalasi dari sumber ini, lalu tekan ikon Pasang lagi.", Toast.LENGTH_LONG).show()
                return
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", saved.file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(context, "Tidak dapat membuka pemasang Android: ${e.message ?: "kesalahan"}", Toast.LENGTH_LONG).show()
        }
    }

    fun installDownloadedUpdate() {
        val saved = updateDownloadState.result?.takeIf { it.version == updateCheckResult?.latestVersion } ?: return
        val uri = saved.file?.let {
            FileProvider.getUriForFile(context, "${context.packageName}.provider", it)
        } ?: saved.uri
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Toast.makeText(context, "Aktifkan izin instalasi dari sumber ini, lalu tekan Pasang lagi.", Toast.LENGTH_LONG).show()
                return
            }
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(context, "Tidak dapat membuka pemasang Android: ${e.message ?: "kesalahan"}", Toast.LENGTH_LONG).show()
        }
    }

    suspend fun loadWeather() {
        weatherLoading = true
        weatherError = null
        val result = withContext(Dispatchers.IO) { fetchWeather(city.trim()) }
        result.onSuccess { weather = it }
            .onFailure { weatherError = it.message ?: "Cuaca belum dapat dimuat." }
        weatherLoading = false
    }

    LaunchedEffect(Unit) {
        loadWeather()
    }
    LaunchedEffect(Unit) { savedApks = loadSavedUpdateApks() }
    LaunchedEffect(updateDownloadState.result) {
        savedApks = loadSavedUpdateApks(updateDownloadState.result)
    }
    LaunchedEffect(Unit) {
        // Selalu periksa release saat dashboard dibuka, lalu ulangi selama aplikasi aktif.
        checkForUpdates(showResult = false)
        while (true) {
            delay(30 * 60 * 1000L)
            checkForUpdates(showResult = false)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            currentTime = System.currentTimeMillis()
            snapshot = readDeviceSnapshot(context)
            delay(5_000)
        }
    }
    LaunchedEffect(Unit) {
        var previousRx = TrafficStats.getTotalRxBytes()
        var previousTx = TrafficStats.getTotalTxBytes()
        var previousTime = android.os.SystemClock.elapsedRealtime()
        while (true) {
            delay(1_000)
            val now = android.os.SystemClock.elapsedRealtime()
            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()
            val elapsed = (now - previousTime).coerceAtLeast(1L)
            if (rx >= 0L && previousRx >= 0L) {
                downloadSpeedMbps = ((rx - previousRx).coerceAtLeast(0L) * 8.0) / (elapsed * 1_000.0)
                networkRxBytes = rx
            }
            if (tx >= 0L && previousTx >= 0L) {
                uploadSpeedMbps = ((tx - previousTx).coerceAtLeast(0L) * 8.0) / (elapsed * 1_000.0)
                networkTxBytes = tx
            }
            previousRx = rx
            previousTx = tx
            previousTime = now
            networkDetails = readNetworkDetails(context)
        }
    }

    if (showSpeedTestDialog) {
        Dialog(
            onDismissRequest = {
                if (speedTestRunning) speedTestJob?.cancel()
                showSpeedTestDialog = false
            }
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().widthIn(max = 440.dp)
                    .border(1.dp, Color(0xFF31516B), RoundedCornerShape(24.dp))
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(15.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("TOP SPEED TEST", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                            Text("Pengukuran melalui server Cloudflare", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                        }
                        IconButton(onClick = {
                            if (speedTestRunning) speedTestJob?.cancel()
                            showSpeedTestDialog = false
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "Tutup", tint = Color(0xFF9BAEC3))
                        }
                    }

                    if (speedTestRunning) {
                        Box(Modifier.size(112.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(
                                progress = speedTestProgress,
                                modifier = Modifier.fillMaxSize(),
                                color = DashboardCyan,
                                trackColor = Color(0xFF29435A),
                                strokeWidth = 7.dp
                            )
                            Icon(Icons.Default.Speed, contentDescription = null, tint = DashboardGreen, modifier = Modifier.size(42.dp))
                        }
                        AnimatedContent(targetState = speedTestStage, label = "speedTestStage") { stage ->
                            Text(stage, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        LinearProgressIndicator(
                            progress = speedTestProgress,
                            modifier = Modifier.fillMaxWidth(),
                            color = DashboardCyan,
                            trackColor = Color(0xFF29435A)
                        )
                        Text("Pengujian memakai kuota internet. Perkiraan transfer sekitar 14 MB.", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                        TextButton(onClick = {
                            speedTestJob?.cancel()
                            showSpeedTestDialog = false
                        }) { Text("Batalkan pengujian", color = Color(0xFFFFB4A9)) }
                    } else if (speedTestError != null) {
                        Icon(Icons.Default.NetworkCheck, contentDescription = null, tint = Color(0xFFFFB4A9), modifier = Modifier.size(38.dp))
                        Text("Pengujian tidak berhasil", color = Color.White, fontWeight = FontWeight.Bold)
                        Text(speedTestError.orEmpty(), color = Color(0xFFFFB4A9), fontSize = 12.sp)
                        Text("Hasil terakhir yang berhasil tetap tersimpan di Network Monitor.", color = Color(0xFF9BAEC3), fontSize = 11.sp)
                        Button(onClick = { startNetworkSpeedTest() }, modifier = Modifier.fillMaxWidth()) { Text("Coba lagi") }
                        TextButton(onClick = { showSpeedTestDialog = false }) { Text("Tutup", color = Color(0xFF9BAEC3)) }
                    } else {
                        val result = speedTestResult
                        if (result != null) {
                            Text("PENGUJIAN SELESAI", color = DashboardGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Column(
                                    Modifier.weight(1f).background(Color(0xFF0D1D2D), RoundedCornerShape(14.dp)).padding(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(Icons.Default.ArrowDownward, null, tint = DashboardGreen)
                                    Text("DOWNLOAD MAX", color = Color(0xFF9BAEC3), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    Text(String.format(Locale.US, "%.2f", result.downloadMbps), color = DashboardGreen, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                    Text("Mbps", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                                }
                                Column(
                                    Modifier.weight(1f).background(Color(0xFF0D1D2D), RoundedCornerShape(14.dp)).padding(12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(Icons.Default.ArrowUpward, null, tint = DashboardCyan)
                                    Text("UPLOAD MAX", color = Color(0xFF9BAEC3), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                    Text(String.format(Locale.US, "%.2f", result.uploadMbps), color = DashboardCyan, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                                    Text("Mbps", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Ping  ${String.format(Locale.US, "%.0f ms", result.pingMs)}", color = Color.White, fontSize = 11.sp)
                                Text("Jitter  ${String.format(Locale.US, "%.0f ms", result.jitterMs)}", color = Color.White, fontSize = 11.sp)
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Data terpakai", color = Color(0xFF9BAEC3), fontSize = 11.sp)
                                Text(dashboardFormatBytes(result.dataUsedBytes), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text("Skor adalah kecepatan tertinggi yang terukur pada sesi ini, bukan batas maksimum absolut jaringan.", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                            Button(onClick = { startNetworkSpeedTest() }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Uji kembali")
                            }
                            TextButton(onClick = { showSpeedTestDialog = false }) { Text("Tutup", color = Color(0xFF9BAEC3)) }
                        } else {
                            Text("Belum ada hasil pengujian.", color = Color(0xFF9BAEC3), fontSize = 12.sp)
                            Button(onClick = { startNetworkSpeedTest() }, modifier = Modifier.fillMaxWidth()) { Text("Mulai pengujian") }
                            TextButton(onClick = { showSpeedTestDialog = false }) { Text("Tutup", color = Color(0xFF9BAEC3)) }
                        }
                    }
                }
            }
        }
    }

    val dateText = remember(currentTime) {
        java.text.SimpleDateFormat("EEEE, dd MMMM yyyy", Locale("id", "ID")).format(java.util.Date(currentTime))
    }
    val timeText = remember(currentTime) {
        java.text.SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(java.util.Date(currentTime))
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF0A1422), Color(0xFF080D16), Color(0xFF0C1725)))
        ),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(DashboardGreen, CircleShape))
                    Spacer(Modifier.width(8.dp))
                    Text("DEVICE COMMAND CENTER", color = DashboardGreen, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
                }
                Text("Selamat datang", color = Color.White, fontSize = 25.sp, fontWeight = FontWeight.Bold)
                Text("Ringkasan perangkat dan kondisi terkini", color = Color(0xFF9BAEC3), fontSize = 13.sp)
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF17283C)),
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, DashboardBorder, RoundedCornerShape(22.dp))
            ) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(dateText.uppercase(Locale("id", "ID")), color = Color(0xFFA8BCD0), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(timeText, color = Color.White, fontSize = 38.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Text("Waktu perangkat", color = Color(0xFF9BAEC3), fontSize = 12.sp)
                    }
                    Box(Modifier.size(58.dp).background(Color(0xFF213B53), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Smartphone, null, tint = DashboardCyan, modifier = Modifier.size(30.dp))
                    }
                }
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
                    .border(1.dp, Color(0xFF31516B), RoundedCornerShape(20.dp))
                    .clickable { networkExpanded = !networkExpanded }
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("NETWORK MONITOR", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 1.sp)
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.size(7.dp).background(DashboardGreen, CircleShape))
                        Spacer(Modifier.width(5.dp))
                        Text("LIVE", color = DashboardGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ArrowDownward, null, tint = DashboardGreen, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("DOWNLOAD", color = Color(0xFF9BAEC3), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(formatNetworkSpeed(downloadSpeedMbps), color = DashboardGreen, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ArrowUpward, null, tint = DashboardCyan, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("UPLOAD", color = Color(0xFF9BAEC3), fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(formatNetworkSpeed(uploadSpeedMbps), color = DashboardCyan, fontSize = 21.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                    Button(
                        onClick = { startNetworkSpeedTest() },
                        enabled = !speedTestRunning,
                        modifier = Modifier.fillMaxWidth().height(42.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF213B53)),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Speed, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(if (speedTestRunning) "PENGUJIAN BERJALAN" else "TOP SPEED TEST", fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.7.sp)
                    }
                    speedTestResult?.let { result ->
                        Column(
                            Modifier.fillMaxWidth()
                                .shadow(5.dp, RoundedCornerShape(12.dp))
                                .background(Color(0xFF0D1D2D), RoundedCornerShape(12.dp))
                                .border(1.dp, Color(0xFFB85C87), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("HASIL TOP SPEED TERAKHIR", color = Color(0xFF9BAEC3), fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text("Download", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                                    Text(formatNetworkSpeed(result.downloadMbps), color = Color(0xFFFF75B7), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text("Upload", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                                    Text(formatNetworkSpeed(result.uploadMbps), color = Color(0xFFFF75B7), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                Column(Modifier.weight(0.8f)) {
                                    Text("Ping", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                                    Text(String.format(Locale.US, "%.0f ms", result.pingMs), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (networkExpanded) "Tutup detail" else "Lihat selengkapnya", color = Color(0xFF9BAEC3), fontSize = 11.sp)
                        Spacer(Modifier.weight(1f))
                        Icon(if (networkExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null, tint = Color(0xFF9BAEC3))
                    }
                    if (networkExpanded) {
                        androidx.compose.material3.HorizontalDivider(color = DashboardBorder)
                        InfoRow("Jenis jaringan", networkDetails.type)
                        InfoRow("Operator / ISP", networkDetails.provider)
                        InfoRow("Nama Wi-Fi", networkDetails.wifiName)
                        InfoRow("IP lokal", networkDetails.localIp)
                        InfoRow("Kekuatan sinyal", networkDetails.signal)
                        InfoRow("Total download sejak perangkat menyala", if (networkRxBytes >= 0L) dashboardFormatBytes(networkRxBytes) else "Tidak tersedia")
                        InfoRow("Total upload sejak perangkat menyala", if (networkTxBytes >= 0L) dashboardFormatBytes(networkTxBytes) else "Tidak tersedia")
                    }
                }
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF31516B), RoundedCornerShape(20.dp))
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (weather?.isDay == false) Icons.Default.CloudQueue else Icons.Default.WbSunny, null, tint = DashboardAmber)
                        Spacer(Modifier.width(8.dp))
                        Text("CUACA", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 1.sp)
                        Spacer(Modifier.weight(1f))
                        if (weatherLoading) CircularProgressIndicator(Modifier.size(18.dp), color = DashboardCyan, strokeWidth = 2.dp)
                        else Button(
                            onClick = { scope.launch { loadWeather() } },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF24435C)),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Icon(Icons.Default.Refresh, null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Muat ulang", fontSize = 11.sp)
                        }
                    }
                    OutlinedTextField(
                        value = city,
                        onValueChange = { city = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Kota untuk prakiraan cuaca") },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        trailingIcon = {
                            if (city.isNotEmpty()) {
                                IconButton(onClick = { city = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Hapus isi kolom", tint = Color(0xFF9BAEC3))
                                }
                            }
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White, unfocusedTextColor = Color.White,
                            focusedBorderColor = DashboardCyan, unfocusedBorderColor = DashboardBorder,
                            focusedLabelColor = DashboardCyan, unfocusedLabelColor = Color(0xFF9BAEC3)
                        )
                    )
                    Button(
                        onClick = { scope.launch { loadWeather() } },
                        enabled = !weatherLoading && city.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF286080)),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Cari cuaca") }
                    if (weather != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(weather!!.city, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                                Text(weather!!.description, color = Color(0xFFB5C8D9), fontSize = 13.sp)
                            }
                            Text(String.format(Locale.getDefault(), "%.1f°", weather!!.temperature), color = Color.White, fontSize = 35.sp, fontWeight = FontWeight.Bold)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            WeatherMetric("Terasa", String.format(Locale.getDefault(), "%.1f°", weather!!.feelsLike))
                            WeatherMetric("Lembap", "${weather!!.humidity}%")
                            WeatherMetric("Angin", String.format(Locale.getDefault(), "%.1f km/j", weather!!.windSpeed))
                        }
                    } else if (weatherError != null) {
                        Text(weatherError!!, color = Color(0xFFFFB4A9), fontSize = 12.sp)
                    } else if (!weatherLoading) {
                        Text("Masukkan kota untuk memuat prakiraan cuaca.", color = Color(0xFF9BAEC3), fontSize = 12.sp)
                    }
                }
            }
        }
        item {
            SectionHeading("STATUS PERANGKAT", "Diperbarui otomatis setiap 5 detik")
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth().height(226.dp),
                userScrollEnabled = false,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item { MetricCard("Baterai", "${snapshot.batteryPercent}%", if (snapshot.charging) "Sedang mengisi" else snapshot.batteryTemperature, Icons.Default.BatteryChargingFull, DashboardGreen) }
                item { MetricCard("RAM tersedia", dashboardFormatBytes(snapshot.availableRam), "Dari ${dashboardFormatBytes(snapshot.totalRam)}", Icons.Default.Memory, DashboardPurple) }
                item { MetricCard("Penyimpanan kosong", dashboardFormatBytes(snapshot.availableStorage), "Dari ${dashboardFormatBytes(snapshot.totalStorage)}", Icons.Default.SdStorage, DashboardAmber) }
                item { MetricCard("Jaringan", snapshot.networkType, snapshot.localIp, Icons.Default.NetworkCheck, DashboardCyan) }
            }
        }
        item {
            SecurityCheckHomeCard(onClick = { showSecurityCheck = true })
        }
        item {
            UniversalFastChargingHomeCard(onClick = { showUniversalFastCharging = true })
        }
        item {
            SectionHeading("IDENTITAS PERANGKAT", "Ringkasan perangkat")
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF31516B), RoundedCornerShape(18.dp))
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(42.dp).background(Color(0xFF213B53), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Smartphone, null, tint = DashboardCyan, modifier = Modifier.size(23.dp))
                        }
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                "${snapshot.manufacturer} ${snapshot.model}".trim(),
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "Android ${snapshot.androidVersion} • API ${snapshot.apiLevel}",
                                color = Color(0xFF9BAEC3),
                                fontSize = 11.sp
                            )
                        }
                    }
                    Button(
                        onClick = { showDeviceDetails = true },
                        modifier = Modifier.fillMaxWidth().height(40.dp),
                        shape = RoundedCornerShape(11.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF213B53)),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 5.dp)
                    ) {
                        Text("Selengkapnya", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(17.dp))
                    }
                }
            }
        }
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, DashboardBorder, RoundedCornerShape(20.dp))
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("CEK UPDATE", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 1.sp)
                        Text("Periksa versi terbaru iD-Tools Dev14", color = Color(0xFF9BAEC3), fontSize = 12.sp)
                    }
                    Button(
                        onClick = { scope.launch { checkForUpdates(showResult = true) } },
                        enabled = !isCheckingUpdate,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF286080))
                    ) {
                        if (isCheckingUpdate) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Cek Update", fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().border(1.dp, DashboardBorder, RoundedCornerShape(20.dp))) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("APK YANG SUDAH DIUNDUH", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { savedApks = loadSavedUpdateApks(updateDownloadState.result) }) { Icon(Icons.Default.Refresh, contentDescription = "Muat ulang daftar APK", tint = DashboardCyan) }
                    }
                    if (savedApks.isEmpty()) Text("Belum ada APK yang dapat ditampilkan dari folder Pembaruan Aplikasi.", color = Color(0xFF9BAEC3), fontSize = 12.sp)
                    else savedApks.forEach { saved ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(saved.name, color = Color.White, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(formatUpdateBytes(saved.size), color = Color(0xFF9BAEC3), fontSize = 11.sp)
                            }
                            IconButton(onClick = { installSavedApk(saved) }) { Icon(Icons.Default.SystemUpdateAlt, contentDescription = "Pasang APK", tint = DashboardGreen) }
                            IconButton(onClick = {
                                if (runCatching { saved.file.delete() }.getOrDefault(false)) { savedApks = loadSavedUpdateApks(); Toast.makeText(context, "APK dihapus.", Toast.LENGTH_SHORT).show() }
                                else Toast.makeText(context, "APK tidak dapat dihapus.", Toast.LENGTH_SHORT).show()
                            }) { Icon(Icons.Default.Delete, contentDescription = "Hapus APK", tint = Color(0xFFFF8A80)) }
                        }
                    }
                }
            }
        }
    }

    if (showSecurityCheck) {
        SecurityCheckScreen(onClose = { showSecurityCheck = false })
    }

    if (showUniversalFastCharging) {
        UniversalFastChargingScreen(onClose = { showUniversalFastCharging = false })
    }

    if (showDeviceDetails) {
        AlertDialog(
            onDismissRequest = { showDeviceDetails = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Smartphone, null, tint = DashboardCyan)
                    Spacer(Modifier.width(8.dp))
                    Text("Identitas Perangkat")
                }
            },
            text = {
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("IDENTITAS", color = DashboardCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    InfoCard {
                        InfoRow("Pabrikan", snapshot.manufacturer)
                        InfoRow("Model", snapshot.model)
                        InfoRow("Android", "Android ${snapshot.androidVersion} (API ${snapshot.apiLevel})")
                        InfoRow("Security patch", snapshot.securityPatch)
                        InfoRow("Kernel", snapshot.kernel)
                    }
                    Text("PROSESOR", color = DashboardCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    InfoCard {
                        InfoRow("Core tersedia", snapshot.cpuCores.toString())
                        InfoRow("Arsitektur", snapshot.cpuArchitecture)
                        InfoRow("Frekuensi maksimum", snapshot.cpuMaxFrequency)
                    }
                    Text("MEMORI & PENYIMPANAN", color = DashboardCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    InfoCard {
                        InfoRow("RAM total", dashboardFormatBytes(snapshot.totalRam))
                        InfoRow("RAM tersedia", dashboardFormatBytes(snapshot.availableRam))
                        InfoRow("Penyimpanan total", dashboardFormatBytes(snapshot.totalStorage))
                        InfoRow("Penyimpanan tersedia", dashboardFormatBytes(snapshot.availableStorage))
                    }
                    Text("LAYAR", color = DashboardCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    InfoCard {
                        InfoRow("Resolusi", snapshot.screenResolution)
                        InfoRow("Kepadatan", snapshot.density)
                        InfoRow("Refresh rate", snapshot.refreshRate)
                    }
                    Text("BATERAI & SISTEM", color = DashboardCyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
                    InfoCard {
                        InfoRow("Baterai", "${snapshot.batteryPercent}%")
                        InfoRow("Suhu baterai", snapshot.batteryTemperature)
                        InfoRow("Status pengisian", if (snapshot.charging) "Mengisi / penuh" else "Tidak mengisi")
                        InfoRow("Jaringan", snapshot.networkType)
                        InfoRow("IP lokal", snapshot.localIp)
                        InfoRow("Uptime", snapshot.uptime)
                    }
                    Text(
                        "Data dibaca langsung dari Android. Sebagian detail hardware dapat dibatasi oleh vendor atau versi sistem.",
                        color = Color(0xFF8296AA),
                        fontSize = 10.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showDeviceDetails = false }) { Text("Tutup") }
            },
            containerColor = Color(0xFF14283A),
            titleContentColor = Color.White,
            textContentColor = Color(0xFFD3DFEA)
        )
    }

    if (showUpdateDialog) {
        val result = updateCheckResult
        val downloadedCurrentVersion = result?.let {
            updateDownloadState.result?.version == it.latestVersion
        } == true
        AlertDialog(
            onDismissRequest = { if (!updateDownloadState.isDownloading) showUpdateDialog = false },
            title = {
                Text(
                    when {
                        updateDownloadState.errorMessage != null -> "Unduhan gagal"
                        updateCheckError != null -> "Pemeriksaan gagal"
                        result?.updateAvailable == true -> "Update tersedia"
                        result != null -> "Aplikasi sudah terbaru"
                        else -> "Cek update"
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(when {
                        updateDownloadState.errorMessage != null -> updateDownloadState.errorMessage!!
                        updateCheckError != null -> updateCheckError!!
                        result?.updateAvailable == true ->
                            "Versi terpasang: ${result.currentVersion}\nVersi GitHub terbaru: ${result.latestVersion}\n\nPembaruan tersedia untuk diunduh."
                        result != null ->
                            "Versi terpasang: ${result.currentVersion}\nVersi GitHub terbaru: ${result.latestVersion}\n\nTidak ada pembaruan. Aplikasi ini sudah versi paling baru."
                        else -> "Hasil pemeriksaan belum tersedia. Silakan cek kembali."
                    })
                    if (result?.updateAvailable == true) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("DESKRIPSI PEMBARUAN", color = DashboardCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                            val description = result.releaseNotes.ifBlank {
                                "Pembaruan versi ${result.latestVersion} tersedia. Catatan rilis belum diisi pada halaman GitHub untuk versi ini."
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                    val commitDetails = result.commitDetails.ifBlank {
                                    "Rincian commit belum tersedia dari catatan rilis maupun riwayat GitHub."
                                }
                                Text(description, color = Color(0xFFD3DFEA), fontSize = 13.sp, lineHeight = 19.sp)
                                Text("DETAIL COMMIT", color = DashboardCyan, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                                Text(
                                    commitDetails,
                                    color = Color(0xFFB8C9D9),
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp
                                )
                                TextButton(onClick = {
                                    val copyContent = "DESKRIPSI PEMBARUAN\n$description\n\nDETAIL COMMIT\n$commitDetails"
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("Rincian pembaruan iD-Tools", copyContent))
                                    Toast.makeText(context, "Deskripsi dan detail commit disalin", Toast.LENGTH_SHORT).show()
                                }) {
                                    Text("Salin deskripsi & detail commit")
                                }
                            }
                        }
                    }
                    if (updateDownloadState.isDownloading) {
                        val totalLabel = if (updateDownloadState.totalBytes > 0L) formatUpdateBytes(updateDownloadState.totalBytes) else "ukuran belum diketahui"
                        Text("Mengunduh APK: ${formatUpdateBytes(updateDownloadState.downloadedBytes)} / $totalLabel")
                        Text("Kecepatan: ${formatUpdateSpeed(updateDownloadState.bytesPerSecond)}", color = Color(0xFF9BAEC3), fontSize = 12.sp)
                        if (updateDownloadState.totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { (updateDownloadState.downloadedBytes.toFloat() / updateDownloadState.totalBytes).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (downloadedCurrentVersion) {
                        Text("APK selesai diunduh dan siap dipasang.")
                        Text("Lokasi: Penyimpanan Internal/IO Tools/Pembaruan Aplikasi", color = Color(0xFF9BAEC3), fontSize = 11.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = result?.updateAvailable == true && !updateDownloadState.isDownloading, onClick = {
                    if (downloadedCurrentVersion) installDownloadedUpdate() else beginUpdateDownload()
                }) { Text(if (downloadedCurrentVersion) "Pasang" else if (updateDownloadState.isDownloading) "Mengunduh…" else "Unduh APK") }
            },
            dismissButton = {
                if (result?.updateAvailable == true) {
                    Row {
                        if (updateDownloadState.isDownloading) {
                            TextButton(onClick = { UpdateApkDownloadController.cancel() }) { Text("Batalkan") }
                        } else {
                            TextButton(onClick = {
                                updatePrefs.edit().putString("skipped_version", result.latestVersion).apply()
                                showUpdateDialog = false
                            }) { Text("Abaikan versi") }
                            TextButton(onClick = { showUpdateDialog = false }) { Text("Nanti") }
                        }
                    }
                } else TextButton(onClick = { showUpdateDialog = false }) { Text("Tutup") }
            }
        )
    }
}

private data class NetworkDetailsSnapshot(
    val type: String,
    val provider: String,
    val wifiName: String,
    val localIp: String,
    val signal: String
)

private fun readNetworkDetails(context: Context): NetworkDetailsSnapshot {
    val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
    val isWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    val isCellular = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    val type = when {
        capabilities == null -> "Offline"
        isWifi -> "Wi-Fi"
        isCellular -> "Data seluler"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "Terhubung"
    }
    val provider = if (isCellular) {
        runCatching {
            (context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager)
                .networkOperatorName?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: "Operator tidak tersedia"
    } else if (isWifi) {
        "ISP Wi-Fi tidak disediakan Android"
    } else {
        "Tidak tersedia"
    }
    val wifiName = if (isWifi) {
        runCatching {
            val info = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo
            info.ssid?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }?.trim('"')
        }.getOrNull() ?: "Nama Wi-Fi tidak tersedia"
    } else {
        "Tidak terhubung ke Wi-Fi"
    }
    val localIp = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it.hostAddress?.contains(':') == false }
            ?.hostAddress ?: "Tidak tersedia"
    }.getOrDefault("Tidak tersedia")
    val signal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isWifi) {
        val dbm = capabilities?.signalStrength ?: Int.MIN_VALUE
        if (dbm in -127..-1) "$dbm dBm" else "Tidak tersedia"
    } else {
        "Tidak tersedia dari sistem"
    }
    return NetworkDetailsSnapshot(type, provider, wifiName, localIp, signal)
}

private fun formatNetworkSpeed(mbps: Double): String = when {
    !mbps.isFinite() || mbps <= 0.0 -> "0 Kbps"
    mbps < 0.01 -> String.format(Locale.US, "%.0f Kbps", mbps * 1_000.0)
    else -> String.format(Locale.US, "%.2f Mbps", mbps)
}

@Composable
private fun WeatherMetric(label: String, value: String) {
    Column {
        Text(label, color = Color(0xFF9BAEC3), fontSize = 10.sp)
        Text(value, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SectionHeading(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Text(subtitle, color = Color(0xFF8296AA), fontSize = 11.sp)
    }
}

@Composable
private fun MetricCard(title: String, value: String, detail: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tint: Color) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DashboardCard),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxSize().border(1.dp, DashboardBorder, RoundedCornerShape(16.dp))
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(20.dp))
            Column {
                Text(title, color = Color(0xFF9BAEC3), fontSize = 10.sp)
                Text(value, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(detail, color = Color(0xFF8296AA), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun InfoCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = DashboardCard),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, DashboardBorder, RoundedCornerShape(16.dp))
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), content = content)
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, color = Color(0xFF9BAEC3), fontSize = 12.sp, modifier = Modifier.weight(0.9f))
        Text(value, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1.1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun readDeviceSnapshot(context: Context): DeviceSnapshot {
    val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 0
    val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
    val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

    val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
    val memoryInfo = ActivityManager.MemoryInfo().also(activityManager::getMemoryInfo)
    val stat = StatFs(Environment.getDataDirectory().absolutePath)
    val totalStorage = stat.totalBytes
    val availableStorage = stat.availableBytes
    val metrics = context.resources.displayMetrics
    val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
    val networkType = when {
        capabilities == null -> "Offline"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Seluler"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
        else -> "Terhubung"
    }
    val ip = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { !it.isLoopbackAddress && it.hostAddress?.contains(':') == false }
            ?.hostAddress ?: "Tidak tersedia"
    }.getOrDefault("Tidak tersedia")
    val maxFrequency = runCatching {
        File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq").readText().trim().toLong() / 1000
    }.getOrNull()?.let { "${it} MHz" } ?: "Tidak tersedia"
    val uptimeMinutes = android.os.SystemClock.elapsedRealtime() / 60_000
    val uptime = "${uptimeMinutes / 1440}h ${(uptimeMinutes % 1440) / 60}j ${uptimeMinutes % 60}m"

    return DeviceSnapshot(
        manufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() },
        model = Build.MODEL.orEmpty(),
        androidVersion = Build.VERSION.RELEASE.orEmpty(),
        apiLevel = Build.VERSION.SDK_INT,
        securityPatch = Build.VERSION.SECURITY_PATCH ?: "Tidak tersedia",
        kernel = System.getProperty("os.version") ?: "Tidak tersedia",
        cpuCores = Runtime.getRuntime().availableProcessors(),
        cpuArchitecture = Build.SUPPORTED_ABIS.firstOrNull() ?: "Tidak tersedia",
        cpuMaxFrequency = maxFrequency,
        totalRam = memoryInfo.totalMem,
        availableRam = memoryInfo.availMem,
        totalStorage = totalStorage,
        availableStorage = availableStorage,
        batteryPercent = batteryPercent,
        batteryTemperature = if (tempTenths >= 0) String.format(Locale.getDefault(), "%.1f°C", tempTenths / 10f) else "Suhu tidak tersedia",
        charging = charging,
        screenResolution = "${metrics.widthPixels} × ${metrics.heightPixels}",
        density = String.format(Locale.getDefault(), "%.1f dpi", metrics.densityDpi.toFloat()),
        refreshRate = runCatching {
            @Suppress("DEPRECATION")
            val display = (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay
            String.format(Locale.getDefault(), "%.0f Hz", display.refreshRate)
        }.getOrDefault("Tidak tersedia"),
        networkType = networkType,
        localIp = ip,
        uptime = uptime
    )
}

internal fun dashboardFormatBytes(bytes: Long): String {
    if (bytes < 0) return "Tidak tersedia"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.US, "%.1f %s", value, units[unit])
}

private suspend fun fetchWeather(city: String): Result<WeatherSnapshot> = runCatching {
    require(city.isNotBlank()) { "Nama kota wajib diisi." }
    val encodedCity = URLEncoder.encode(city, "UTF-8")
    val geocodeUrl = "https://geocoding-api.open-meteo.com/v1/search?name=$encodedCity&count=1&language=id&format=json"
    val geocode = executeJson(geocodeUrl)
    val place = geocode.optJSONArray("results")?.optJSONObject(0)
        ?: error("Kota tidak ditemukan. Coba nama kota lain.")
    val latitude = place.getDouble("latitude")
    val longitude = place.getDouble("longitude")
    val displayCity = listOfNotNull(place.optString("name").takeIf { it.isNotBlank() }, place.optString("admin1").takeIf { it.isNotBlank() }).distinct().joinToString(", ")
    val forecastUrl = "https://api.open-meteo.com/v1/forecast?latitude=$latitude&longitude=$longitude&current=temperature_2m,relative_humidity_2m,apparent_temperature,is_day,weather_code,wind_speed_10m&timezone=auto"
    val current = executeJson(forecastUrl).getJSONObject("current")
    WeatherSnapshot(
        city = displayCity.ifBlank { city },
        temperature = current.getDouble("temperature_2m"),
        feelsLike = current.getDouble("apparent_temperature"),
        humidity = current.getInt("relative_humidity_2m"),
        windSpeed = current.getDouble("wind_speed_10m"),
        description = dashboardWeatherDescription(current.getInt("weather_code")),
        isDay = current.optInt("is_day", 1) == 1
    )
}

private fun executeJson(url: String): JSONObject {
    val request = Request.Builder().url(url).header("Accept", "application/json").build()
    weatherClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("Layanan cuaca merespons HTTP ${response.code}.")
        val body = response.body?.string()?.takeIf { it.length <= 512_000 }
            ?: error("Respons cuaca kosong atau terlalu besar.")
        return JSONObject(body)
    }
}

internal fun dashboardWeatherDescription(code: Int): String = when (code) {
    0 -> "Cerah"
    1 -> "Cerah berawan"
    2 -> "Berawan sebagian"
    3 -> "Mendung"
    45, 48 -> "Berkabut"
    51, 53, 55 -> "Gerimis"
    56, 57 -> "Gerimis membeku"
    61, 63, 65 -> "Hujan"
    66, 67 -> "Hujan membeku"
    71, 73, 75, 77 -> "Salju"
    80, 81, 82 -> "Hujan lokal"
    85, 86 -> "Hujan salju"
    95 -> "Badai petir"
    96, 99 -> "Badai petir dan hujan es"
    else -> "Kondisi tidak diketahui"
}

private fun formatUpdateBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val mb = bytes / (1024.0 * 1024.0)
    return when {
        mb >= 1024.0 -> String.format(Locale.US, "%.2f GB", mb / 1024.0)
        mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
        else -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    }
}

private fun formatUpdateSpeed(bytesPerSecond: Long): String =
    if (bytesPerSecond <= 0L) "Menghitung..." else "${formatUpdateBytes(bytesPerSecond)}/s"


private fun loadSavedUpdateApks(
    latestDownload: UpdateApkDownloadResult? = null
): List<SavedUpdateApk> = runCatching {
    val folder = StorageAccess.updateDirectory()
    val folderFiles = if (folder.isDirectory) {
        folder.listFiles().orEmpty()
            .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
    } else emptyList()
    // The download controller is the authoritative source for the just-verified file.
    // Include it even if directory enumeration is temporarily stale on scoped-storage devices.
    val justDownloaded = latestDownload?.file?.takeIf {
        it.isFile && it.length() > 0L && it.extension.equals("apk", ignoreCase = true)
    }
    (folderFiles + listOfNotNull(justDownloaded))
        .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        .sortedByDescending { it.lastModified() }
        .map(::SavedUpdateApk)
}.getOrDefault(emptyList())
