package dev.andikune.iottools.tools.icons

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as NativeCanvas
import android.util.Base64
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.caverock.androidsvg.SVG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private data class IconResult(val id: String, val prefix: String, val name: String, val license: String = "Tidak diketahui", val author: String = "", val category: String = "")
private data class InkStroke(val points: List<Offset>)
private data class PendingIconExport(val name: String, val mime: String, val text: String, val bytes: ByteArray?)

private fun svgViewBox(source: String): String {
    Regex("""viewBox=["']([^"']+)["']""").find(source)?.groupValues?.get(1)?.let { return it }
    val width = Regex("""width=["']([0-9.]+)""").find(source)?.groupValues?.get(1)?.toFloatOrNull()
    val height = Regex("""height=["']([0-9.]+)""").find(source)?.groupValues?.get(1)?.toFloatOrNull()
    return "0 0 " + (width ?: 24f) + " " + (height ?: 24f)
}

private fun svgSymbol(source: String, symbolId: String): String {
    val safeId = symbolId.replace(Regex("[^A-Za-z0-9_.-]"), "-")
    val body = source.substringAfter('>').substringBeforeLast("</svg>", source)
    return "<symbol id=\"" + safeId + "\" viewBox=\"" + svgViewBox(source) + "\">" + body + "</symbol>"
}

private fun classifySvgVariants(source: String): Set<String> {
    val fills = Regex("""fill\s*=\s*["']([^"']+)["']""").findAll(source).map { it.groupValues[1].lowercase() }.toSet()
    val hasStroke = Regex("""stroke\s*=""").containsMatchIn(source) || fills.contains("none")
    val opacityLayers = Regex("""opacity\s*=""").containsMatchIn(source) || Regex("""fill-opacity\s*=""").containsMatchIn(source)
    val drawableCount = Regex("""<(path|circle|rect|polygon|ellipse|line)\b""").findAll(source).count()
    val explicitColors = fills.filter { it != "currentcolor" && it != "none" && it != "black" }.toSet()
    return buildSet {
        if (hasStroke) add("Line")
        if (drawableCount > 1 && opacityLayers) add("Duotone")
        if (explicitColors.size > 1) add("Color")
        if (isEmpty()) add("Filled")
    }
}

private fun iconCacheFile(context: Context, id: String): File {
    val directory = File(context.filesDir, "icon_studio_cache")
    if (!directory.exists()) directory.mkdirs()
    return File(directory, id.replace(Regex("[^A-Za-z0-9_.-]"), "_") + ".svg")
}

@Composable
private fun IconSvgPreview(source: String, modifier: Modifier = Modifier) {
    var bitmap by remember(source) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(source) {
        bitmap = withContext(Dispatchers.Default) {
            runCatching {
                if (source.isBlank()) null else Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888).also { target ->
                    SVG.getFromString(source.replace("currentColor", "#202632")).renderToCanvas(NativeCanvas(target))
                }
            }.getOrNull()
        }
    }
    DisposableEffect(bitmap) {
        onDispose { bitmap?.let { if (!it.isRecycled) it.recycle() } }
    }
    bitmap?.let { if (!it.isRecycled) Image(bitmap = it.asImageBitmap(), contentDescription = "Pratinjau ikon", modifier = modifier) }
}

private val iconClient by lazy { OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }

@Composable
fun IconStudioScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<IconResult>>(emptyList()) }
    var selected by remember { mutableStateOf<IconResult?>(null) }
    var svg by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var requestToken by remember { mutableStateOf(0) }
    var iconLoadToken by remember { mutableStateOf(0) }
    var matchAfterCatalog by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var tab by rememberSaveable { mutableStateOf("Semua") }
    val strokes = remember { mutableStateListOf<InkStroke>() }
    val redo = remember { mutableStateListOf<InkStroke>() }
    val prefs = remember { context.getSharedPreferences("icon_studio", Context.MODE_PRIVATE) }
    fun decodeIds(key: String): List<IconResult> = (prefs.getStringSet(key, emptySet()) ?: emptySet()).mapNotNull { id ->
        val parts = id.split(":", limit = 2)
        if (parts.size == 2) IconResult(id, parts[0], parts[1]) else null
    }
    val bag = remember { mutableStateListOf<IconResult>().apply { addAll(decodeIds("bag_ids")) } }
    val favorites = remember { mutableStateListOf<String>().apply { addAll(prefs.getStringSet("favorites", emptySet()) ?: emptySet()) } }
    val recentIds = remember { mutableStateListOf<String>().apply { addAll(prefs.getStringSet("recent_ids", emptySet()) ?: emptySet()) } }
    val bookmarkedCollections = remember { mutableStateListOf<String>().apply { addAll(prefs.getStringSet("bookmarked_collections", emptySet()) ?: emptySet()) } }
    val selectedCategories = remember { mutableStateListOf<String>() }
    val selectedVariants = remember { mutableStateListOf<String>() }
    var offlineMode by rememberSaveable { mutableStateOf(prefs.getBoolean("offline_mode", false)) }
    var similarResults by remember { mutableStateOf<List<IconResult>>(emptyList()) }
    var codePreview by remember { mutableStateOf("") }
    fun persistBag() = prefs.edit().putStringSet("bag_ids", bag.map { it.id }.toSet()).apply()
    fun persistRecent() = prefs.edit().putStringSet("recent_ids", recentIds.toSet()).apply()
    fun persistCollections() = prefs.edit().putStringSet("bookmarked_collections", bookmarkedCollections.toSet()).apply()
    var pendingExport by remember { mutableStateOf<PendingIconExport?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val pending = pendingExport
        if (uri != null && pending != null) runCatching {
            val output = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Lokasi penyimpanan tidak dapat dibuka")
            output.use { it.write(pending.bytes ?: pending.text.toByteArray(Charsets.UTF_8)) }
            Toast.makeText(context, "File disimpan", Toast.LENGTH_SHORT).show()
        }.onFailure { Toast.makeText(context, "Gagal menyimpan: " + (it.message ?: "kesalahan file"), Toast.LENGTH_LONG).show() }
        pendingExport = null
    }
    LaunchedEffect(pendingExport) { pendingExport?.let { save.launch(it.name) } }
    fun export(name: String, mime: String, text: String = "", bytes: ByteArray? = null) {
        pendingExport = PendingIconExport(name, mime, text, bytes)
    }
    fun share(text: String) {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
        }, "Bagikan"))
    }
    fun parseIcons(icons: org.json.JSONArray?, collections: JSONObject?): List<IconResult> =
        (0 until (icons?.length() ?: 0)).mapNotNull { index ->
            val id = icons?.optString(index).orEmpty()
            val parts = id.split(":", limit = 2)
            if (parts.size != 2) null else {
                val info = collections?.optJSONObject(parts[0])
                val licenseInfo = info?.optJSONObject("license")
                val license = licenseInfo?.optString("title")?.takeIf { !it.isNullOrBlank() }
                    ?: licenseInfo?.optString("spdx")?.takeIf { !it.isNullOrBlank() }
                    ?: "Tidak diketahui"
                val author = info?.optJSONObject("author")?.optString("name").orEmpty()
                val category = info?.optString("category").orEmpty()
                IconResult(id, parts[0], parts[1], license, author, category)
            }
        }

    fun loadCatalog() {
        if (offlineMode) {
            results = (decodeIds("cached_results") + decodeIds("recent_ids") + decodeIds("bag_ids") + decodeIds("favorites")).distinctBy { it.id }
            notice = if (results.isEmpty()) "Belum ada ikon tersimpan untuk mode offline." else "Mode offline • " + results.size + " ikon tersimpan tersedia."
            return
        }
        if (loading) return
        val token = ++requestToken
        scope.launch {
            loading = true
            notice = "Memuat katalog ikon awal…"
            val response = withContext(Dispatchers.IO) {
                runCatching {
                    val catalog = linkedMapOf<String, IconResult>()
                    // Ambil beberapa kelompok secara paralel; kegagalan satu kueri tidak membatalkan yang lain.
                    val queryResults = coroutineScope {
                        listOf("home", "user", "settings", "arrow", "camera", "file").map { term ->
                            async(Dispatchers.IO) {
                                runCatching {
                                    val url = "https://api.iconify.design/search?query=" + URLEncoder.encode(term, "UTF-8") + "&limit=40"
                                    iconClient.newCall(Request.Builder().url(url).header("User-Agent", "IO-Tools-IconStudio/1.0").build()).execute().use { r ->
                                        if (!r.isSuccessful) throw IllegalStateException("HTTP " + r.code)
                                        val root = JSONObject(r.body?.string().orEmpty())
                                        parseIcons(root.optJSONArray("icons"), root.optJSONObject("collections"))
                                    }
                                }
                            }
                        }.awaitAll()
                    }
                    queryResults.forEach { result ->
                        result.getOrNull().orEmpty().forEach { icon ->
                            if (!catalog.containsKey(icon.id)) catalog[icon.id] = icon
                        }
                    }
                    val failedQueries = queryResults.count { it.isFailure }
                    if (catalog.isEmpty()) throw IllegalStateException("Katalog tidak dapat dimuat. Periksa koneksi lalu coba lagi.")
                    catalog.values.toList() to failedQueries
                }
            }
            if (token == requestToken) {
                val loaded = response.getOrNull()?.first.orEmpty()
                if (loaded.isNotEmpty()) {
                    results = loaded
                    prefs.edit().putStringSet("cached_results", loaded.map { it.id }.toSet()).apply()
                    val failed = response.getOrNull()?.second ?: 0
                    notice = "Katalog awal dimuat • " + loaded.size + " ikon" +
                        if (failed > 0) " (sebagian sumber tidak merespons)." else ". Cari kata kunci untuk hasil lebih spesifik."
                } else {
                    notice = "Katalog gagal dimuat: " + (response.exceptionOrNull()?.message ?: "periksa koneksi") + ". Tekan Coba lagi."
                }
                loading = false
            }
        }
    }

    fun search(term: String) {
        if (offlineMode) {
            val cached = (decodeIds("cached_results") + decodeIds("recent_ids") + decodeIds("bag_ids") + decodeIds("favorites")).distinctBy { it.id }
            results = cached.filter { (it.name + " " + it.prefix).contains(term, true) }
            notice = if (results.isEmpty()) "Ikon tidak ditemukan di cache offline." else results.size.toString() + " ikon ditemukan di cache offline."
            return
        }
        if (term.isBlank()) {
            loadCatalog()
            return
        }
        val token = ++requestToken
        scope.launch {
            loading = true
            notice = "Mencari ikon…"
            val response = withContext(Dispatchers.IO) {
                runCatching {
                    // Iconify melakukan pencarian global lintas koleksi; batas diperbesar agar hasil tidak terpotong terlalu cepat.
                    val url = "https://api.iconify.design/search?query=" + URLEncoder.encode(term, "UTF-8") + "&limit=999"
                    iconClient.newCall(Request.Builder().url(url).header("User-Agent", "IO-Tools-IconStudio/1.0").build()).execute().use { r ->
                        if (!r.isSuccessful) throw IllegalStateException("HTTP " + r.code)
                        val root = JSONObject(r.body?.string().orEmpty())
                        parseIcons(root.optJSONArray("icons"), root.optJSONObject("collections"))
                    }
                }
            }
            if (token == requestToken) {
                if (response.isSuccess) {
                    results = response.getOrNull().orEmpty()
                    prefs.edit().putStringSet("cached_results", results.map { it.id }.toSet()).apply()
                    notice = if (results.isEmpty()) "Ikon tidak ditemukan. Coba kata kunci lain." else results.size.toString() + " ikon ditemukan lintas koleksi."
                } else {
                    notice = "Pencarian gagal: " + (response.exceptionOrNull()?.message ?: "jaringan")
                }
                loading = false
            }
        }
    }
    fun openIcon(icon: IconResult) {
        val token = ++iconLoadToken
        selected = icon
        svg = ""
        codePreview = ""
        similarResults = emptyList()
        recentIds.remove(icon.id)
        recentIds.add(0, icon.id)
        while (recentIds.size > 30) recentIds.removeAt(recentIds.lastIndex)
        persistRecent()
        scope.launch {
            val cacheFile = iconCacheFile(context, icon.id)
            val cached = withContext(Dispatchers.IO) { runCatching { if (cacheFile.exists()) cacheFile.readText() else "" }.getOrDefault("") }
            val loadedSvg = withContext(Dispatchers.IO) {
                if (offlineMode) cached else runCatching {
                    iconClient.newCall(Request.Builder().url("https://api.iconify.design/" + icon.prefix + "/" + icon.name + ".svg").build()).execute().use {
                        if (!it.isSuccessful) throw IllegalStateException("HTTP " + it.code)
                        it.body?.string().orEmpty()
                    }
                }.getOrDefault(cached)
            }
            if (token == iconLoadToken && selected?.id == icon.id) {
                svg = loadedSvg
                if (loadedSvg.isNotBlank()) {
                    withContext(Dispatchers.IO) { runCatching { cacheFile.writeText(loadedSvg) } }
                    prefs.edit().putStringSet("variants:" + icon.id, classifySvgVariants(loadedSvg)).apply()
                }
                if (loadedSvg.isBlank()) notice = "Ikon belum tersimpan untuk mode offline. Hubungkan internet lalu buka ikon ini sekali."
            }
            // Cari ikon terkait secara global, bukan hanya di koleksi yang sama.
            val related = withContext(Dispatchers.IO) {
                runCatching {
                    val term = icon.name.replace('-', ' ').trim()
                    if (term.isBlank() || loadedSvg.isBlank()) emptyList() else {
                        val url = "https://api.iconify.design/search?query=" + URLEncoder.encode(term, "UTF-8") + "&limit=48"
                        val candidates = iconClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                            if (!response.isSuccessful) emptyList() else {
                                val root = JSONObject(response.body?.string().orEmpty())
                                parseIcons(root.optJSONArray("icons"), root.optJSONObject("collections")).filter { it.id != icon.id }
                            }
                        }
                        fun svgMask(source: String): BooleanArray {
                            val bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                            try {
                                SVG.getFromString(source.replace("currentColor", "#202632")).renderToCanvas(NativeCanvas(bitmap))
                                return BooleanArray(48 * 48) { index ->
                                    val pixel = bitmap.getPixel(index % 48, index / 48)
                                    android.graphics.Color.alpha(pixel) > 20 &&
                                        (android.graphics.Color.red(pixel) + android.graphics.Color.green(pixel) + android.graphics.Color.blue(pixel)) < 735
                                }
                            } finally { bitmap.recycle() }
                        }
                        val targetMask = svgMask(loadedSvg)
                        val gate = Semaphore(permits = 6)
                        coroutineScope {
                            candidates.map { candidate -> async(Dispatchers.IO) {
                                gate.withPermit {
                                    runCatching {
                                        val raw = iconClient.newCall(Request.Builder().url("https://api.iconify.design/" + candidate.prefix + "/" + candidate.name + ".svg").build()).execute().use { response ->
                                            if (!response.isSuccessful) throw IllegalStateException("HTTP " + response.code)
                                            response.body?.string().orEmpty()
                                        }
                                        val candidateMask = svgMask(raw)
                                        var intersection = 0
                                        var union = 0
                                        for (index in targetMask.indices) {
                                            if (targetMask[index] || candidateMask[index]) union++
                                            if (targetMask[index] && candidateMask[index]) intersection++
                                        }
                                        candidate to if (union == 0) 0f else intersection.toFloat() / union
                                    }.getOrNull()
                                }
                            } }.awaitAll().filterNotNull().sortedByDescending { it.second }.take(8).map { it.first }
                        }
                    }
                }.getOrDefault(emptyList())
            }
            if (token == iconLoadToken && selected?.id == icon.id) similarResults = related
        }
    }

    LaunchedEffect(Unit) {
        // Pulihkan tautan Bag/sketsa yang dibuka melalui iottools://icon-studio.
        prefs.getString("shared_bag", null)?.let { encoded ->
            runCatching {
                val raw = String(Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
                raw.split("|").filter { it.isNotBlank() }.forEach { id ->
                    val parts = id.split(":", limit = 2)
                    if (parts.size == 2 && bag.none { it.id == id }) bag.add(IconResult(id, parts[0], parts[1]))
                }
                persistBag()
                tab = "Bag"
            }
            prefs.edit().remove("shared_bag").apply()
        }
        prefs.getString("shared_draw", null)?.let { encoded ->
            runCatching {
                val raw = String(Base64.decode(encoded, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
                val versioned = raw.startsWith("v2:")
                val payload = if (versioned) raw.removePrefix("v2:") else raw
                val restored = payload.split(";").filter { it.isNotBlank() }.mapNotNull { stroke ->
                    val points = stroke.split(",").mapNotNull { pair ->
                        val xy = pair.split(":")
                        if (xy.size != 2) null else runCatching { Offset(xy[0].toFloat(), xy[1].toFloat()) }.getOrNull()
                    }
                    points.takeIf { it.isNotEmpty() }
                }
                strokes.clear()
                if (versioned) restored.forEach { strokes.add(InkStroke(it)) }
                else {
                    val allPoints = restored.flatten()
                    if (allPoints.isNotEmpty()) {
                        val minX = allPoints.minOf { it.x }; val maxX = allPoints.maxOf { it.x }
                        val minY = allPoints.minOf { it.y }; val maxY = allPoints.maxOf { it.y }
                        val scale = 980f / maxOf(1f, maxOf(maxX - minX, maxY - minY))
                        restored.forEach { points -> strokes.add(InkStroke(points.map { Offset(10f + (it.x - minX) * scale, 10f + (it.y - minY) * scale) })) }
                    }
                }
            }
            prefs.edit().remove("shared_draw").apply()
        }
        if (offlineMode) {
            results = (decodeIds("cached_results") + decodeIds("recent_ids") + decodeIds("bag_ids") + decodeIds("favorites")).distinctBy { it.id }
            notice = "Mode offline • " + results.size + " ikon tersimpan tersedia."
        } else if (results.isEmpty()) loadCatalog()
    }

    fun matchSketch() {
        if (strokes.isEmpty()) { search(query); return }
        if (results.isEmpty()) {
            matchAfterCatalog = true
            if (!loading) loadCatalog() else notice = "Katalog sedang dimuat. Pencocokan sketsa akan berjalan otomatis setelah katalog siap."
            return
        }
        val token = ++requestToken
        val sketchSnapshot = strokes.toList()
        val candidates = results.toList()
        scope.launch {
            loading = true
            notice = "Mencocokkan " + candidates.size + " hasil pencarian global…"
            val ranked = withContext(Dispatchers.IO) {
                val drawing = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                val canvas = NativeCanvas(drawing)
                val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.BLACK
                    strokeWidth = 3.2f
                    strokeCap = android.graphics.Paint.Cap.ROUND
                    strokeJoin = android.graphics.Paint.Join.ROUND
                    style = android.graphics.Paint.Style.STROKE
                }
                val all = sketchSnapshot.flatMap { it.points }
                if (all.isNotEmpty()) {
                    val minX = all.minOf { it.x }; val maxX = all.maxOf { it.x }
                    val minY = all.minOf { it.y }; val maxY = all.maxOf { it.y }
                    val scale = 38f / maxOf(1f, maxOf(maxX - minX, maxY - minY))
                    sketchSnapshot.forEach { stroke ->
                        if (stroke.points.size == 1) {
                            val p = stroke.points.first()
                            canvas.drawPoint(5f + (p.x - minX) * scale, 5f + (p.y - minY) * scale, paint)
                        } else {
                            val path = android.graphics.Path()
                            stroke.points.forEachIndexed { index, p ->
                                val x = 5f + (p.x - minX) * scale
                                val y = 5f + (p.y - minY) * scale
                                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            canvas.drawPath(path, paint)
                        }
                    }
                }
                fun mask(bitmap: Bitmap): BooleanArray = BooleanArray(48 * 48) { i ->
                    val px = bitmap.getPixel(i % 48, i / 48)
                    android.graphics.Color.alpha(px) > 20 &&
                        (android.graphics.Color.red(px) + android.graphics.Color.green(px) + android.graphics.Color.blue(px)) < 735
                }
                val queryMask = mask(drawing)
                drawing.recycle()
                val downloadGate = Semaphore(permits = 6)
                coroutineScope {
                    candidates.map { item ->
                        async(Dispatchers.IO) {
                            downloadGate.withPermit {
                            runCatching {
                                val raw = iconClient.newCall(Request.Builder().url("https://api.iconify.design/" + item.prefix + "/" + item.name + ".svg").build()).execute().use {
                                    if (!it.isSuccessful) throw IllegalStateException("HTTP " + it.code)
                                    it.body?.string().orEmpty()
                                }
                                val iconBitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
                                try {
                                    SVG.getFromString(raw.replace("currentColor", "#202632")).renderToCanvas(NativeCanvas(iconBitmap))
                                    val iconMask = mask(iconBitmap)
                                    var intersection = 0
                                    var union = 0
                                    for (i in queryMask.indices) {
                                        if (queryMask[i] || iconMask[i]) union++
                                        if (queryMask[i] && iconMask[i]) intersection++
                                    }
                                    item to if (union == 0) 0f else intersection.toFloat() / union
                                } finally {
                                    iconBitmap.recycle()
                                }
                            }.getOrNull()
                            }
                        }
                    }.awaitAll().filterNotNull().sortedByDescending { it.second }
                }
            }
            if (token == requestToken) {
                results = ranked.map { it.first }
                notice = "Pencocokan visual selesai: " + ranked.size + " dari " + candidates.size + " ikon hasil pencarian global berhasil dibandingkan."
                loading = false
            }
        }
    }

    LaunchedEffect(loading, results, matchAfterCatalog) {
        if (!loading && matchAfterCatalog && results.isNotEmpty()) {
            matchAfterCatalog = false
            matchSketch()
        }
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF11151D)).padding(horizontal = 13.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text("Icon Studio", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Gambar, cari, simpan, dan ekspor ikon", color = Color(0xFF9AA6B7), fontSize = 10.sp)
            }
            Row {
                IconButton(onClick = { tab = "Favorit" }) { Icon(Icons.Default.Favorite, "Favorit", tint = Color(0xFFE7A5B5)) }
                IconButton(onClick = { tab = "Bag" }) { BadgedBox(badge = { if (bag.isNotEmpty()) Badge { Text(bag.size.toString()) } }) { Icon(Icons.Default.ShoppingBag, "Bag", tint = Color(0xFFE6C58C)) } }
            }
        }
        OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
            placeholder = { Text("Cari ikon: home, arrow, camera...", fontSize = 12.sp) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = { IconButton(onClick = { search(query) }) { Icon(Icons.Default.ArrowForward, "Cari") } },
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Color(0xFF9CB6E8), unfocusedBorderColor = Color(0xFF394252), focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedContainerColor = Color(0xFF1B2230), unfocusedContainerColor = Color(0xFF1B2230)))
        Text("Area sketsa", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Box(Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(15.dp)).background(Color(0xFFF8F8F5)).border(1.dp, Color(0xFF394252), RoundedCornerShape(15.dp))) {
            Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
                val canvasWidth = size.width.coerceAtLeast(1)
                val canvasHeight = size.height.coerceAtLeast(1)
                fun normalized(point: Offset) = Offset(point.x / canvasWidth * 1000f, point.y / canvasHeight * 1000f)
                detectDragGestures(onDragStart = { strokes.add(InkStroke(listOf(normalized(it)))); redo.clear() }, onDrag = { change, _ ->
                    change.consume()
                    if (strokes.isNotEmpty()) { val last = strokes.last(); strokes[strokes.lastIndex] = last.copy(points = last.points + normalized(change.position)) }
                })
            }) {
                strokes.forEach { stroke ->
                    val mapped = stroke.points.map { Offset(it.x / 1000f * size.width, it.y / 1000f * size.height) }
                    if (mapped.size == 1) drawCircle(Color(0xFF202632), 3.dp.toPx(), mapped.first())
                    else {
                        val path = Path().apply { moveTo(mapped.first().x, mapped.first().y); mapped.drop(1).forEach { lineTo(it.x, it.y) } }
                        drawPath(path, Color(0xFF202632), style = androidx.compose.ui.graphics.drawscope.Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                    }
                }
            }
            if (strokes.isEmpty()) Text("Gambar bentuk ikon di sini", color = Color(0xFF87909D), modifier = Modifier.align(Alignment.Center), fontSize = 12.sp)
            Row(Modifier.align(Alignment.BottomEnd).padding(7.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SmallFloatingActionButton(onClick = { if (strokes.isNotEmpty()) redo.add(strokes.removeAt(strokes.lastIndex)) }, containerColor = Color.White) { Icon(Icons.Default.Undo, "Undo", tint = Color.DarkGray) }
                SmallFloatingActionButton(onClick = { if (redo.isNotEmpty()) strokes.add(redo.removeAt(redo.lastIndex)) }, containerColor = Color.White) { Icon(Icons.Default.Redo, "Redo", tint = Color.DarkGray) }
                SmallFloatingActionButton(onClick = { strokes.clear(); redo.clear() }, containerColor = Color.White) { Icon(Icons.Default.Delete, "Hapus", tint = Color.DarkGray) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Button(onClick = { if (strokes.isNotEmpty()) matchSketch() else search(query) }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF8FA9D9))) {
                Icon(Icons.Default.Draw, null); Spacer(Modifier.width(5.dp)); Text("Cari ikon")
            }
            OutlinedButton(onClick = {
                val payload = "v2:" + strokes.joinToString(";") { stroke -> stroke.points.joinToString(",") { it.x.toInt().toString() + ":" + it.y.toInt() } }
                val encoded = Base64.encodeToString(payload.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                share("Pulihkan sketsa Icon Studio: iottools://icon-studio?draw=" + encoded)
            }) { Icon(Icons.Default.Share, "Bagikan sketsa") }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("Semua", "Favorit", "Terbaru", "Koleksi", "Bag").forEach { FilterChip(selected = tab == it, onClick = { tab = it }, label = { Text(it, fontSize = 10.sp) }) }
            FilterChip(selected = offlineMode, onClick = {
                offlineMode = !offlineMode
                prefs.edit().putBoolean("offline_mode", offlineMode).apply()
                if (offlineMode) {
                    results = (decodeIds("cached_results") + decodeIds("recent_ids") + decodeIds("bag_ids") + decodeIds("favorites")).distinctBy { it.id }
                    notice = "Mode offline aktif • " + results.size + " ikon tersimpan tersedia."
                } else {
                    notice = "Mode online aktif."
                    if (query.isNotBlank()) search(query) else loadCatalog()
                }
            }, label = { Text(if (offlineMode) "Offline aktif" else "Offline", fontSize = 10.sp) })
        }
        Text("Kategori koleksi • pilih lebih dari satu", color = Color(0xFF9AA6B7), fontSize = 9.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            results.map { it.category.ifBlank { it.prefix } }.distinct().sorted().take(24).forEach { category ->
                FilterChip(selected = category in selectedCategories, onClick = {
                    if (category in selectedCategories) selectedCategories.remove(category) else selectedCategories.add(category)
                }, label = { Text(category, fontSize = 9.sp) })
            }
            if (selectedCategories.isNotEmpty()) TextButton(onClick = { selectedCategories.clear() }) { Text("Reset", fontSize = 9.sp) }
        }
        if (!offlineMode && results.isNotEmpty()) {
            OutlinedButton(onClick = {
                val snapshot = results.take(100)
                scope.launch {
                    loading = true
                    notice = "Menyimpan " + snapshot.size + " ikon untuk offline…"
                    val savedCount = withContext(Dispatchers.IO) {
                        val gate = Semaphore(permits = 6)
                        coroutineScope {
                            snapshot.map { item -> async(Dispatchers.IO) {
                                gate.withPermit {
                                    runCatching {
                                        val raw = iconClient.newCall(Request.Builder().url("https://api.iconify.design/" + item.prefix + "/" + item.name + ".svg").build()).execute().use { response ->
                                            if (!response.isSuccessful) throw IllegalStateException("HTTP " + response.code)
                                            response.body?.string().orEmpty()
                                        }
                                        if (raw.isBlank()) false else {
                                            iconCacheFile(context, item.id).writeText(raw)
                                            prefs.edit().putStringSet("variants:" + item.id, classifySvgVariants(raw)).apply()
                                            true
                                        }
                                    }.getOrDefault(false)
                                }
                            } }.awaitAll().count { it }
                        }
                    }
                    loading = false
                    notice = savedCount.toString() + " dari " + snapshot.size + " ikon berhasil disimpan untuk offline."
                }
            }, modifier = Modifier.fillMaxWidth()) { Text("Simpan hingga 100 ikon untuk offline") }
        }
        Text("Varian visual dari SVG yang sudah dianalisis", color = Color(0xFF9AA6B7), fontSize = 9.sp)
        Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf("Line", "Filled", "Duotone", "Color").forEach { variant ->
                FilterChip(selected = variant in selectedVariants, onClick = {
                    if (variant in selectedVariants) selectedVariants.remove(variant) else selectedVariants.add(variant)
                }, label = { Text(variant, fontSize = 9.sp) })
            }
            if (selectedVariants.isNotEmpty()) TextButton(onClick = { selectedVariants.clear() }) { Text("Reset", fontSize = 9.sp) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(when (tab) { "Bag" -> "Bag ikon"; "Favorit" -> "Favorit"; "Terbaru" -> "Ikon terbaru"; "Koleksi" -> "Koleksi tersimpan"; else -> "Hasil pencarian lintas koleksi" }, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text((if (tab == "Bag") bag.size else if (tab == "Favorit") favorites.size else results.size).toString() + " ikon", color = Color(0xFF9AA6B7), fontSize = 10.sp)
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xFF9CB6E8))
        if (notice.isNotEmpty()) {
            Text(notice, color = if (results.isNotEmpty()) Color(0xFF9AA6B7) else Color(0xFFE6A5A5), fontSize = 10.sp)
            if (!loading && results.isEmpty()) TextButton(onClick = { loadCatalog() }) { Text("Coba lagi") }
        }
        val baseShown = when (tab) {
            "Bag" -> bag.toList()
            "Favorit" -> favorites.mapNotNull { id ->
                val parts = id.split(":", limit = 2)
                if (parts.size == 2) IconResult(id, parts[0], parts[1]) else null
            }
            "Terbaru" -> recentIds.mapNotNull { id ->
                val parts = id.split(":", limit = 2)
                if (parts.size == 2) IconResult(id, parts[0], parts[1]) else null
            }
            "Koleksi" -> results.filter { it.prefix in bookmarkedCollections }
            else -> results
        }
        val shown = baseShown.filter { item ->
            val categoryMatch = selectedCategories.isEmpty() || item.category.ifBlank { item.prefix } in selectedCategories
            val actualVariants = prefs.getStringSet("variants:" + item.id, emptySet()) ?: emptySet()
            val variantMatch = selectedVariants.isEmpty() || selectedVariants.any { it in actualVariants }
            categoryMatch && variantMatch
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 10.dp)) {
            items(shown, key = { it.id }) { item ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(Color(0xFF1B2230)).clickable { openIcon(item) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(38.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF293346)), contentAlignment = Alignment.Center) { Text(item.name.take(1).uppercase(), color = Color(0xFFB7C8E8), fontSize = 17.sp, fontWeight = FontWeight.Bold) }
                    Column(Modifier.weight(1f).padding(start = 9.dp)) {
                        Text(item.name.replace('-', ' '), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text(item.prefix, color = Color(0xFF9AA6B7), fontSize = 9.sp)
                    }
                    IconButton(onClick = {
                        if (bag.any { it.id == item.id }) bag.removeAll { it.id == item.id } else bag.add(item)
                        persistBag()
                    }) { Icon(Icons.Default.AddShoppingCart, "Bag", tint = Color(0xFFE6C58C)) }
                    IconButton(onClick = { if (favorites.contains(item.id)) favorites.remove(item.id) else favorites.add(item.id); prefs.edit().putStringSet("favorites", favorites.toSet()).apply() }) { Icon(Icons.Default.Favorite, "Favorit", tint = if (favorites.contains(item.id)) Color(0xFFE7A5B5) else Color(0xFF657184)) }
                    IconButton(onClick = {
                        if (item.prefix in bookmarkedCollections) bookmarkedCollections.remove(item.prefix) else bookmarkedCollections.add(item.prefix)
                        persistCollections()
                    }) { Icon(Icons.Default.Bookmark, "Bookmark koleksi", tint = if (item.prefix in bookmarkedCollections) Color(0xFF9CB6E8) else Color(0xFF657184)) }
                }
            }
        }
        if (tab == "Bag" && bag.isNotEmpty()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    val payload = bag.joinToString("|") { it.id }
                    val encoded = Base64.encodeToString(payload.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                    share("Pulihkan Bag Icon Studio: iottools://icon-studio?bag=" + encoded)
                }, modifier = Modifier.weight(1f)) { Text("Bagikan Bag") }
                OutlinedButton(onClick = {
                    scope.launch {
                        val bytes = withContext(Dispatchers.IO) {
                            ByteArrayOutputStream().use { buffer ->
                                ZipOutputStream(buffer).use { zip ->
                                    bag.toList().forEach { item ->
                                        val raw = runCatching { iconClient.newCall(Request.Builder().url("https://api.iconify.design/" + item.prefix + "/" + item.name + ".svg").build()).execute().use { response -> if (response.isSuccessful) response.body?.bytes() ?: byteArrayOf() else byteArrayOf() } }.getOrDefault(byteArrayOf())
                                        if (raw.isNotEmpty()) {
                                            zip.putNextEntry(ZipEntry(item.id.replace(':', '-') + ".svg")); zip.write(raw); zip.closeEntry()
                                        }
                                    }
                                }
                                buffer.toByteArray()
                            }
                        }
                        export("icon-bag.zip", "application/zip", bytes = bytes)
                    }
                }, modifier = Modifier.weight(1f)) { Text("ZIP SVG") }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = {
                    scope.launch {
                        val sprite = withContext(Dispatchers.IO) {
                            val symbols = bag.toList().mapNotNull { item ->
                                runCatching {
                                    val raw = iconClient.newCall(Request.Builder().url("https://api.iconify.design/" + item.prefix + "/" + item.name + ".svg").build()).execute().use { response ->
                                        if (!response.isSuccessful) throw IllegalStateException("HTTP " + response.code)
                                        response.body?.string().orEmpty()
                                    }
                                    if (raw.isBlank()) null else svgSymbol(raw, item.id)
                                }.getOrNull()
                            }
                            "<svg xmlns=\"http://www.w3.org/2000/svg\">" + symbols.joinToString("") + "</svg>"
                        }
                        export("icon-bag-sprite.svg", "image/svg+xml", sprite)
                    }
                }, modifier = Modifier.weight(1f)) { Text("SVG Sprite") }
                OutlinedButton(onClick = {
                    scope.launch {
                        val fontSvg = withContext(Dispatchers.IO) {
                            val glyphs = bag.toList().mapIndexedNotNull { index, item ->
                                runCatching {
                                    val raw = iconClient.newCall(Request.Builder().url("https://api.iconify.design/" + item.prefix + "/" + item.name + ".svg").build()).execute().use { it.body?.string().orEmpty() }
                                    val path = Regex("<path[^>]*d=[\\\"']([^\\\"']+)[\\\"'][^>]*/?>").find(raw)?.groupValues?.get(1) ?: return@runCatching null
                                    "<glyph glyph-name=\"" + item.name + "\" unicode=\"" + (0xE000 + index).toChar() + "\" d=\"" + path.replace("&", "&amp;").replace("\"", "&quot;") + "\"/>"
                                }.getOrNull()
                            }
                            "<svg xmlns=\"http://www.w3.org/2000/svg\"><defs><font id=\"IOIconFont\" horiz-adv-x=\"1000\"><font-face font-family=\"IOIconFont\" units-per-em=\"1000\" ascent=\"850\" descent=\"-150\"/>" + glyphs.joinToString("") + "</font></defs></svg>"
                        }
                        export("io-icon-font.svg", "image/svg+xml", fontSvg)
                    }
                }, modifier = Modifier.weight(1f)) { Text("SVG Font (lama)") }
            }
        }
    }

    selected?.let { item ->
        AlertDialog(onDismissRequest = { selected = null; svg = "" }, title = { Text(item.id) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (svg.isBlank()) CircularProgressIndicator() else {
                    IconSvgPreview(svg, Modifier.size(76.dp).align(Alignment.CenterHorizontally))
                    Text("Pratinjau SVG • " + svg.length + " karakter", fontSize = 10.sp)
                }
                if (similarResults.isNotEmpty()) {
                    Text("Ikon serupa dari berbagai koleksi", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        similarResults.forEach { related ->
                            AssistChip(onClick = { openIcon(related) }, label = { Text(related.prefix + ":" + related.name, fontSize = 8.sp) })
                        }
                    }
                }
                Text("Lisensi: " + item.license + if (item.author.isBlank()) "" else " • " + item.author, fontSize = 10.sp)
                var format by remember(item.id) { mutableStateOf("SVG") }
                var color by remember(item.id) { mutableStateOf("#202632") }
                OutlinedTextField(value = color, onValueChange = { color = it }, label = { Text("Warna ikon") }, singleLine = true)
                Row(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("SVG", "Symbol", "PNG", "JPG", "Data URL", "CSS", "UnoCSS", "Unplugin", "React", "Vue", "Svelte", "Solid", "Qwik", "Astro", "React Native").forEach { FilterChip(selected = format == it, onClick = { format = it }, label = { Text(it, fontSize = 9.sp) }) }
                }
                Button(onClick = {
                    codePreview = ""
                    val colored = svg.replace("currentColor", color)
                    when (format) {
                        "SVG" -> export(item.name + ".svg", "image/svg+xml", colored)
                        "Symbol" -> export(item.name + "-symbol.svg", "image/svg+xml", "<svg xmlns=\"http://www.w3.org/2000/svg\">" + svgSymbol(colored, item.name) + "</svg>")
                        "PNG", "JPG" -> runCatching {
                            val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                            val canvas = NativeCanvas(bitmap)
                            val stream = ByteArrayOutputStream()
                            try {
                                if (format == "JPG") canvas.drawColor(android.graphics.Color.WHITE)
                                SVG.getFromString(colored).renderToCanvas(canvas)
                                bitmap.compress(if (format == "JPG") Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 95, stream)
                                export(item.name + if (format == "JPG") ".jpg" else ".png", if (format == "JPG") "image/jpeg" else "image/png", bytes = stream.toByteArray())
                            } finally {
                                bitmap.recycle()
                                stream.close()
                            }
                        }.onFailure { Toast.makeText(context, "Konversi gagal", Toast.LENGTH_SHORT).show() }
                        "Data URL" -> {
                            val data = "data:image/svg+xml;base64," + Base64.encodeToString(colored.toByteArray(), Base64.NO_WRAP)
                            export(item.name + "-data-url.txt", "text/plain", data)
                        }
                        "CSS" -> {
                            val data = "data:image/svg+xml;base64," + Base64.encodeToString(colored.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                            export(item.name + ".css", "text/css", ".icon-" + item.name.replace('-', '_') + " { display:inline-block; width:1em; height:1em; background-color:currentColor; mask: url('" + data + "') center/contain no-repeat; -webkit-mask: url('" + data + "') center/contain no-repeat; }")
                        }
                        else -> {
                            val quotedSvg = JSONObject.quote(colored)
                            val snippet = when (format) {
                                "UnoCSS" -> "i-" + item.prefix + ":" + item.name
                                "Unplugin" -> "import Icon from '~icons/" + item.prefix + "/" + item.name + "';"
                                "React" -> "const svg = " + quotedSvg + ";\\nexport default () => <span dangerouslySetInnerHTML={{ __html: svg }} />;"
                                "Vue" -> "<script setup>const svg = " + quotedSvg + "</script>\n<template><span v-html=\"svg\" /></template>"
                                "Svelte" -> "<script>const svg = " + quotedSvg + "</script>\\n<span>{@html svg}</span>"
                                "Solid" -> "const svg = " + quotedSvg + ";\\nreturn <span innerHTML={svg} />;"
                                "Qwik" -> "const svg = " + quotedSvg + ";\\n<span dangerouslySetInnerHTML={svg} />"
                                "Astro" -> "---\\n---\\n" + colored
                                else -> "import { SvgXml } from 'react-native-svg';\\nconst xml = " + quotedSvg + ";\\nexport default () => <SvgXml xml={xml} />;"
                            }
                            codePreview = snippet
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(format, snippet))
                        }
                    }
                    if (codePreview.isNotBlank()) Toast.makeText(context, "Kode disalin", Toast.LENGTH_SHORT).show()
                    else Toast.makeText(context, "Format diproses", Toast.LENGTH_SHORT).show()
                }, enabled = svg.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Salin / Simpan") }
                if (codePreview.isNotBlank()) Text(codePreview, color = Color(0xFF9AA6B7), fontSize = 8.sp, maxLines = 6)
                OutlinedButton(onClick = { share("Ikon " + item.id + "\nhttps://api.iconify.design/" + item.prefix + "/" + item.name + ".svg") }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Share, null); Spacer(Modifier.width(5.dp)); Text("Bagikan tautan ikon") }
            }
        }, confirmButton = { TextButton(onClick = { selected = null; svg = "" }) { Text("Tutup") } })
    }
}
