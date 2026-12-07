package dev.andikune.iottools.tools.terabox

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.URLUtil
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.andikune.iottools.tools.common.AppDownloadManager
import dev.andikune.iottools.ui.components.CyberTextField
import dev.andikune.iottools.ui.components.DownloadProgressCard
import dev.andikune.iottools.ui.components.saveToolLinkHistory
import dev.andikune.iottools.ui.theme.AccentCyan
import dev.andikune.iottools.ui.theme.AccentEmerald
import dev.andikune.iottools.ui.theme.AccentRose
import dev.andikune.iottools.ui.theme.SlateCanvas
import dev.andikune.iottools.ui.theme.SlateElevated
import dev.andikune.iottools.ui.theme.TextPrimary
import dev.andikune.iottools.ui.theme.TextSecondary
import java.util.Locale
import kotlinx.coroutines.delay

private data class TeraBoxStage(val title: String, val detail: String)

private val teraBoxStages = listOf(
    TeraBoxStage("Website", "TeraDownloader"),
    TeraBoxStage("Proses", "Membaca hasil link"),
    TeraBoxStage("FastDL", "Menyiapkan file"),
    TeraBoxStage("File", "Unduhan siap")
)

@Composable
fun TeraBoxDownloaderScreen() {
    val context = LocalContext.current
    val webView = remember(context) { WebView(context) }
    val webViews = remember(webView) { mutableStateListOf(webView) }
    var activeWebView by remember(webView) { mutableStateOf(webView) }
    val webContainer = remember(context, webView) {
        FrameLayout(context).apply {
            addView(webView, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ))
        }
    }
    var link by remember { mutableStateOf("") }
    var webViewVisible by remember { mutableStateOf(false) }
    var pageLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var pageReady by remember { mutableStateOf(false) }
    var loadGeneration by remember { mutableStateOf(0) }
    var currentStage by remember { mutableStateOf(0) }
    val completedStages = remember { mutableStateListOf<Int>() }
    var pageHint by remember { mutableStateOf("Menunggu website dibuka.") }
    var error by remember { mutableStateOf<String?>(null) }

    fun updateStage(rawUrl: String?, finished: Boolean) {
        val uri = runCatching { android.net.Uri.parse(rawUrl.orEmpty()) }.getOrNull() ?: return
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
        val normalizedPath = path.trimEnd('/').ifBlank { "/" }
        val detected = when {
            host == "teradownloader.com" && normalizedPath == "/id" -> 0
            host == "teradownloader.com" && normalizedPath.startsWith("/download") -> 1
            host == "fastdl.teradownloader.com" -> 2
            else -> {
                if (host == "play.terafile.workers.dev") {
                    pageHint = "Server sedang menyiapkan sumber file. Menunggu tombol unduhan akhir."
                } else if (host.isNotBlank()) {
                    pageHint = "Membaca halaman perantara di dalam WebView."
                }
                return
            }
        }
        // A stage is only marked passed after navigation reaches the next known stage.
        for (stage in 0 until detected) {
            if (stage !in completedStages) completedStages.add(stage)
        }
        currentStage = detected
        pageHint = when (detected) {
            0 -> "Website TeraDownloader terbuka. Tautan akan diisikan ke kolom website."
            1 -> "TeraDownloader sedang memproses tautan dan menyiapkan hasil."
            else -> "FastDL aktif. Tekan Start Download, tunggu, lalu tekan Download Now."
        }
    }

    fun refreshBackState() {
        canGoBack = activeWebView.canGoBack() || webViews.size > 1
    }

    fun pasteLink() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
        if (pasted.isBlank()) {
            Toast.makeText(context, "Clipboard kosong.", Toast.LENGTH_SHORT).show()
        } else {
            link = pasted.trim()
            error = null
        }
    }

    fun openLink() {
        if (!TeraBoxResolver.isSupportedUrl(link)) {
            error = "Masukkan tautan berbagi TeraBox publik yang valid."
            return
        }
        error = null
        webViewVisible = true
        pageReady = false
        pageLoading = true
        canGoBack = false
        currentStage = 0
        completedStages.clear()
        pageHint = "Membuka website TeraDownloader…"
        loadGeneration += 1
        saveToolLinkHistory(context, "terabox", link.trim(), "Halaman dibuka di WebView")
        activeWebView = webView
        webViews.drop(1).forEach { child ->
            webContainer.removeView(child)
            child.stopLoading()
            child.destroy()
        }
        while (webViews.size > 1) webViews.removeAt(webViews.lastIndex)
        webView.visibility = View.VISIBLE
        // Begin at the same landing page used in the user's Chrome flow.
        webView.loadUrl("https://teradownloader.com/id")
    }

    fun closePopup() {
        if (webViews.size <= 1) return
        val closing = webViews.removeAt(webViews.lastIndex)
        webContainer.removeView(closing)
        closing.stopLoading()
        closing.destroy()
        activeWebView = webViews.last()
        activeWebView.visibility = View.VISIBLE
        updateStage(activeWebView.url, true)
        refreshBackState()
    }

    fun goBackOnePage() {
        if (activeWebView.canGoBack()) {
            activeWebView.goBack()
        } else if (webViews.size > 1) {
            closePopup()
        } else {
            webView.stopLoading()
            webViewVisible = false
            pageLoading = false
            pageReady = false
            canGoBack = false
        }
    }

    LaunchedEffect(loadGeneration, pageLoading) {
        if (pageLoading && webViewVisible) {
            delay(60_000L)
            if (pageLoading && webViewVisible) {
                pageLoading = false
                error = "Halaman terlalu lama dimuat. Periksa koneksi lalu tekan Muat ulang."
            }
        }
    }

    DisposableEffect(webView) {
        fun configurePage(target: WebView) {
            TeraBoxResolver.configure(target)
            target.isFocusable = true
            target.isFocusableInTouchMode = true
            target.webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (view === activeWebView) {
                        if (newProgress >= 100) {
                            pageLoading = false
                            pageReady = true
                            updateStage(view?.url, true)
                        } else if (webViewVisible) {
                            pageLoading = true
                            pageReady = false
                        }
                    }
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: android.os.Message?
                ): Boolean {
                    if (resultMsg == null || webViews.size >= 6) return false
                    val parent = view ?: return false
                    val popup = WebView(context)
                    configurePage(popup)
                    popup.visibility = View.VISIBLE
                    pageHint = "Membuka halaman lanjutan di dalam WebView…"
                    webContainer.addView(
                        popup,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                    parent.visibility = View.GONE
                    webViews.add(popup)
                    activeWebView = popup
                    pageLoading = true
                    pageReady = false
                    val transport = resultMsg.obj as? WebView.WebViewTransport ?: run {
                        webContainer.removeView(popup)
                        webViews.remove(popup)
                        parent.visibility = View.VISIBLE
                        activeWebView = parent
                        popup.destroy()
                        return false
                    }
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    refreshBackState()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (window != null && window === activeWebView && webViews.size > 1) {
                        closePopup()
                    }
                }
            }
            target.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    if (view === activeWebView) {
                        pageLoading = true
                        pageReady = false
                        updateStage(url, false)
                        refreshBackState()
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (view === activeWebView) updateStage(url, true)
                    if (view === activeWebView && view === webView &&
                        url?.let { runCatching { android.net.Uri.parse(it).path.orEmpty().trimEnd('/') == "/id" }.getOrDefault(false) } == true
                    ) {
                        val encodedLink = org.json.JSONObject.quote(link.trim())
                        val fillScript = """
                            (function() {
                              const fields = Array.from(document.querySelectorAll('input,textarea'))
                                .filter(el => !el.disabled && el.type !== 'hidden' && el.type !== 'submit' &&
                                  el.type !== 'button' && el.getClientRects().length);
                              const field = fields.find(el => /terabox|link|url|paste|tautan/i.test(
                                [el.placeholder, el.getAttribute('aria-label'), el.name, el.id].join(' ')
                              )) || fields.find(el => el.tagName === 'TEXTAREA' || el.type === 'url' || el.type === 'text');
                              if (!field) return 'not-found';
                              const proto = field.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
                              const setter = Object.getOwnPropertyDescriptor(proto, 'value')?.set;
                              if (setter) setter.call(field, $encodedLink); else field.value = $encodedLink;
                              field.dispatchEvent(new Event('input', { bubbles: true }));
                              field.dispatchEvent(new Event('change', { bubbles: true }));
                              return 'filled';
                            })();
                        """.trimIndent()
                        view?.evaluateJavascript(fillScript) { result ->
                            pageHint = if (result?.contains("filled") == true) {
                                "Tautan sudah diisikan. Tekan tombol proses pada website untuk melanjutkan."
                            } else {
                                "Website terbuka. Masukkan tautan TeraBox pada kolom website, lalu mulai proses."
                            }
                        }
                    }
                    if (view === activeWebView) {
                        refreshBackState()
                        if (view?.progress == 100) {
                            pageLoading = false
                            pageReady = true
                        }
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val scheme = request?.url?.scheme?.lowercase(Locale.ROOT) ?: return false
                    if (scheme == "https" || scheme == "http" || scheme == "about" || scheme == "javascript") return false
                    Toast.makeText(context, "Tautan eksternal diblokir demi keamanan.", Toast.LENGTH_SHORT).show()
                    return true
                }

                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, loadError: WebResourceError?) {
                    if (view === activeWebView && request?.isForMainFrame == true) {
                        pageLoading = false
                        pageReady = false
                        error = "Halaman gagal dimuat. Periksa koneksi lalu tekan Muat ulang."
                    }
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    response: android.webkit.WebResourceResponse?
                ) {
                    if (view === activeWebView && request?.isForMainFrame == true && (response?.statusCode ?: 0) >= 400) {
                        pageLoading = false
                        pageReady = false
                        error = "Halaman menolak permintaan (HTTP ${response?.statusCode}). Coba muat ulang atau selesaikan verifikasi jika diminta."
                    }
                }
            }
            target.setDownloadListener(DownloadListener { url, userAgent, disposition, mimeType, _ ->
                if (!TeraBoxResolver.isSafeDirectUrl(url)) {
                    error = "Tautan unduhan belum lolos validasi keamanan. File tidak diunduh."
                    return@DownloadListener
                }
                val name = URLUtil.guessFileName(url, disposition, mimeType).ifBlank { "terabox_file" }
                val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                val mime = mimeType?.takeIf { it.isNotBlank() } ?: when (extension) {
                    "mp4", "m4v" -> "video/mp4"
                    "webm" -> "video/webm"
                    "mkv" -> "video/x-matroska"
                    "mp3" -> "audio/mpeg"
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    else -> "application/octet-stream"
                }
                AppDownloadManager.startDownload(
                    context = context,
                    directUrl = url,
                    suggestedFileName = name,
                    title = "TeraBox · $name",
                    mimeType = mime,
                    customHeaders = mapOf(
                        "Referer" to (target.url ?: "https://fastdl.teradownloader.com/"),
                        "User-Agent" to (userAgent?.takeIf { it.isNotBlank() } ?: target.settings.userAgentString)
                    )
                )
                for (stage in 0..2) {
                    if (stage !in completedStages) completedStages.add(stage)
                }
                if (3 !in completedStages) completedStages.add(3)
                currentStage = 3
                pageHint = "File berhasil diteruskan ke pengelola download IO Tools."
                pageLoading = false
                error = null
            })
        }

        configurePage(webView)
        onDispose {
            webViews.toList().forEach { page ->
                page.stopLoading()
                page.setDownloadListener(null)
                page.destroy()
            }
            webViews.clear()
        }
    }

    BackHandler(enabled = webViewVisible) { goBackOnePage() }

    Column(
        modifier = Modifier.fillMaxSize().background(SlateCanvas).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("TERABOX DOWNLOADER", color = TextPrimary, style = MaterialTheme.typography.titleLarge)
        Text(
            "Tempel tautan berbagi TeraBox. Halaman lanjutan dan popup diproses di dalam IO Tools tanpa menampilkan tab browser.",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall
        )
        Card(colors = CardDefaults.cardColors(containerColor = SlateElevated), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CyberTextField(
                    value = link,
                    onValueChange = { link = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = "Link berbagi TeraBox",
                    placeholder = "Tempel link berbagi TeraBox di sini",
                    historyScope = "terabox",
                    historyTitle = "TeraBox"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = ::pasteLink, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null)
                        Text(" Tempel")
                    }
                    Button(
                        onClick = ::openLink,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color.Black)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null)
                        Text(if (webViewVisible) " Muat ulang" else " Buka WebView")
                    }
                }
                if (webViewVisible) {
                    TeraBoxStageIndicator(
                        currentStage = currentStage,
                        completedStages = completedStages.toSet(),
                        loading = pageLoading
                    )
                    Text(pageHint, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(onClick = ::goBackOnePage) {
                            Icon(Icons.Default.ArrowBack, contentDescription = null)
                            Text(if (canGoBack) " Kembali" else " Tutup halaman")
                        }
                        Text(
                            when {
                                pageLoading -> "Membaca halaman tujuan…"
                                pageReady -> "Halaman terbaca"
                                else -> "Menunggu halaman"
                            },
                            color = TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                error?.let { Text(it, color = AccentRose, style = MaterialTheme.typography.bodySmall) }
            }
        }
        if (webViewVisible) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp))) {
                AndroidView(factory = { webContainer }, modifier = Modifier.fillMaxSize())
                if (pageLoading) {
                    TeraBoxWebViewSkeleton()
                } else if (!pageReady && error != null) {
                    Box(
                        modifier = Modifier.fillMaxSize().background(SlateElevated).padding(18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Halaman gagal dimuat. Periksa pesan kesalahan di atas, lalu tekan Muat ulang.", color = TextSecondary)
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(SlateElevated),
                contentAlignment = Alignment.Center
            ) {
                Text("Halaman WebView akan tampil setelah link TeraBox dibuka.", color = TextSecondary)
            }
        }
        DownloadProgressCard()
        Text(
            "Jika Cloudflare meminta CAPTCHA atau verifikasi manusia, selesaikan langsung di halaman WebView. IO Tools tidak melewati verifikasi tersebut.",
            color = AccentEmerald,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun TeraBoxStageIndicator(
    currentStage: Int,
    completedStages: Set<Int>,
    loading: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            teraBoxStages.forEachIndexed { index, stage ->
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        index == currentStage && index in completedStages &&
                                            completedStages.maxOrNull() == currentStage && !loading -> AccentEmerald
                                        index == currentStage -> AccentCyan
                                        index in completedStages -> AccentEmerald
                                        else -> TextSecondary.copy(alpha = 0.35f)
                                    }
                                )
                        )
                        if (index < teraBoxStages.lastIndex) {
                            Spacer(
                                Modifier
                                    .weight(1f)
                                    .padding(horizontal = 3.dp)
                                    .height(2.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (index in completedStages) AccentEmerald
                                        else TextSecondary.copy(alpha = 0.25f)
                                    )
                            )
                        }
                    }
                    Text(
                        stage.title,
                        color = if (index == currentStage) AccentCyan else TextPrimary,
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        when {
                            index == currentStage && loading -> "Membaca"
                            index == currentStage && index in completedStages &&
                                completedStages.maxOrNull() == currentStage -> "Selesai"
                            index == currentStage && index in completedStages -> "Dibuka lagi"
                            index == currentStage -> "Aktif"
                            index in completedStages -> "Selesai"
                            else -> "Menunggu"
                        },
                        color = TextSecondary,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
        Text(
            if (loading) "Mendeteksi halaman tujuan dan perpindahan internal…"
            else teraBoxStages.getOrNull(currentStage)?.detail ?: "Menunggu proses",
            color = TextSecondary,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun TeraBoxWebViewSkeleton() {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "terabox-skeleton")
    val shimmerOffset by transition.animateFloat(
        initialValue = -700f,
        targetValue = 1400f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.tween(
                durationMillis = 1_250,
                easing = androidx.compose.animation.core.LinearEasing
            ),
            repeatMode = androidx.compose.animation.core.RepeatMode.Restart
        ),
        label = "terabox-shimmer"
    )
    val shimmer = Brush.linearGradient(
        colors = listOf(
            SlateElevated.copy(alpha = 0.65f),
            Color(0xFF526579).copy(alpha = 0.55f),
            SlateElevated.copy(alpha = 0.65f)
        ),
        start = Offset(shimmerOffset, 0f),
        end = Offset(shimmerOffset + 420f, 420f)
    )
    Column(
        modifier = Modifier.fillMaxSize().background(SlateCanvas).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.fillMaxWidth(0.58f).height(22.dp).clip(RoundedCornerShape(7.dp)).background(shimmer))
        Box(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(10.dp)).background(shimmer))
        Box(Modifier.fillMaxWidth(0.88f).height(16.dp).clip(RoundedCornerShape(6.dp)).background(shimmer))
        Box(Modifier.fillMaxWidth(0.68f).height(16.dp).clip(RoundedCornerShape(6.dp)).background(shimmer))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(8.dp)).background(shimmer))
            Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(8.dp)).background(shimmer))
        }
    }
}
