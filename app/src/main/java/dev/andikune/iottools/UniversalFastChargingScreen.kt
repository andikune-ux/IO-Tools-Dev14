package dev.andikune.iottools

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private data class ChargingSnapshot(
    val percent: Int,
    val charging: Boolean,
    val full: Boolean,
    val temperatureC: Float?,
    val batteryVoltageV: Float?,
    val currentMilliAmp: Float?,
    val estimatedBatteryPowerW: Float?,
    val powerSource: String,
    val modelName: String,
    val ratedMaximumW: Int?
)

private fun readChargingSnapshot(context: Context): ChargingSnapshot {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val percent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else 0
    val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
    val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
    val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
    val full = status == BatteryManager.BATTERY_STATUS_FULL

    val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
    val currentUa = runCatching {
        batteryManager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
    }.getOrNull()
    val currentMa = currentUa?.let { validatedChargingCurrentMilliAmp(it, charging) }
    val voltageV = voltageMv.takeIf { it in 2500..10000 }?.div(1000f)
    val batteryPowerW = if (currentMa != null && voltageV != null && charging) {
        (currentMa * voltageV / 1000f).takeIf { it in 0.01f..30f }
    } else null

    val modelIdentity = listOf(Build.MODEL, Build.DEVICE, Build.PRODUCT).joinToString(" ").uppercase(Locale.ROOT)
    val ratedMaximum = when {
        modelIdentity.split(Regex("[^A-Z0-9]+")).contains("RMX3710") -> 33
        modelIdentity.split(Regex("[^A-Z0-9]+")).contains("X6827") -> 18
        else -> null
    }
    val source = when (plugged) {
        BatteryManager.BATTERY_PLUGGED_USB -> "USB"
        BatteryManager.BATTERY_PLUGGED_AC -> "Adaptor AC"
        BatteryManager.BATTERY_PLUGGED_WIRELESS -> "Nirkabel"
        else -> if (charging || full) "Sumber daya tidak diketahui" else "Tidak terhubung"
    }

    return ChargingSnapshot(
        percent = percent,
        charging = charging,
        full = full,
        temperatureC = tempTenths.takeIf { it >= 0 }?.div(10f),
        batteryVoltageV = voltageV,
        currentMilliAmp = currentMa,
        estimatedBatteryPowerW = batteryPowerW,
        powerSource = source,
        modelName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
        ratedMaximumW = ratedMaximum
    )
}

@Composable
fun UniversalFastChargingHomeCard(onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, Color(0xFF31516B), RoundedCornerShape(20.dp))
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier.size(42.dp).background(Color(0xFF263B4D), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Bolt, contentDescription = null, tint = Color(0xFFF0C878), modifier = Modifier.size(24.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("UNIVERSAL FAST CHARGING", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                Text("Monitor daya, suhu, dan kompatibilitas charger", color = Color(0xFF9BAEC3), fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = onClick,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF344B5E))
            ) { Text("Buka", fontSize = 11.sp) }
        }
    }
}

@Composable
fun UniversalFastChargingScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(readChargingSnapshot(context)) }
    var compatibilityChecked by remember { mutableStateOf(false) }
    var phoneLimitInput by remember { mutableStateOf(snapshot.ratedMaximumW?.toString().orEmpty()) }
    var chargerLimitInput by remember { mutableStateOf("") }
    var bypassResult by remember { mutableStateOf<String?>(null) }
    var bypassAnimationState by remember { mutableStateOf("idle") }
    val sessionPrefs = remember(context) { context.getSharedPreferences("universal_fast_charging_sessions", Context.MODE_PRIVATE) }
    var sessionStartedAt by remember { mutableStateOf(sessionPrefs.getLong("active_start", 0L).coerceAtLeast(0L)) }
    var sessionStartPercent by remember { mutableStateOf(sessionPrefs.getInt("start_percent", -1)) }
    var lastObservedAt by remember { mutableStateOf(sessionPrefs.getLong("last_observed_at", sessionPrefs.getLong("active_start", 0L)).coerceAtLeast(0L)) }
    var lastObservedPercent by remember { mutableStateOf(sessionPrefs.getInt("last_observed_percent", -1)) }
    var sessionRecoveredAtLaunch by remember { mutableStateOf(sessionStartedAt > 0L && !snapshot.charging && !snapshot.full) }
    var sessionHistory by remember { mutableStateOf(sessionPrefs.getString("history", "[]") ?: "[]") }
    var bypassPercent by remember { mutableStateOf<Int?>(null) }
    var beforeRatePerHour by remember { mutableStateOf<Float?>(null) }
    var afterRatePerHour by remember { mutableStateOf<Float?>(null) }
    var lastRateSampleAt by remember { mutableStateOf(SystemClock.elapsedRealtime()) }
    var lastRateSamplePercent by remember { mutableStateOf(snapshot.percent) }
    var completedSessionDurationMs by remember { mutableStateOf(0L) }

    LaunchedEffect(bypassAnimationState) {
        if (bypassAnimationState == "checking") {
            delay(1400)
            bypassAnimationState = "complete"
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val next = readChargingSnapshot(context)
            val wallNow = System.currentTimeMillis()
            val now = SystemClock.elapsedRealtime()
            if (next.charging && sessionStartedAt == 0L) {
                sessionStartedAt = wallNow
                sessionStartPercent = next.percent
                lastObservedAt = wallNow
                lastObservedPercent = next.percent
                sessionRecoveredAtLaunch = false
                sessionPrefs.edit().putLong("active_start", sessionStartedAt).putInt("start_percent", sessionStartPercent).putLong("last_observed_at", lastObservedAt).putInt("last_observed_percent", lastObservedPercent).apply()
                completedSessionDurationMs = 0L
                bypassPercent = null
                beforeRatePerHour = null
                afterRatePerHour = null
                lastRateSampleAt = now
                lastRateSamplePercent = next.percent
            }
            if (next.charging && sessionStartedAt > 0L) {
                lastObservedAt = wallNow
                lastObservedPercent = next.percent
                sessionPrefs.edit().putLong("active_start", sessionStartedAt).putInt("start_percent", sessionStartPercent.coerceIn(0, 100)).putLong("last_observed_at", lastObservedAt).putInt("last_observed_percent", lastObservedPercent).apply()
            }
            if ((next.full || !next.charging) && sessionStartedAt > 0L) {
                val endedAt = if (sessionRecoveredAtLaunch) lastObservedAt.coerceAtLeast(sessionStartedAt) else wallNow
                val endPercent = if (sessionRecoveredAtLaunch && lastObservedPercent in 0..100) lastObservedPercent else next.percent
                val duration = (endedAt - sessionStartedAt).coerceAtLeast(0L)
                completedSessionDurationMs = duration
                val history = runCatching { JSONArray(sessionHistory) }.getOrElse { JSONArray() }
                val reason = when { next.full -> "full"; sessionRecoveredAtLaunch -> "unknown_gap"; else -> "disconnected" }
                history.put(JSONObject().put("startedAt", sessionStartedAt).put("endedAt", endedAt).put("startPercent", sessionStartPercent.takeIf { it in 0..100 } ?: endPercent).put("endPercent", endPercent).put("durationMs", duration).put("completed", next.full).put("endReason", reason))
                while (history.length() > 10) history.remove(0)
                sessionHistory = history.toString()
                sessionPrefs.edit().putString("history", sessionHistory).remove("active_start").remove("start_percent").remove("last_observed_at").remove("last_observed_percent").apply()
                sessionStartedAt = 0L
                sessionStartPercent = -1
                lastObservedAt = 0L
                lastObservedPercent = -1
                sessionRecoveredAtLaunch = false
            }
            if (next.charging && now - lastRateSampleAt >= 120_000L) {
                val rate = calculateObservedChargeRate(lastRateSamplePercent, next.percent, lastRateSampleAt, now)
                if (rate != null) {
                    if (bypassPercent == null) beforeRatePerHour = rate else afterRatePerHour = rate
                    lastRateSampleAt = now
                    lastRateSamplePercent = next.percent
                }
            }
            snapshot = next
            delay(5000)
        }
    }

    val chargingLabel = when {
        snapshot.full -> "Baterai penuh"
        snapshot.charging -> "Sedang mengisi"
        else -> "Tidak sedang mengisi"
    }
    val estimatedPower = snapshot.estimatedBatteryPowerW?.let {
        String.format(Locale.getDefault(), "%.2f W", it)
    } ?: "Tidak tersedia"
    val current = snapshot.currentMilliAmp?.let {
        String.format(Locale.getDefault(), "%.0f mA", it)
    } ?: "Tidak tersedia"
    val voltage = snapshot.batteryVoltageV?.let {
        String.format(Locale.getDefault(), "%.2f V", it)
    } ?: "Tidak tersedia"
    val temperature = snapshot.temperatureC?.let {
        String.format(Locale.getDefault(), "%.1f °C", it)
    } ?: "Tidak tersedia"
    val elapsedMs = if (sessionStartedAt > 0L) (System.currentTimeMillis() - sessionStartedAt).coerceAtLeast(0L) else completedSessionDurationMs
    fun durationLabel(ms: Long): String {
        val totalMinutes = (ms / 60_000L).coerceAtLeast(0L)
        return String.format(Locale.getDefault(), "%02d jam %02d menit", totalMinutes / 60L, totalMinutes % 60L)
    }
    fun remainingLabel(rate: Float?): String {
        if (rate == null || rate <= 0f || (!snapshot.charging && !snapshot.full) || snapshot.percent >= 100) return "Mengumpulkan data"
        val minutes = estimateRemainingChargeMinutes(snapshot.percent, rate) ?: return "Mengumpulkan data"
        return durationLabel(minutes * 60_000L)
    }
    val beforeSegment = (bypassPercent ?: snapshot.percent).coerceIn(0, snapshot.percent)
    val afterSegment = if (bypassPercent != null) (snapshot.percent - bypassPercent!!).coerceAtLeast(0) else 0
    val animatedPercent by animateFloatAsState(snapshot.percent.toFloat(), tween(650), label = "battery-percent")
    val animatedBefore by animateFloatAsState(beforeSegment.toFloat(), tween(700), label = "before-progress")
    val animatedAfter by animateFloatAsState(afterSegment.toFloat(), tween(700), label = "after-progress")

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF0A1422)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Bolt, contentDescription = null, tint = Color(0xFFF0C878), modifier = Modifier.size(26.dp))
                    Spacer(Modifier.size(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text("UNIVERSAL FAST CHARGING", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text("Monitor lokal • Non-Root", color = Color(0xFF9BAEC3), fontSize = 11.sp)
                    }
                    TextButton(onClick = onClose) { Text("Tutup") }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                    shape = RoundedCornerShape(18.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        AnimatedContent(targetState = chargingLabel, label = "charging-status") { label ->
                            Text(label.uppercase(Locale.ROOT), color = Color(0xFF9BAEC3), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text("${animatedPercent.toInt()}%", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.size(12.dp))
                            Text(snapshot.powerSource, color = Color(0xFFB8C7D6), fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
                        }
                        Row(Modifier.fillMaxWidth().height(10.dp).background(Color(0xFF34485B), RoundedCornerShape(50))) {
                            if (animatedBefore > 0f) Box(Modifier.weight(animatedBefore.coerceAtLeast(0.01f)).fillMaxSize().background(Color(0xFF55A9D8)))
                            if (animatedAfter > 0f) Box(Modifier.weight(animatedAfter.coerceAtLeast(0.01f)).fillMaxSize().background(Color(0xFF65D6A3)))
                            val remaining = (100f - animatedBefore - animatedAfter).coerceAtLeast(0f)
                            if (remaining > 0f) Box(Modifier.weight(remaining.coerceAtLeast(0.01f)).fillMaxSize())
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                if (bypassPercent == null) "Progres pengisian ${snapshot.percent}%" else "Sebelum ${beforeSegment}%",
                                color = Color(0xFF75BDE5), fontSize = 10.sp
                            )
                            if (bypassPercent != null) {
                                Text("Sesudah ${afterSegment}%", color = Color(0xFF65D6A3), fontSize = 10.sp)
                            }
                        }
                        Text("Target 100% • tersisa ${(100 - snapshot.percent).coerceAtLeast(0)}%", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                        Text(snapshot.modelName, color = Color(0xFFB8C7D6), fontSize = 12.sp)
                    }
                }

                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("DURASI & ESTIMASI PENGISIAN", color = Color(0xFF8ED9BD), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Durasi sesi", color = Color(0xFF9BAEC3), fontSize = 11.sp)
                            Text(
                                if (sessionStartedAt > 0L || completedSessionDurationMs > 0L) durationLabel(elapsedMs)
                                else if (snapshot.full) "Sudah penuh (durasi tidak tercatat)"
                                else "Belum mengisi",
                                color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Estimasi sebelum titik uji", color = Color(0xFF75BDE5), fontSize = 11.sp)
                            Text(remainingLabel(beforeRatePerHour), color = Color.White, fontSize = 11.sp)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Estimasi setelah titik uji", color = Color(0xFF65D6A3), fontSize = 11.sp)
                            Text(remainingLabel(afterRatePerHour), color = Color.White, fontSize = 11.sp)
                        }
                        Text("Estimasi memakai perubahan persentase yang teramati. Android melaporkan level baterai dalam bilangan bulat pada perangkat ini; angka desimal tidak dibuat-buat.", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                        Text("Riwayat sesi tersimpan lokal di perangkat (maksimal 10 sesi).", color = Color(0xFF8ED9BD), fontSize = 9.sp)
                    }
                }
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)), shape = RoundedCornerShape(16.dp)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("RIWAYAT PENGISIAN", color = Color(0xFF8ED9BD), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        val history = runCatching { JSONArray(sessionHistory) }.getOrElse { JSONArray() }
                        if (history.length() == 0) {
                            Text("Belum ada sesi pengisian yang selesai direkam.", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                        } else {
                            for (index in history.length() - 1 downTo 0) {
                                val item = history.optJSONObject(index) ?: continue
                                val start = item.optInt("startPercent", -1)
                                val end = item.optInt("endPercent", -1)
                                val duration = item.optLong("durationMs", 0L)
                                val status = when (item.optString("endReason")) { "full" -> "Penuh"; "unknown_gap" -> "Waktu akhir tidak diketahui"; else -> "Terputus" }
                                Text("$start% → $end% • ${durationLabel(duration)} • $status", color = Color(0xFFB8C7D6), fontSize = 10.sp)
                            }
                        }
                    }
                }

                Text("PEMANTAUAN BATERAI", color = Color(0xFF8ED9BD), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    ChargingMetricCard("Estimasi daya baterai", estimatedPower, Icons.Default.Speed, Modifier.weight(1f))
                    ChargingMetricCard("Arus baterai", current, Icons.Default.Bolt, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    ChargingMetricCard("Tegangan baterai", voltage, Icons.Default.Cable, Modifier.weight(1f))
                    ChargingMetricCard("Suhu baterai", temperature, Icons.Default.Thermostat, Modifier.weight(1f))
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("UJI KOMPATIBILITAS CHARGER BEDA MEREK", color = Color(0xFFF0C878), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        Text(bypassPercent?.let { "Titik pembanding tercatat pada ${it}%." } ?: "Titik pembanding belum dicatat.", color = Color(0xFF9BAEC3), fontSize = 10.sp)
                        Text(
                            "Masukkan batas maksimum pengisian HP dan daya maksimum adaptor dari spesifikasi resminya. Berlaku untuk semua merek; nilai yang tidak dikenali tidak akan ditebak.",
                            color = Color(0xFFB8C7D6), fontSize = 11.sp
                        )
                        OutlinedTextField(
                            value = phoneLimitInput,
                            onValueChange = { phoneLimitInput = it.filter(Char::isDigit).take(3) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Batas maksimum HP (W)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        OutlinedTextField(
                            value = chargerLimitInput,
                            onValueChange = { chargerLimitInput = it.filter(Char::isDigit).take(3) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Daya maksimum adaptor (W)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                        )
                        Button(
                            onClick = {
                                bypassAnimationState = "checking"
                                snapshot = readChargingSnapshot(context)
                                if (snapshot.charging) {
                                    bypassPercent = snapshot.percent
                                    lastRateSampleAt = SystemClock.elapsedRealtime()
                                    lastRateSamplePercent = snapshot.percent
                                    afterRatePerHour = null
                                }
                                val phoneLimit = phoneLimitInput.toIntOrNull()?.takeIf { it in 1..300 }
                                val chargerLimit = chargerLimitInput.toIntOrNull()?.takeIf { it in 1..500 }
                                bypassResult = when {
                                    !snapshot.charging && !snapshot.full ->
                                        "Charger belum terdeteksi. Sambungkan charger untuk memeriksa kondisi pengisian."
                                    phoneLimit == null ->
                                        "Batas daya HP belum valid. Masukkan angka sesuai spesifikasi resmi perangkat."
                                    chargerLimit == null ->
                                        "Daya adaptor belum diisi. Masukkan angka pada label atau spesifikasi resmi charger."
                                    else -> {
                                        val theoreticalLimit = minOf(phoneLimit, chargerLimit)
                                        "Batas teoritis bersama: hingga ${theoreticalLimit} W. Kecepatan aktual tetap ditentukan protokol, kabel, suhu, dan pengendali pengisian HP."
                                    }
                                }
                            },
                            enabled = bypassAnimationState != "checking",
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF24513F))
                        ) {
                            if (bypassAnimationState == "checking") {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(17.dp),
                                    color = Color.White,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(17.dp))
                            }
                            Spacer(Modifier.size(7.dp))
                            Text(if (bypassAnimationState == "checking") "MEMERIKSA..." else "UJI KOMPATIBILITAS")
                        }
                        AnimatedVisibility(
                            visible = bypassAnimationState != "idle",
                            enter = fadeIn() + scaleIn(initialScale = 0.96f),
                            exit = fadeOut() + scaleOut(targetScale = 0.96f)
                        ) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (bypassAnimationState == "checking") Color(0xFF18364A) else Color(0xFF173B32)
                                ),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Column(
                                    Modifier.fillMaxWidth().padding(13.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    if (bypassAnimationState == "checking") {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(34.dp),
                                            color = Color(0xFF65C5E8),
                                            strokeWidth = 3.dp
                                        )
                                        Text("MEMERIKSA KOMPATIBILITAS", color = Color(0xFF8ED9F2), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        Text("Membaca status pengisian dan menghitung batas teoritis HP-adaptor...", color = Color(0xFFB8C7D6), fontSize = 10.sp)
                                        LinearProgressIndicator(
                                            modifier = Modifier.fillMaxWidth(),
                                            color = Color(0xFF65C5E8),
                                            trackColor = Color(0xFF30495A)
                                        )
                                    } else {
                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF65D6A3), modifier = Modifier.size(32.dp))
                                        Text("PEMERIKSAAN SELESAI", color = Color(0xFF8ED9BD), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        bypassResult?.let {
                                            Text(it, color = Color(0xFFD2E0E8), fontSize = 10.sp)
                                        }
                                        Text("Animasi ini menandai pemeriksaan aplikasi, bukan aktivasi paksa protokol fast charging.", color = Color(0xFF9BAEC3), fontSize = 9.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Text("KEMAMPUAN PERANGKAT", color = Color(0xFF8ED9BD), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(
                            snapshot.ratedMaximumW?.let { "Profil spesifikasi yang dikenali: maksimum hingga ${it} W." }
                                ?: "Profil daya maksimum model ini belum tersedia di database lokal.",
                            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium
                        )
                        Text(
                            "Angka maksimum adalah spesifikasi perangkat, bukan daya yang sedang diterima. Untuk model yang belum dikenali, isi batas resmi HP pada panel BYPASS.",
                            color = Color(0xFF9BAEC3), fontSize = 11.sp
                        )
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Cable, contentDescription = null, tint = Color(0xFFF0C878))
                            Spacer(Modifier.size(7.dp))
                            Text("ANALISIS KOMPATIBILITAS", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            if (!compatibilityChecked) "Jalankan pemeriksaan untuk melihat batas pembacaan dan rekomendasi perangkat ini."
                            else "Android tidak menyediakan identitas protokol proprietary charger melalui API baterai standar. Kecocokan SUPERVOOC, PD/PPS, atau protokol Infinix tidak dapat dipastikan hanya dari aplikasi.",
                            color = Color(0xFFB8C7D6), fontSize = 11.sp
                        )
                        if (compatibilityChecked) {
                            Text(
                                "Untuk mengukur daya pada port USB dan mengidentifikasi protokol, gunakan USB power meter yang mendukung protokol terkait. Jangan menyimpulkan watt charger dari estimasi daya baterai.",
                                color = Color(0xFFF0C878), fontSize = 11.sp
                            )
                        }
                        Button(
                            onClick = { snapshot = readChargingSnapshot(context); compatibilityChecked = true },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF24513F))
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.size(7.dp))
                            Text(if (compatibilityChecked) "Periksa Ulang" else "Pindai Kompatibilitas")
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF202D3A)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("INTEGRASI ALAT UKUR USB", color = Color(0xFFF0C878), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(
                            "Tahap integrasi eksternal disiapkan. Pembacaan protokol dan daya port USB memerlukan meter USB-C/USB-A yang kompatibel; belum dapat dilakukan langsung oleh aplikasi Non-Root.",
                            color = Color(0xFFB8C7D6), fontSize = 11.sp
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                Text(
                    "Catatan: arus dan watt di layar adalah pembacaan/estimasi sisi baterai, bukan keluaran adaptor. Aplikasi tidak mengubah tegangan, arus, atau batas keselamatan pengisian.",
                    color = Color(0xFF8195A9), fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun ChargingMetricCard(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.animateContentSize(animationSpec = tween(350)),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF14283A)),
        shape = RoundedCornerShape(15.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null, tint = Color(0xFF8ED9BD), modifier = Modifier.size(19.dp))
            Text(label, color = Color(0xFF9BAEC3), fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(value, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
