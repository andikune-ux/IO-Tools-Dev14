package dev.andikune.iottools.tools.network

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.andikune.iottools.ui.components.*
import dev.andikune.iottools.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.IDN
import java.net.URI
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection

internal fun readBoundedResponse(input: java.io.InputStream, maxBytes: Int): ByteArray {
    require(maxBytes > 0) { "Batas respons harus lebih besar dari nol." }
    val output = java.io.ByteArrayOutputStream(minOf(maxBytes, 8192))
    val buffer = ByteArray(4096)
    while (output.size() < maxBytes) {
        val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - output.size()))
        if (read < 0) break
        if (read == 0) {
            val single = input.read()
            if (single < 0) break
            output.write(single)
        } else {
            output.write(buffer, 0, read)
        }
    }
    if (output.size() == maxBytes && input.read() >= 0) {
        throw IllegalStateException("Respons lookup melebihi batas $maxBytes byte.")
    }
    return output.toByteArray()
}

internal fun readWhoisResponse(reader: java.io.Reader, maxChars: Int): String {
    require(maxChars > 0) { "Batas WHOIS harus lebih besar dari nol." }
    val output = StringBuilder(minOf(maxChars, 8192))
    val buffer = CharArray(4096)
    while (true) {
        val remaining = maxChars - output.length
        val read = reader.read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (read < 0) break
        if (read == 0) {
            val single = reader.read()
            if (single < 0) break
            if (output.length >= maxChars) {
                throw IllegalStateException("Respons WHOIS melebihi batas $maxChars karakter.")
            }
            output.append(single.toChar())
            continue
        }
        if (read > remaining) throw IllegalStateException("Respons WHOIS melebihi batas $maxChars karakter.")
        output.append(buffer, 0, read)
    }
    return output.toString()
}

internal data class SslTarget(val host: String, val port: Int)

internal fun normalizeNetworkHost(input: String): String? {
    val clean = input.trim()
    if (clean.isBlank() || clean.any { it.isWhitespace() || it.isISOControl() }) return null
    val candidate = if ("://" in clean) clean else "https://$clean"
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null ||
        (uri.port != -1 && uri.port !in 1..65535)
    ) return null
    if (uri.rawAuthority?.contains('@') == true) return null
    val authority = uri.rawAuthority ?: return null
    val explicitPort = when {
        authority.startsWith("[") && "]:" in authority ->
            authority.substringAfter("]:").toIntOrNull() ?: return null
        !authority.startsWith("[") && authority.count { it == ':' } == 1 &&
            authority.substringAfterLast(':').all(Char::isDigit) ->
            authority.substringAfterLast(':').toIntOrNull() ?: return null
        else -> null
    }
    if (explicitPort != null && explicitPort !in 1..65535) return null
    val rawHost = when {
        authority.startsWith("[") -> authority.substringBefore("]")
        else -> authority.substringBeforeLast(':').takeIf {
            authority.count { ch -> ch == ':' } == 1 && authority.substringAfterLast(':').all(Char::isDigit)
        } ?: authority
    }.removePrefix("[").removeSuffix("]")
    if (rawHost.isBlank()) return null
    if (rawHost.contains(':')) {
        return rawHost.takeIf { it.matches(Regex("^[0-9a-fA-F:.]+$")) }
    }
    val host = runCatching { IDN.toASCII(rawHost, IDN.USE_STD3_ASCII_RULES).lowercase() }.getOrNull()
        ?: return null
    if (host.length > 253 || host.isBlank()) return null
    val normalizedHost = host.trimEnd('.')
    if (normalizedHost.isBlank()) return null
    val labels = normalizedHost.split('.')
    if (labels.any { label ->
            label.isBlank() || label.length > 63 ||
                !label.matches(Regex("^[a-z0-9](?:[a-z0-9-]*[a-z0-9])?$"))
        }
    ) return null
    return normalizedHost
}

internal fun normalizeWhoisDomain(input: String): String? {
    val host = normalizeNetworkHost(input) ?: return null
    if (!host.contains('.') || host.contains(':') ||
        host.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))
    ) return null
    return host
}

internal fun isPublicWhoisAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress ||
        address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress
    ) return false

    val bytes = address.address
    if (bytes.size == 4) {
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        return when {
            a == 0 || a == 10 || a == 127 || a >= 224 -> false
            a == 100 && b in 64..127 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 168 -> false
            a == 192 && b == 0 -> false
            a == 198 && b in 18..19 -> false
            a == 198 && b == 51 -> false
            a == 203 && b == 0 -> false
            else -> true
        }
    }
    if (bytes.size == 16) {
        val isIpv4Mapped = bytes.take(10).all { it.toInt() == 0 } &&
            (bytes[10].toInt() and 0xff) == 0xff &&
            (bytes[11].toInt() and 0xff) == 0xff
        if (isIpv4Mapped) {
            return isPublicWhoisAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
        }
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        // WHOIS referrals must resolve to global-unicast IPv6 addresses only.
        if (first !in 0x20..0x3f) return false
        if ((first and 0xfe) == 0xfc) return false // Unique-local IPv6.
        if (first == 0xfe && (second and 0xc0) == 0x80) return false // Link-local IPv6.
        if (first == 0x20 && second == 0x01) {
            val third = bytes[2].toInt() and 0xff
            val fourth = bytes[3].toInt() and 0xff
            if ((third == 0x00 && fourth <= 0x01) ||
                (third == 0x0d && fourth == 0xb8)
            ) return false // IETF special-purpose and documentation ranges.
        }
    }
    return true
}

internal fun parseSslTarget(input: String): SslTarget? {
    val clean = input.trim()
    if (clean.isBlank() || clean.any { it.isWhitespace() || it.isISOControl() }) return null
    val candidate = if ("://" in clean) clean else "https://$clean"
    val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.userInfo != null) return null
    val host = normalizeNetworkHost(uri.host ?: return null) ?: return null
    val port = if (uri.port == -1) 443 else uri.port
    if (port !in 1..65535) return null
    return SslTarget(host, port)
}

@Composable
fun NetworkTools() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var activeSubTool by remember { mutableIntStateOf(0) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(SlateCanvas)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            CyberTerminalHeader(
                title = "Network Recon",
                subtitle = "IP Lookup • DNS • TCP Latency • SSL • WHOIS",
                statusText = "LIVE",
                statusColor = AccentCyan
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf("IP Lookup", "DNS", "Latency", "SSL", "WHOIS").forEachIndexed { index, name ->
                    FilterChip(
                        selected = activeSubTool == index,
                        onClick = { activeSubTool = index },
                        label = { Text(name) }
                    )
                }
            }
        }

        if (activeSubTool == 0) {
            item {
                var localIps by remember { mutableStateOf(listOf("Memuat interface jaringan...")) }
                var publicInfo by remember { mutableStateOf("Tekan tombol untuk melakukan lookup nyata.") }
                var isLoading by remember { mutableStateOf(false) }

                LaunchedEffect(Unit) {
                    localIps = withContext(Dispatchers.IO) { getLocalIpAddresses(context) }
                }

                CyberCard(borderColor = AccentCyan) {
                    Text("Adapter & IP Publik", color = AccentCyan, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Interface lokal:", color = TextSecondary, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(4.dp))
                    localIps.forEach { line ->
                        Text("• $line", color = TextPrimary, fontSize = 12.sp, modifier = Modifier.padding(vertical = 1.dp))
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text("Lookup publik:", color = TextSecondary, fontSize = 12.sp)
                    Text(publicInfo, color = AccentEmerald, fontSize = 12.sp)
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberButton(
                        text = if (isLoading) "MENGHUBUNGI LAYANAN IP..." else "LOOKUP IP PUBLIK",
                        enabled = !isLoading,
                        color = AccentCyan,
                        onClick = {
                            coroutineScope.launch {
                                isLoading = true
                                try {
                                    localIps = withContext(Dispatchers.IO) { getLocalIpAddresses(context) }
                                    publicInfo = withContext(Dispatchers.IO) { lookupPublicIp() }
                                } finally {
                                    isLoading = false
                                }
                            }
                        }
                    )
                }
            }
        }

        if (activeSubTool == 1) {
            item {
                var targetHost by remember { mutableStateOf("google.com") }
                var dnsResults by remember { mutableStateOf(listOf<String>()) }
                var isResolving by remember { mutableStateOf(false) }

                CyberCard(borderColor = AccentEmerald) {
                    Text("DNS Resolver", color = AccentEmerald, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(10.dp))
                    CyberTextField(
                        value = targetHost,
                        onValueChange = { targetHost = it },
                        label = "Hostname",
                        placeholder = "contoh: github.com"
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberButton(
                        text = if (isResolving) "ME-RESOLVE..." else "RESOLVE A / AAAA",
                        enabled = !isResolving,
                        color = AccentEmerald,
                        onClick = {
                            coroutineScope.launch {
                                isResolving = true
                                val host = normalizeNetworkHost(targetHost)
                                if (host == null) {
                                    dnsResults = listOf("Hostname tidak valid.")
                                    isResolving = false
                                    return@launch
                                }
                                try {
                                    dnsResults = withContext(Dispatchers.IO) {
                                        InetAddress.getAllByName(host).map { address ->
                                            val type = if (address.address.size == 4) "A" else "AAAA"
                                            "$type  ${address.hostAddress}"
                                        }
                                    }
                                } catch (e: Exception) {
                                    dnsResults = listOf("Gagal: ${e.message ?: "host tidak ditemukan"}")
                                } finally {
                                    isResolving = false
                                }
                            }
                        }
                    )
                    if (dnsResults.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        CyberCodeBox(code = dnsResults.joinToString("\n"), maxHeight = 260.dp)
                    }
                }
            }
        }

        if (activeSubTool == 2) {
            item {
                var pingHost by remember { mutableStateOf("1.1.1.1") }
                var pingOutput by remember { mutableStateOf(listOf<String>()) }
                var isPinging by remember { mutableStateOf(false) }

                CyberCard(borderColor = AccentRose) {
                    Text("TCP Latency (bukan ICMP)", color = AccentRose, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        "Android tidak mengizinkan ping ICMP tanpa root. Pengujian ini membuka koneksi TCP nyata ke port 443/80 dan mengukur latensi.",
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    CyberTextField(
                        value = pingHost,
                        onValueChange = { pingHost = it },
                        label = "Host / IP",
                        placeholder = "1.1.1.1"
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberButton(
                        text = if (isPinging) "MENGUJI KONEKSI..." else "UJI 4 KONEKSI TCP",
                        enabled = !isPinging,
                        color = AccentRose,
                        onClick = {
                            coroutineScope.launch {
                                isPinging = true
                                pingOutput = emptyList()
                                val host = normalizeNetworkHost(pingHost)
                                if (host == null) {
                                    pingOutput = listOf("Host tidak valid.")
                                    isPinging = false
                                    return@launch
                                }
                                val rtts = mutableListOf<Long>()
                                val sent = 4
                                try {
                                    for (i in 1..sent) {
                                        val line = withContext(Dispatchers.IO) {
                                            fun attempt(port: Int): Long? {
                                                val start = System.nanoTime()
                                                return runCatching {
                                                    Socket().use { socket ->
                                                        socket.connect(InetSocketAddress(host, port), 2500)
                                                    }
                                                    (System.nanoTime() - start) / 1_000_000
                                                }.getOrNull()
                                            }

                                            val rtt = attempt(443) ?: attempt(80)
                                            if (rtt != null) {
                                                rtts.add(rtt)
                                                "seq=$i  ${rtt}ms  TCP connected"
                                            } else {
                                                "seq=$i  timeout / refused"
                                            }
                                        }
                                        pingOutput = pingOutput + line
                                        delay(250)
                                    }
                                } finally {
                                    isPinging = false
                                }
                                val received = rtts.size
                                val loss = if (sent == 0) 100 else ((sent - received) * 100) / sent
                                val stats = if (rtts.isEmpty()) {
                                    "\n--- $sent dikirim, $received berhasil, loss $loss% ---"
                                } else {
                                    "\n--- $sent dikirim, $received berhasil, loss $loss% | min ${rtts.min()}ms, avg ${rtts.average().toLong()}ms, max ${rtts.max()}ms ---"
                                }
                                pingOutput = pingOutput + stats
                            }
                        }
                    )
                    if (pingOutput.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        CyberCodeBox(code = pingOutput.joinToString("\n"), maxHeight = 280.dp)
                    }
                }
            }
        }

        if (activeSubTool == 3) {
            item {
                var sslHost by remember { mutableStateOf("google.com") }
                var sslInfo by remember { mutableStateOf("") }
                var isChecking by remember { mutableStateOf(false) }

                CyberCard(borderColor = AccentAmber) {
                    Text("SSL / TLS Inspector", color = AccentAmber, fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(10.dp))
                    CyberTextField(
                        value = sslHost,
                        onValueChange = { sslHost = it },
                        label = "Domain (host[:port])",
                        placeholder = "google.com"
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberButton(
                        text = if (isChecking) "MEMERIKSA SERTIFIKAT..." else "PERIKSA SERTIFIKAT",
                        enabled = !isChecking,
                        color = AccentAmber,
                        onClick = {
                            coroutineScope.launch {
                                isChecking = true
                                sslInfo = withContext(Dispatchers.IO) { inspectSsl(sslHost) }
                                isChecking = false
                            }
                        }
                    )
                    if (sslInfo.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        CyberCodeBox(code = sslInfo, maxHeight = 360.dp)
                    }
                }
            }
        }

        if (activeSubTool == 4) {
            item {
                var whoisDomain by remember { mutableStateOf("example.com") }
                var report by remember { mutableStateOf<WhoisReport?>(null) }
                var error by remember { mutableStateOf("") }
                var loading by remember { mutableStateOf(false) }
                CyberCard(borderColor = AccentPurple) {
                    Text("Analisis Domain & WHOIS", color = AccentPurple, fontWeight = FontWeight.Bold)
                    Text("Lihat data pendaftaran, pemilik publik, jenis situs, DNS, IP, jaringan, teknologi, dan HTTPS dalam satu laporan.", color = TextSecondary, fontSize = 11.sp)
                    Spacer(modifier = Modifier.height(10.dp))
                    CyberTextField(value = whoisDomain, onValueChange = { whoisDomain = it }, label = "Nama domain", placeholder = "contoh: example.com")
                    Spacer(modifier = Modifier.height(12.dp))
                    CyberButton(
                        text = if (loading) "MENGANALISIS DOMAIN..." else "ANALISIS DOMAIN LENGKAP",
                        enabled = !loading,
                        color = AccentPurple,
                        onClick = {
                            coroutineScope.launch {
                                loading = true
                                report = null
                                error = ""
                                try {
                                    val domain = normalizeWhoisDomain(whoisDomain)
                                    if (domain == null) error = "Domain tidak valid. Masukkan nama seperti example.com."
                                    else report = withContext(Dispatchers.IO) { analyzeWhoisDomain(domain) }
                                } catch (e: Exception) {
                                    error = "Analisis gagal: " + (e.message ?: e.javaClass.simpleName)
                                } finally { loading = false }
                            }
                        }
                    )
                    if (loading) {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text("Menghubungi layanan data domain, DNS, jaringan, dan halaman situs.", color = TextSecondary, fontSize = 10.sp)
                    }
                    if (error.isNotBlank()) Text(error, color = AccentRose, fontSize = 12.sp)
                }
                report?.let { result ->
                    result.sections.forEach { section ->
                        Spacer(modifier = Modifier.height(8.dp))
                        CyberCard(borderColor = AccentPurple) {
                            Text(section.title, color = AccentPurple, fontWeight = FontWeight.Bold)
                            if (section.description.isNotBlank()) Text(section.description, color = TextSecondary, fontSize = 10.sp)
                            Spacer(modifier = Modifier.height(6.dp))
                            section.rows.forEach { row ->
                                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    Text(row.first, color = TextSecondary, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                    Text(row.second.ifBlank { "Tidak tersedia" }, color = TextPrimary, fontSize = 12.sp)
                                }
                                HorizontalDivider(color = TextSecondary.copy(alpha = 0.16f))
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    CyberCard(borderColor = AccentCyan) {
                        Text("Sumber data & catatan", color = AccentCyan, fontWeight = FontWeight.Bold)
                        Text(result.sources, color = TextSecondary, fontSize = 10.sp)
                        Text("Diperiksa: " + result.checkedAt, color = TextSecondary, fontSize = 10.sp)
                        Text("Data pemilik bisa disembunyikan. Lokasi IP menunjukkan lokasi jaringan, bukan alamat rumah pemilik. Kategori dan teknologi situs adalah perkiraan berdasarkan halaman publik.", color = TextSecondary, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

private fun getLocalIpAddresses(context: android.content.Context): List<String> {
    val results = mutableListOf<String>()
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces.hasMoreElements()) {
            val iface = interfaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val addresses = iface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (!address.isLoopbackAddress && !address.isLinkLocalAddress) {
                    results.add("${iface.name}: ${address.hostAddress}")
                }
            }
        }
    } catch (_: Exception) {
    }
    if (results.isEmpty()) {
        val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val caps = network?.let { cm?.getNetworkCapabilities(it) }
        val connected = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        results.add(if (connected) "Tidak ada alamat lokal yang dapat dibaca" else "Tidak ada koneksi jaringan")
    }
    return results
}

private fun lookupPublicIp(): String {
    fun fetch(url: String): JSONObject? {
        val connection = runCatching { URL(url).openConnection() as? HttpsURLConnection }.getOrNull()
            ?: return null
        return try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7000
            connection.readTimeout = 7000
            connection.setRequestProperty("User-Agent", "IO-Tools/1.4")
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode != 200) return null
            if (!connection.url.protocol.equals("https", true)) return null
            val contentType = connection.contentType.orEmpty().lowercase()
            if (!contentType.contains("json")) return null
            if (connection.contentLengthLong > 64 * 1024) return null
            val bytes = connection.inputStream.use { input ->
                readBoundedResponse(input, 64 * 1024)
            }
            JSONObject(String(bytes, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        } finally {
            connection.disconnect()
        }
    }

    fetch("https://ipwho.is/")?.let { json ->
        if (json.optBoolean("success", false) || json.has("ip")) {
            val ip = json.optString("ip")
            val city = json.optString("city")
            val region = json.optString("region")
            val country = json.optString("country")
            val isp = json.optJSONObject("connection")?.optString("isp").orEmpty()
            val asn = json.optJSONObject("connection")?.optString("asn").orEmpty()
            return buildString {
                append("IP: $ip")
                if (city.isNotBlank()) append("\nLokasi: $city, $region, $country")
                if (isp.isNotBlank()) append("\nISP: $isp")
                if (asn.isNotBlank()) append("\nASN: AS$asn")
            }
        }
    }

    fetch("https://ipapi.co/json/")?.let { json ->
        if (!json.has("error")) {
            return buildString {
                append("IP: ${json.optString("ip")}")
                val city = json.optString("city")
                val region = json.optString("region")
                val country = json.optString("country_name")
                if (city.isNotBlank()) append("\nLokasi: $city, $region, $country")
                val org = json.optString("org")
                if (org.isNotBlank()) append("\nISP/Org: $org")
            }
        }
    }

    return "Lookup gagal: layanan IP publik tidak dapat dijangkau. Periksa koneksi internet."
}

private fun inspectSsl(input: String): String {
    val target = parseSslTarget(input)
        ?: return "Masukkan host dan port TLS yang valid (port 1–65535)."
    val urlHost = if (target.host.contains(':')) "[${target.host}]" else target.host
    val url = URL("https://$urlHost:${target.port}")

    return try {
        val connection = url.openConnection() as HttpsURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 8000
        connection.requestMethod = "HEAD"
        try {
            connection.connect()
            val cert = connection.serverCertificates.firstOrNull() as? X509Certificate
                ?: return "TLS terhubung tetapi sertifikat tidak tersedia."
            val remaining = (cert.notAfter.time - System.currentTimeMillis()) / (1000L * 60 * 60 * 24)
            buildString {
                appendLine("Host: ${target.host}:${target.port}")
                appendLine("Cipher: ${connection.cipherSuite}")
                appendLine("Subject: ${cert.subjectX500Principal.name}")
                appendLine("Issuer: ${cert.issuerX500Principal.name}")
                appendLine("Valid from: ${cert.notBefore}")
                appendLine("Valid until: ${cert.notAfter} (${remaining.coerceAtLeast(0)} hari lagi)")
                appendLine("Signature: ${cert.sigAlgName}")
                appendLine("Serial: ${cert.serialNumber}")
                appendLine("Status: VALID & TRUSTED")
            }.trimEnd()
        } finally {
            connection.disconnect()
        }
    } catch (e: Exception) {
        "Pemeriksaan TLS gagal: ${e.message ?: e.javaClass.simpleName}\nSertifikat yang tidak tervalidasi tidak ditampilkan sebagai tepercaya."
    }
}


internal data class WhoisSection(val title: String, val description: String, val rows: List<Pair<String, String>>)
internal data class WhoisReport(val sections: List<WhoisSection>, val sources: String, val checkedAt: String)

private fun rdapJson(url: String, accept: String = "application/rdap+json, application/json"): JSONObject {
    val c = URL(url).openConnection() as HttpsURLConnection
    try {
        c.connectTimeout = 8000
        c.readTimeout = 10000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "IO-Tools/1.4 Android domain diagnostics")
        c.setRequestProperty("Accept", accept)
        if (c.responseCode !in 200..299) error("HTTP " + c.responseCode)
        return JSONObject(String(c.inputStream.use { readBoundedResponse(it, 1024 * 1024) }, Charsets.UTF_8))
    } finally { c.disconnect() }
}

private fun rdapValue(json: JSONObject?, key: String): String =
    json?.optString(key)?.takeIf { it.isNotBlank() && it != "null" }.orEmpty()

private fun rdapDate(json: JSONObject, action: String): String {
    val events = json.optJSONArray("events") ?: return ""
    for (i in 0 until events.length()) {
        val event = events.optJSONObject(i) ?: continue
        if (event.optString("eventAction").equals(action, true)) return event.optString("eventDate")
    }
    return ""
}

private fun rdapContact(entity: JSONObject): Map<String, String> {
    val values = linkedMapOf<String, String>()
    val card = entity.optJSONArray("vcardArray")?.optJSONArray(1) ?: return values
    for (i in 0 until card.length()) {
        val row = card.optJSONArray(i) ?: continue
        val key = row.optString(0).lowercase()
        val value = row.opt(3)?.toString()?.takeIf { it.isNotBlank() && it != "null" } ?: continue
        if (key in setOf("fn", "org", "email")) values[key] = value
    }
    return values
}

private fun queryDns(domain: String, type: String): List<String> {
    val c = URL("https://cloudflare-dns.com/dns-query?name=" + domain + "&type=" + type).openConnection() as HttpsURLConnection
    try {
        c.connectTimeout = 7000
        c.readTimeout = 8000
        c.setRequestProperty("Accept", "application/dns-json")
        c.setRequestProperty("User-Agent", "IO-Tools/1.4")
        if (c.responseCode !in 200..299) return emptyList()
        val json = JSONObject(String(c.inputStream.use { readBoundedResponse(it, 128 * 1024) }, Charsets.UTF_8))
        val answers = json.optJSONArray("Answer") ?: return emptyList()
        return (0 until answers.length()).mapNotNull { answers.optJSONObject(it)?.optString("data")?.takeIf(String::isNotBlank) }.distinct()
    } finally { c.disconnect() }
}

private data class SiteSnapshot(
    val http: String, val title: String, val description: String,
    val server: String, val powered: String, val category: String, val purpose: String, val tech: String
)

private fun inspectSiteSnapshot(domain: String): SiteSnapshot {
    val c = URL("https://" + domain + "/").openConnection() as HttpsURLConnection
    try {
        c.connectTimeout = 7000
        c.readTimeout = 8000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) IO-Tools/1.4")
        c.setRequestProperty("Range", "bytes=0-65535")
        val code = c.responseCode
        val type = c.contentType.orEmpty()
        val html = if (type.contains("text/html", true) && code in 200..299) {
            runCatching { String(c.inputStream.use { readBoundedResponse(it, 96 * 1024) }, Charsets.UTF_8) }.getOrDefault("")
        } else ""
        val title = Regex("(?is)<title[^>]*>(.*?)</title>").find(html)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), " ")?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        val desc = Regex("(?is)<meta\\s+[^>]*(?:name|property)=[\\"'](?:description|og:description)[\\"'][^>]*content=[\\"']([^\\"']*)[\\"']").find(html)?.groupValues?.get(1)?.trim().orEmpty()
        val evidence = (title + " " + desc + " " + html.take(40000)).lowercase()
        val category = when {
            listOf("add to cart", "checkout", "woocommerce", "shopify").any { it in evidence } -> "Toko online / e-commerce (perkiraan)"
            listOf("breaking news", "news", "berita", "editorial").any { it in evidence } -> "Berita / media (perkiraan)"
            listOf("university", "school", "course", "learning").any { it in evidence } -> "Pendidikan (perkiraan)"
            listOf("forum", "community", "discussion board").any { it in evidence } -> "Komunitas / forum (perkiraan)"
            listOf("documentation", "api reference", "developer").any { it in evidence } -> "Dokumentasi / teknologi (perkiraan)"
            listOf("government", "layanan publik", ".gov").any { it in evidence } -> "Pemerintahan / layanan publik (indikasi)"
            else -> "Belum dapat dikategorikan dengan yakin"
        }
        val purpose = when {
            title.isNotBlank() && desc.isNotBlank() -> title + " — " + desc
            desc.isNotBlank() -> desc
            title.isNotBlank() -> "Judul halaman: " + title + ". Deskripsi fungsi tidak ditemukan."
            else -> "Tujuan situs tidak dapat disimpulkan dari metadata halaman publik."
        }
        val technologies = buildList {
            val server = c.getHeaderField("Server").orEmpty()
            val powered = c.getHeaderField("X-Powered-By").orEmpty()
            if (server.isNotBlank()) add("Web server: " + server)
            if (powered.isNotBlank()) add("Teknologi server: " + powered)
            if ("wp-content" in evidence || "wp-includes" in evidence) add("CMS: WordPress (indikasi)")
            if ("shopify" in evidence) add("Platform: Shopify (indikasi)")
            if ("wixstatic" in evidence) add("Platform: Wix (indikasi)")
            if (isEmpty()) add("Teknologi tidak terdeteksi atau disembunyikan.")
        }.joinToString("\n")
        val redirect = c.getHeaderField("Location").orEmpty()
        return SiteSnapshot("HTTP " + code + if (redirect.isNotBlank()) " — redirect ke " + redirect else "", title, desc,
            c.getHeaderField("Server").orEmpty(), c.getHeaderField("X-Powered-By").orEmpty(), category, purpose, technologies)
    } finally { c.disconnect() }
}

private fun lookupIpOrganization(ip: String): String {
    val c = URL("https://ipwho.is/" + java.net.URLEncoder.encode(ip, "UTF-8")).openConnection() as HttpsURLConnection
    try {
        c.connectTimeout = 6000
        c.readTimeout = 7000
        c.setRequestProperty("Accept", "application/json")
        if (c.responseCode !in 200..299) return "Data jaringan tidak tersedia."
        val json = JSONObject(String(c.inputStream.use { readBoundedResponse(it, 64 * 1024) }, Charsets.UTF_8))
        val connection = json.optJSONObject("connection")
        val lines = listOf(
            "Organisasi / ISP" to rdapValue(connection, "isp").ifBlank { rdapValue(connection, "org") },
            "ASN" to rdapValue(connection, "asn").let { if (it.isBlank()) "" else "AS" + it },
            "Negara jaringan" to rdapValue(json, "country"),
            "Wilayah jaringan" to listOf(rdapValue(json, "region"), rdapValue(json, "city")).filter(String::isNotBlank).joinToString(", ")
        ).filter { it.second.isNotBlank() }
        return lines.joinToString("\n") { it.first + ": " + it.second }.ifBlank { "Data jaringan tidak tersedia." }
    } finally { c.disconnect() }
}

private fun statusMeaning(value: String): String = when (value.lowercase()) {
    "clienttransferprohibited" -> "Pemindahan domain dikunci registrar sebagai perlindungan."
    "clientdeleteprohibited" -> "Penghapusan domain dikunci registrar."
    "clientupdateprohibited" -> "Perubahan data domain dibatasi registrar."
    "ok" -> "Tidak ada pembatasan khusus yang tercantum."
    else -> "Status teknis: " + value
}

private fun analyzeWhoisDomain(domain: String): WhoisReport {
    val sections = mutableListOf<WhoisSection>()
    val sources = mutableListOf<String>()
    var rdap = JSONObject()
    var raw = ""
    try {
        rdap = rdapJson("https://rdap.org/domain/" + domain)
        sources += "RDAP (data registri domain)"
    } catch (_: Exception) {
        raw = runCatching { WhoisClient.query(domain) }.getOrDefault("")
        if (raw.isNotBlank()) sources += "WHOIS TCP port 43 (server IANA/referral)"
    }

    var registrar = ""
    var registrant = ""
    val entities = rdap.optJSONArray("entities")
    if (entities != null) for (i in 0 until entities.length()) {
        val entity = entities.optJSONObject(i) ?: continue
        val roles = entity.optJSONArray("roles") ?: continue
        val roleList = (0 until roles.length()).map { roles.optString(it).lowercase() }
        val contact = rdapContact(entity)
        if ("registrar" in roleList) registrar = contact["fn"] ?: contact["org"] ?: entity.optString("handle")
        if (roleList.any { it in setOf("registrant", "administrative", "technical") }) {
            val name = contact["fn"] ?: contact["org"]
            if (!name.isNullOrBlank()) registrant += roleList.joinToString("/") + ": " + name + "\n"
            contact["email"]?.let { registrant += "Email publik: " + it + "\n" }
        }
    }
    if (registrar.isBlank()) registrar = Regex("(?im)^Registrar:\\s*(.+)$").find(raw)?.groupValues?.get(1)?.trim().orEmpty()
    if (registrant.isBlank()) registrant = if (Regex("(?im)redacted|privacy protect|whois privacy").containsMatchIn(raw)) "Data pemilik disamarkan oleh layanan privasi." else "Nama pemilik tidak dipublikasikan oleh registri."
    val created = rdapDate(rdap, "registration").ifBlank { Regex("(?im)^(?:Creation Date|Created On|Registered):\\s*(.+)$").find(raw)?.groupValues?.get(1)?.trim().orEmpty() }
    val updated = rdapDate(rdap, "last changed").ifBlank { Regex("(?im)^(?:Updated Date|Last Updated On):\\s*(.+)$").find(raw)?.groupValues?.get(1)?.trim().orEmpty() }
    val expires = rdapDate(rdap, "expiration").ifBlank { Regex("(?im)^(?:Registry Expiry Date|Expiration Date|Expiry Date):\\s*(.+)$").find(raw)?.groupValues?.get(1)?.trim().orEmpty() }
    val statuses = rdap.optJSONArray("status")?.let { a -> (0 until a.length()).map { a.optString(it) } }
        ?: Regex("(?im)^Domain Status:\\s*(.+)$").findAll(raw).map { it.groupValues[1].trim() }.toList()
    val nsFromRdap = rdap.optJSONArray("nameservers")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("ldhName")?.takeIf(String::isNotBlank) } }.orEmpty()

    val types = listOf("A", "AAAA", "NS", "MX", "TXT", "CAA")
    val dns = types.associateWith { t -> runCatching { queryDns(domain, t) }.getOrDefault(emptyList()) }
    sources += "Cloudflare DNS-over-HTTPS (record DNS)"
    val ips = (dns["A"].orEmpty() + dns["AAAA"].orEmpty()).distinct()
    val publicIp = ips.firstOrNull { ip -> runCatching { isPublicWhoisAddress(InetAddress.getByName(ip)) }.getOrDefault(false) }
    val network = publicIp?.let { runCatching { lookupIpOrganization(it) }.getOrDefault("Data jaringan tidak tersedia.") } ?: "IP publik tidak ditemukan."
    if (publicIp != null) sources += "ipwho.is (informasi organisasi dan lokasi jaringan)"
    val site = runCatching { inspectSiteSnapshot(domain) }.getOrNull()
    sources += "Pemeriksaan HTTPS halaman publik dan header server"
    val tls = runCatching { inspectSsl(domain) }.getOrDefault("Pemeriksaan TLS tidak berhasil.")

    sections += WhoisSection("1. Ringkasan dan jenis situs",
        "Kategori dan fungsi diperkirakan dari judul, deskripsi, dan konten halaman yang dapat diakses publik.",
        listOf(
            "Nama domain" to domain,
            "Judul situs" to (site?.title?.ifBlank { "Tidak ditemukan" } ?: "Halaman HTTPS tidak dapat dibaca"),
            "Jenis situs" to (site?.category ?: "Tidak dapat ditentukan"),
            "Fungsi situs" to (site?.purpose ?: "Tidak dapat disimpulkan dari sumber publik."),
            "Kondisi akses" to (site?.http ?: "Tidak ada respons HTTPS yang dapat dibaca.")
        ))
    sections += WhoisSection("2. Registrasi domain",
        "Registrar adalah perusahaan tempat domain didaftarkan. Ini berbeda dari perusahaan hosting.",
        listOf(
            "Registrar" to registrar.ifBlank { "Tidak tersedia" },
            "Tanggal pendaftaran" to created.ifBlank { "Tidak tersedia" },
            "Terakhir diperbarui" to updated.ifBlank { "Tidak tersedia" },
            "Tanggal kedaluwarsa" to expires.ifBlank { "Tidak tersedia" },
            "Status domain" to statuses.joinToString("\n") { it + " — " + statusMeaning(it) }.ifBlank { "Status tidak disediakan." },
            "ID registri" to rdapValue(rdap, "handle").ifBlank { "Tidak tersedia" }
        ))
    sections += WhoisSection("3. Pemilik dan kontak",
        "Data pribadi sering disembunyikan oleh layanan privasi atau kebijakan registri. Hasil kosong bukan berarti domain tidak memiliki pemilik.",
        listOf("Informasi pendaftar publik" to registrant.trim()))
    sections += WhoisSection("4. DNS dan nameserver",
        "DNS adalah sistem yang menerjemahkan nama domain ke alamat layanan. Nameserver mengelola catatan DNS, bukan selalu server hosting.",
        listOf(
            "Nameserver (NS)" to (nsFromRdap + dns["NS"].orEmpty()).distinct().joinToString("\n").ifBlank { "Tidak ditemukan" },
            "A — alamat IPv4" to dns["A"].orEmpty().joinToString("\n").ifBlank { "Tidak ditemukan" },
            "AAAA — alamat IPv6" to dns["AAAA"].orEmpty().joinToString("\n").ifBlank { "Tidak ditemukan" },
            "MX — server penerima email" to dns["MX"].orEmpty().joinToString("\n").ifBlank { "Tidak ditemukan" },
            "TXT — verifikasi dan kebijakan" to dns["TXT"].orEmpty().take(8).joinToString("\n").ifBlank { "Tidak ditemukan" },
            "CAA — otoritas penerbit sertifikat" to dns["CAA"].orEmpty().joinToString("\n").ifBlank { "Tidak ditemukan" }
        ))
    sections += WhoisSection("5. IP, jaringan, dan hosting",
        "Organisasi IP adalah pemilik jaringan yang mengumumkan alamat tersebut. Ini bukan bukti pasti lokasi fisik server karena CDN dan proxy dapat menyamarkan server asal.",
        listOf(
            "Alamat IP" to ips.joinToString("\n").ifBlank { "Tidak ditemukan" },
            "Organisasi / ASN / negara jaringan" to network,
            "Indikasi CDN / proxy" to if (network.contains("Cloudflare", true) || nsFromRdap.any { it.contains("cloudflare", true) } || dns["NS"].orEmpty().any { it.contains("cloudflare", true) }) "Ada indikasi Cloudflare digunakan pada DNS atau jaringan. Server asal mungkin tersembunyi." else "Tidak dapat dipastikan hanya dari pemeriksaan ini."
        ))
    sections += WhoisSection("6. Web server dan teknologi",
        "Teknologi hanya dilaporkan jika tampak pada header atau pola halaman. Banyak situs sengaja menyembunyikan informasi tersebut.",
        listOf(
            "Web server" to (site?.server?.ifBlank { "Tidak diungkapkan" } ?: "Tidak tersedia"),
            "X-Powered-By" to (site?.powered?.ifBlank { "Tidak diungkapkan" } ?: "Tidak tersedia"),
            "CMS / platform" to (site?.tech ?: "Tidak terdeteksi"),
            "Deskripsi halaman" to (site?.description?.ifBlank { "Tidak tersedia" } ?: "Tidak tersedia")
        ))
    sections += WhoisSection("7. HTTPS dan sertifikat",
        "TLS mengenkripsi koneksi antara perangkat dan situs. Sertifikat valid tidak menjamin bahwa isi situs bebas penipuan atau malware.",
        listOf("Hasil pemeriksaan SSL/TLS" to tls))
    if (raw.isNotBlank()) sections += WhoisSection("8. WHOIS mentah",
        "Respons teks asli ditampilkan sebagai referensi ketika RDAP tidak dapat digunakan.", listOf("Respons server" to raw.take(10000)))
    val sourceText = sources.distinct().joinToString("\n") { "• " + it } +
        "\n• Tidak menggunakan backend milik IO Tools. Pemeriksaan dikirim langsung dari perangkat ke layanan publik."
    return WhoisReport(sections, sourceText,
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", java.util.Locale.getDefault()).format(java.util.Date()))
}

private object WhoisClient {
    fun query(input: String): String {
        val domain = normalizeWhoisDomain(input)
            ?: throw IllegalArgumentException("Domain WHOIS tidak valid.")

        val iana = runCatching { rawQuery("whois.iana.org", domain, 8000) }.getOrElse { "" }
        val referral = Regex("(?im)^refer:\\s*(\\S+)").find(iana)?.groupValues?.get(1)
        val server = referral?.let { normalizeWhoisDomain(it) }
            ?: fallbackServer(domain)

        val result = if (server != null && server != "whois.iana.org") {
            runCatching { rawQuery(server, domain, 12000) }
                .getOrElse { "WHOIS server $server tidak dapat dijangkau: ${it.message}\n\n$iana" }
        } else {
            iana
        }

        if (result.isBlank()) {
            throw IllegalStateException("Server WHOIS tidak mengembalikan data.")
        }
        return result.trim()
    }



    private fun fallbackServer(domain: String): String? = when {
        domain.endsWith(".com") || domain.endsWith(".net") -> "whois.verisign-grs.com"
        domain.endsWith(".org") -> "whois.pir.org"
        domain.endsWith(".id") -> "whois.pandi.or.id"
        domain.endsWith(".io") -> "whois.nic.io"
        domain.endsWith(".dev") -> "whois.nic.google"
        domain.endsWith(".xyz") -> "whois.nic.xyz"
        else -> null
    }

    private fun rawQuery(server: String, domain: String, timeoutMs: Int): String {
        val safeServer = normalizeWhoisDomain(server)
            ?: throw IllegalArgumentException("WHOIS referral server tidak valid.")
        val safeDomain = normalizeWhoisDomain(domain)
            ?: throw IllegalArgumentException("Domain WHOIS tidak valid.")
        val serverAddress = InetAddress.getAllByName(safeServer)
            .firstOrNull(::isPublicWhoisAddress)
            ?: throw IllegalArgumentException("WHOIS referral tidak mengarah ke alamat IP publik.")
        Socket().use { socket ->
            socket.connect(InetSocketAddress(serverAddress, 43), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.getOutputStream().write("$safeDomain\r\n".toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()
            val reader = InputStreamReader(socket.getInputStream(), Charsets.ISO_8859_1)
            return readWhoisResponse(reader, 120_000)
        }
    }
}
