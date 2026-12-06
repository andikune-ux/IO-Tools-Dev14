package dev.andikune.iottools.tools.terabox

import android.content.ClipboardManager
import android.content.Context
import android.webkit.DownloadListener
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.URLUtil
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun TeraBoxDownloaderScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val webView = remember(context) { WebView(context) }
    var link by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var pageTitle by remember { mutableStateOf("Tempel tautan berbagi TeraBox untuk membuka halaman") }
    var error by remember { mutableStateOf<String?>(null) }

    fun pasteLink() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val pasted = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString().orEmpty()
        if (pasted.isBlank()) Toast.makeText(context, "Clipboard kosong.", Toast.LENGTH_SHORT).show()
        else { link = pasted.trim(); error = null }
    }

    fun openLink() {
        if (!TeraBoxResolver.isSupportedUrl(link)) {
            error = "Masukkan tautan berbagi TeraBox publik yang valid."
            return
        }
        error = null
        loading = true
        pageTitle = "Memuat halaman TeraBox…"
        saveToolLinkHistory(context, "terabox", link, "Halaman dibuka di WebView")
        webView.loadUrl(TeraBoxResolver.buildResolverUrl(link.trim()))
    }

    DisposableEffect(webView) {
        TeraBoxResolver.configure(webView)
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                loading = true
                pageTitle = "Memuat halaman…"
            }
            override fun onPageFinished(view: WebView?, url: String?) {
                loading = false
                pageTitle = view?.title?.takeIf { it.isNotBlank() } ?: "Halaman TeraBox"
            }
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                // Keep redirects and navigation inside the embedded browser; never launch an external browser.
                return !uri.scheme.equals("https", true)
            }
        }
        webView.setDownloadListener(DownloadListener { url, userAgent, disposition, mimeType, _ ->
            if (!TeraBoxResolver.isSafeDirectUrl(url)) {
                error = "Tautan unduhan tidak lolos validasi keamanan. File tidak diunduh."
                return@DownloadListener
            }
            val name = URLUtil.guessFileName(url, disposition, mimeType)
                .ifBlank { "terabox_file" }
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
                    "Referer" to (webView.url ?: "https://www.terabox.com/"),
                    "User-Agent" to (userAgent?.takeIf { it.isNotBlank() } ?: webView.settings.userAgentString)
                )
            )
            error = null
        })
        onDispose {
            webView.stopLoading()
            webView.setDownloadListener(null)
            webView.destroy()
        }
    }

    BackHandler(enabled = webView.canGoBack()) { webView.goBack() }

    Column(
        modifier = Modifier.fillMaxSize().background(SlateCanvas).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("TERABOX DOWNLOADER", color = TextPrimary, style = MaterialTheme.typography.titleLarge)
        Text("Buka halaman resolver di WebView. Alamat situs tidak ditampilkan pada antarmuka NSiO; situs tetap menerima URL dan navigasi aslinya.", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
        Card(colors = CardDefaults.cardColors(containerColor = SlateElevated), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CyberTextField(
                    value = link, onValueChange = { link = it; error = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = "Link berbagi TeraBox", placeholder = "https://www.terabox.com/s/...",
                    historyScope = "terabox", historyTitle = "TeraBox"
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = ::pasteLink, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.ContentPaste, contentDescription = null); Text(" Tempel")
                    }
                    Button(onClick = ::openLink, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = AccentCyan, contentColor = Color.Black)) {
                        if (loading) CircularProgressIndicator(Modifier.height(16.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Refresh, contentDescription = null)
                        Text(if (loading) " Memuat" else " Buka WebView")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { if (webView.canGoBack()) webView.goBack() }, enabled = webView.canGoBack()) {
                        Icon(Icons.Default.ArrowBack, contentDescription = null); Text(" Kembali")
                    }
                    Text(pageTitle, color = TextSecondary, style = MaterialTheme.typography.bodySmall)
                }
                error?.let { Text(it, color = AccentRose, style = MaterialTheme.typography.bodySmall) }
            }
        }
        AndroidView(
            factory = { webView },
            modifier = Modifier.weight(1f).fillMaxWidth()
        )
        DownloadProgressCard()
        Text("Jika Cloudflare meminta CAPTCHA atau verifikasi manusia, selesaikan langsung di halaman WebView. NSiO tidak melewati verifikasi tersebut.", color = AccentEmerald, style = MaterialTheme.typography.bodySmall)
    }
}
