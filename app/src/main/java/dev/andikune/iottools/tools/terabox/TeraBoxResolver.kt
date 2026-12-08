package dev.andikune.iottools.tools.terabox

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import dev.andikune.iottools.tools.common.AppDownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale
import kotlin.coroutines.resume

data class TeraBoxFile(val name: String, val directUrl: String, val sizeBytes: Long?, val thumbnailUrl: String?, val extension: String, val localFile: java.io.File? = null) {
    val mimeType: String get() = when (extension.lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"; "png" -> "image/png"; "webp" -> "image/webp"; "gif" -> "image/gif"
        "mp3" -> "audio/mpeg"; "m4a", "aac" -> "audio/mp4"; "ogg", "opus" -> "audio/ogg"; "wav" -> "audio/wav"
        "mp4", "m4v" -> "video/mp4"; "mov" -> "video/quicktime"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"
        "pdf" -> "application/pdf"; "zip" -> "application/zip"; "apk" -> "application/vnd.android.package-archive"
        "txt" -> "text/plain"; else -> "application/octet-stream"
    }
}

object TeraBoxResolver {
    private const val RESOLVER_HOST = "teradownloader.com"
    private const val FAST_DOWNLOAD_HOST = "fastdl.teradownloader.com"
    private const val TERAFILE_WORKER_HOST = "play.terafile.workers.dev"
    private const val TIMEOUT_MS = 180_000L
    private val shareHosts = setOf("terabox.com","terabox.app","1024terabox.com","teraboxapp.com","teraboxlink.com","terasharelink.com","teraboxshare.com","1024tera.com","4funbox.com","mirrobox.com","nephobox.com","momerybox.com","tibibox.com","freeterabox.com","terafileshare.com")
    private val directHosts = setOf(
        "terabox.com", "dubox.com", "1024tera.com", "teraboxlink.com",
        "teraboxcdn.com", "teraboxapp.com", "terabox.app"
    )
    private val flowHostSuffixes = listOf(
        "teradownloader.com", "terafile.workers.dev", "challenges.cloudflare.com",
        "terabox.com", "terabox.app", "teraboxapp.com", "1024terabox.com",
        "1024tera.com", "4funbox.com", "freeterabox.com", "mirrobox.com",
        "nephobox.com", "momerybox.com", "tibibox.com", "teraboxlink.com",
        "terasharelink.com", "teraboxshare.com", "terafileshare.com", "dubox.com"
    )
    private val adHostSuffixes = listOf(
        "play.google.com", "market.android.com", "apps.apple.com", "itunes.apple.com",
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "adservice.google.com", "google-analytics.com", "googletagmanager.com",
        "googletagservices.com", "app-measurement.com", "app.adjust.com", "adjust.com",
        "appsflyer.com", "taboola.com", "outbrain.com", "popads.net",
        "propellerads.com", "onclickads.net", "adsterra.com", "profitableratecpm.com",
        "criteo.com", "criteo.net", "zedo.com", "revcontent.com", "mgid.com",
        "adnxs.com", "rubiconproject.com", "pubmatic.com", "openx.net"
    )

    fun isAllowedFlowHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.ROOT).removePrefix("www.")
        if (host.isBlank()) return false
        return flowHostSuffixes.any { host == it || host.endsWith(".$it") }
    }

    fun isBlockedAdHost(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase(Locale.ROOT).removePrefix("www.")
        if (host.isBlank()) return false
        return adHostSuffixes.any { host == it || host.endsWith(".$it") }
    }

    fun isBlockedAdUrl(raw: String): Boolean {
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        if (scheme == "intent" || scheme == "market" || scheme == "app") return true
        if (scheme != "http" && scheme != "https") return false
        return isBlockedAdHost(uri.host.orEmpty())
    }

    fun looksLikeHumanVerification(text: String): Boolean {
        if (text.isBlank()) return false
        val haystack = text.lowercase(Locale.ROOT)
        return listOf(
            "just a moment", "checking your browser", "verify you are human",
            "performing security verification", "enable javascript and cookies to continue",
            "attention required", "cf-challenge", "challenge-form", "turnstile"
        ).any { haystack.contains(it) }
    }
    private val fileExtensions = setOf(
        "mp4","m4v","mov","webm","mkv","flv","avi","mp3","m4a","aac","ogg","opus","wav",
        "jpg","jpeg","png","webp","gif","pdf","zip","rar","7z","apk","txt"
    )

    private const val SNAPSHOT = """
      (function() {
        const text = document.body ? document.body.innerText : '';
        const links = Array.from(document.querySelectorAll('a[href]')).slice(0,60).map(a => ({
          href:a.href || '', text:(a.innerText || a.textContent || '').trim().slice(0,180),
          download:a.getAttribute('download') || '',
          dataUrl:a.getAttribute('data-url') || a.getAttribute('data-link') || a.getAttribute('data-href') || ''
        }));
        const nodes = Array.from(document.querySelectorAll('[data-url],[data-link],[data-href]')).slice(0,50).map(e => ({
          href:e.getAttribute('href') || '', text:(e.innerText || e.textContent || '').trim().slice(0,180),
          download:e.getAttribute('download') || '',
          dataUrl:e.getAttribute('data-url') || e.getAttribute('data-link') || e.getAttribute('data-href') || ''
        }));
        const resources = performance.getEntriesByType('resource').slice(-60).map(e => e.name || '');
        const html = document.documentElement ? document.documentElement.outerHTML.slice(0,64000) : '';
        const location = window.location ? window.location.href : '';
        const allText = (document.title || '') + ' ' + text;
        const challenge = !!(document.querySelector('#cf-challenge-running,#challenge-form,.cf-browser-verification') ||
          document.querySelector('iframe[src*="challenges.cloudflare.com"]') ||
          /just a moment|checking your browser|verify you are human|attention required|performing security verification|enable javascript and cookies to continue/i.test(allText));
        const denied = /access denied|error 1020|403 forbidden|request blocked/i.test(allText);
        return JSON.stringify({title:document.title || '',text:text.slice(0,8000),html:html,links:links,nodes:nodes,resources:resources,location:location,challenge:challenge,denied:denied});
      })()
    """
    private const val CLICK_BUTTON = """
      (function() {
        const text = document.body ? document.body.innerText : '';
        const all = Array.from(document.querySelectorAll('button,a,[role="button"],input[type="button"],input[type="submit"]'));
        const label = e => ((e.innerText || e.textContent || e.value || '') + ' ' + (e.getAttribute('aria-label') || '')).trim();
        let target = null;
        if (/finished downloading/i.test(text)) {
          if (window.__nsioFinalDownloadClicked) return 'final-already-clicked';
          target = all.find(e => /^download now$/i.test(label(e)));
          if (target) window.__nsioFinalDownloadClicked = true;
        } else if (/ready to download/i.test(text)) {
          if (window.__nsioStartClicked) return 'start-already-clicked';
          target = all.find(e => /^start download$/i.test(label(e)));
          if (target) window.__nsioStartClicked = true;
        } else if (/download your terabox video/i.test(text)) {
          if (window.__nsioWorkingClicked) return 'working-already-clicked';
          target = all.find(e => label(e).toLowerCase().includes('download now (working)'));
          if (target) window.__nsioWorkingClicked = true;
        }
        if (target) {
          if (/finished downloading/i.test(text) && !window.__nsioBlobHook) {
            const originalCreate = URL.createObjectURL.bind(URL);
            window.__nsioBlobQueue = [];
            URL.createObjectURL = function(blob) {
              if (blob instanceof Blob && blob.size > 0) {
                window.__nsioBlobQueue.push({blob:blob, name:(target.getAttribute('download') || '')});
              }
              return originalCreate(blob);
            };
            window.__nsioBlobHook = true;
          }
          target.click();
          return 'clicked:' + label(target);
        }
        return 'not-ready';
      })()
    """

    private const val CAPTURE_BLOB = """
      (function() {
        if (window.__nsioBlobCaptureStarted) return 'waiting';
        if (!window.__nsioBlobQueue) window.__nsioBlobQueue = [];
        let item = window.__nsioBlobQueue.find(x => x && x.blob instanceof Blob && x.blob.size > 0);
        if (!item) {
          const anchor = Array.from(document.querySelectorAll('a[href^="blob:"]')).find(a => a.href);
          if (anchor) item = {blobUrl:anchor.href, name:anchor.getAttribute('download') || ''};
        }
        if (!item || !window.NSIOBlobBridge) return 'waiting';
        window.__nsioBlobCaptureStarted = true;
        (async function() {
          try {
            const blob = item.blob || await fetch(item.blobUrl).then(response => {
              if (!response.ok) throw new Error('Blob unduhan tidak dapat dibaca.');
              return response.blob();
            });
            const pageFile = (document.body ? document.body.innerText : '').match(/[A-Za-z0-9 _.-]+\.(?:mp4|mkv|webm|mov|mp3|m4a|jpg|png|pdf|zip)/i);
            const queryName = new URL(window.location.href).searchParams.get('filename');
            const name = item.name || queryName || pageFile?.[0] || 'terabox_file';
            if (!window.NSIOBlobBridge.begin(name, blob.type || 'application/octet-stream', String(blob.size))) {
              throw new Error('Penyimpanan sementara gagal dimulai.');
            }
            const reader = blob.stream().getReader();
            while (true) {
              const part = await reader.read();
              if (part.done) break;
              const bytes = part.value;
              let binary = '';
              for (let offset = 0; offset < bytes.length; offset += 0x8000) {
                binary += String.fromCharCode.apply(null, bytes.subarray(offset, Math.min(offset + 0x8000, bytes.length)));
              }
              if (!window.NSIOBlobBridge.append(btoa(binary))) throw new Error('Transfer potongan Blob gagal.');
            }
            if (!window.NSIOBlobBridge.finish()) throw new Error('File Blob gagal diselesaikan.');
            window.__nsioBlobCaptureDone = true;
          } catch (error) {
            const message = String(error && error.message || error);
            window.__nsioBlobCaptureError = message;
            if (window.NSIOBlobBridge) window.NSIOBlobBridge.fail(message);
          }
        })();
        return 'started';
      })()
    """

    fun configure(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            javaScriptCanOpenWindowsAutomatically = true; setSupportMultipleWindows(true)
            allowFileAccess = false; allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // FastDL/TeraDownloader pages rely on the viewport meta tag. Without
            // these flags WebView falls back to a fixed layout width, so the page
            // renders wider than the screen and the download button gets clipped.
            useWideViewPort = true
            loadWithOverviewMode = true
            layoutAlgorithm = android.webkit.WebSettings.LayoutAlgorithm.NORMAL
            textZoom = 100
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
        webView.isFocusable = false
        webView.isFocusableInTouchMode = false
    }

    fun isSupportedUrl(raw: String): Boolean {
        val uri = parseUri(raw) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return false
        return shareHosts.any { host == it || host.endsWith(".$it") } && extractSurl(raw) != null
    }

    fun extractSurl(raw: String): String? {
        val uri = parseUri(raw) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
        if (shareHosts.none { host == it || host.endsWith(".$it") }) return null
        val query = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { p ->
            if (p.substringBefore('=').equals("surl", true)) runCatching { URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") }.getOrNull() else null
        }
        val value = query?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{3,128}$")) }
            ?: Regex("/s/([A-Za-z0-9_-]{3,128})").find(uri.path.orEmpty())?.groupValues?.get(1)?.let { if (it.startsWith("1") && it.length > 3) it.drop(1) else it }
        return value?.takeIf { it.matches(Regex("^[A-Za-z0-9_-]{3,128}$")) }
    }

    fun buildResolverUrl(raw: String) = "https://" + RESOLVER_HOST + "/download?l=" + URLEncoder.encode(raw.trim(), "UTF-8")

    suspend fun resolve(webView: WebView, raw: String, context: Context): Result<List<TeraBoxFile>> = withContext(Dispatchers.Main.immediate) {
        try {
            require(isSupportedUrl(raw)) { "Link berbagi TeraBox tidak valid atau domain belum didukung." }
            configure(webView)
            val blobBridge = TeraBoxBlobBridge(context.applicationContext)
            webView.addJavascriptInterface(blobBridge, "NSIOBlobBridge")
            var loaded = false
            var pageError: String? = null
            var captured: TeraBoxFile? = null
            var lastCandidateError: String? = null
            val attemptedCandidates = mutableSetOf<String>()
            suspend fun verifyCandidate(candidate: TeraBoxFile): Boolean {
                if (!attemptedCandidates.add(candidate.directUrl)) return false
                val result = AppDownloadManager.validateDirectFile(
                    directUrl = candidate.directUrl,
                    mimeType = candidate.mimeType,
                    customHeaders = mapOf("Referer" to "https://fastdl.teradownloader.com/", "User-Agent" to webView.settings.userAgentString)
                )
                if (result.isSuccess) return true
                lastCandidateError = result.exceptionOrNull()?.message
                return false
            }
            webView.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) { loaded = false }
                override fun onPageFinished(view: WebView?, url: String?) { loaded = true }
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val target = request?.url?.toString().orEmpty()
                    if (target.startsWith("blob:", true)) return true
                    if (isSafeDirectUrl(target)) { captured = fileFromUrl(target, null, null, null); return true }
                    val host = request?.url?.host?.lowercase(Locale.ROOT).orEmpty()
                    return !(host == RESOLVER_HOST || host.endsWith(".$RESOLVER_HOST") || host == FAST_DOWNLOAD_HOST || host == "challenges.cloudflare.com" || host.endsWith(".cloudflare.com"))
                }
                override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                    if (request?.isForMainFrame == true) pageError = "Halaman TeraDownloader gagal dibuka: " + (error?.description ?: "kesalahan jaringan") + "."
                }
                override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, response: android.webkit.WebResourceResponse?) {
                    if (request?.isForMainFrame == true && response?.statusCode == 403) pageError = "TeraDownloader atau Cloudflare menolak akses (HTTP 403)."
                }
            }
            webView.setDownloadListener(DownloadListener { url, _, disposition, mime, length ->
                when {
                    url.startsWith("blob:", true) || url.startsWith("data:", true) -> Unit
                    isSafeDirectUrl(url) -> captured = fileFromUrl(url, disposition, mime, length)
                    else -> pageError = "URL unduhan berada di luar domain TeraBox yang diizinkan."
                }
            })
            webView.loadUrl(buildResolverUrl(raw))
            try {
                val files = withTimeout(TIMEOUT_MS) {
                    var challengeSince: Long? = null
                    var lastSnapshotAt = 0L
                    while (true) {
                        captured?.let { candidate ->
                            captured = null
                            if (verifyCandidate(candidate)) return@withTimeout listOf(candidate)
                        }
                        pageError?.let { error(it) }
                        if (loaded) {
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastSnapshotAt >= 2_500L) {
                                lastSnapshotAt = now
                                val state = decodeJson(evaluate(webView, SNAPSHOT))
                                if (state != null) {
                                    if (state.optBoolean("denied")) error("Cloudflare/TeraDownloader menolak permintaan. Coba lagi nanti.")
                                    if (state.optBoolean("challenge")) {
                                        if (challengeSince == null) challengeSince = now
                                        if (now - challengeSince!! >= 20_000L) {
                                            error("Cloudflare terus meminta verifikasi interaktif. Mode WebView tersembunyi tidak dapat menyelesaikannya.")
                                        }
                                    } else {
                                        challengeSince = null
                                        val candidates = parseResolverSnapshot(state)
                                        for (candidate in candidates.take(8)) {
                                            if (verifyCandidate(candidate)) return@withTimeout listOf(candidate)
                                        }
                                        evaluate(webView, CLICK_BUTTON)
                                        evaluate(webView, CAPTURE_BLOB)
                                        blobBridge.completedFile?.let { file ->
                                            val safeName = blobBridge.fileName.replace(Regex("[^A-Za-z0-9._ -]"), "_").trim().ifBlank { "terabox_file" }
                                            val extension = safeName.substringAfterLast('.', "").lowercase(Locale.ROOT)
                                                .takeIf { it.matches(Regex("[a-z0-9]{1,8}")) }
                                                ?: when (blobBridge.mimeType.lowercase(Locale.ROOT)) {
                                                    "video/mp4" -> "mp4"
                                                    "video/webm" -> "webm"
                                                    "audio/mpeg" -> "mp3"
                                                    "image/jpeg" -> "jpg"
                                                    "image/png" -> "png"
                                                    else -> "bin"
                                                }
                                            return@withTimeout listOf(TeraBoxFile(
                                                name = if (safeName.contains('.')) safeName else "$safeName.$extension",
                                                directUrl = "",
                                                sizeBytes = file.length(),
                                                thumbnailUrl = null,
                                                extension = extension,
                                                localFile = file
                                            ))
                                        }
                                    }
                                }
                            }
                        }
                        delay(1_000)
                    }
                    @Suppress("UNREACHABLE_CODE")
                    emptyList<TeraBoxFile>()
                }
                webView.removeJavascriptInterface("NSIOBlobBridge")
                blobBridge.close()
                Result.success(files)
            } catch (_: TimeoutCancellationException) {
                webView.removeJavascriptInterface("NSIOBlobBridge")
                blobBridge.close()
                Result.failure(IllegalStateException(blobBridge.failure ?: lastCandidateError ?: "TeraDownloader tidak menghasilkan file akhir dalam 180 detik. Pastikan proses Fast Download selesai dan tombol unduhan akhir menghasilkan file yang didukung."))
            } catch (failure: Throwable) {
                webView.removeJavascriptInterface("NSIOBlobBridge")
                blobBridge.close()
                throw failure
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Result.failure(failure)
        }
    }

    private suspend fun evaluate(webView: WebView, script: String): String = suspendCancellableCoroutine { c ->
        webView.evaluateJavascript(script) { value -> if (c.isActive) c.resume(value ?: "null") }
    }

    private fun decodeJson(value: String): JSONObject? {
        val decoded = runCatching { JSONArray("[$value]").optString(0) }.getOrNull() ?: return null
        return runCatching { JSONObject(decoded) }.getOrNull()
    }

    fun parseResolverSnapshot(json: String): List<TeraBoxFile> {
        val obj = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        return parseResolverSnapshot(obj)
    }

    private fun parseResolverSnapshot(obj: JSONObject): List<TeraBoxFile> {
        val result = linkedMapOf<String, TeraBoxFile>()
        val links = obj.optJSONArray("links") ?: JSONArray()
        val nodes = obj.optJSONArray("nodes") ?: JSONArray()
        val resources = obj.optJSONArray("resources") ?: JSONArray()
        val text = obj.optString("text")
        val html = obj.optString("html")
        val location = obj.optString("location")
        val fastName = fastDownloadFileName(location)
        val fallbackName = Regex("(?im)(?:file\\s*name|filename|nama\\s*file)\\s*[:：]\\s*([^\\r\\n]{1,180})").find(text)?.groupValues?.getOrNull(1)?.trim()
        fun add(raw: String?, label: String?, suggested: String? = null) {
            val url = raw?.trim()?.substringBefore(" ")?.trimEnd(')',']','}',',',';','.') ?: return
            if (!isSafeDirectUrl(url) || result.containsKey(url)) return
            val name = sequenceOf(suggested, label, fallbackName).mapNotNull { it?.trim()?.takeIf { s -> s.isNotBlank() && s.length <= 180 && !s.equals("download",true) && !s.equals("unduh",true) } }.firstOrNull() ?: fileNameFromUrl(url)
            result[url] = fileFromUrl(url, null, null, null, name)
        }
        // The fastdl .vdo target is an encrypted intermediate input, never a final media file.
        // Only a verified direct media URL or the final browser Blob may become a result.
        for (i in 0 until links.length()) {
            val x = links.optJSONObject(i) ?: continue
            add(x.optString("href"), x.optString("text"), x.optString("download"))
            add(x.optString("dataUrl"), x.optString("text"), x.optString("download"))
        }
        for (i in 0 until nodes.length()) {
            val x = nodes.optJSONObject(i) ?: continue
            add(x.optString("href"), x.optString("text"), x.optString("download"))
            add(x.optString("dataUrl"), x.optString("text"), x.optString("download"))
        }
        for (i in 0 until resources.length()) add(resources.optString(i), null)
        Regex("""https://[^\s"'<>\\]+""").findAll(html + "\n" + text).take(200).forEach { add(it.value, null) }
        return result.values.toList()
    }

    fun isCloudflareChallenge(json: String) = runCatching { JSONObject(json).optBoolean("challenge") }.getOrDefault(false)

    fun isSafeDirectUrl(raw: String): Boolean {
        val uri = parseUri(raw) ?: return false
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        if (!uri.scheme.equals("https", true) || uri.userInfo != null || (uri.port != -1 && uri.port != 443)) return false
        val isTerafileWorker = host == TERAFILE_WORKER_HOST
        if (!isTerafileWorker && directHosts.none { host == it || host.endsWith(".$it") }) return false
        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
        val segments = path.split('/').filter { it.isNotBlank() }
        if (segments.any { it in setOf("s", "share", "api", "rest", "wap", "web", "folder") }) return false
        val extension = path.substringAfterLast('.', "").takeIf { it.isNotBlank() }
        val hasFileExtension = extension in fileExtensions
        val hasDownloadRoute = segments.any { it in setOf("file", "download", "dlink", "stream", "downloadfile") }
        val queryKeys = uri.rawQuery.orEmpty().split('&').map { it.substringBefore('=').lowercase(Locale.ROOT) }.toSet()
        val hasDownloadParameter = queryKeys.any { it in setOf("dlink", "download", "filename", "file_name") }
        // TeraDownloader .vdo URLs are encrypted intermediate inputs, not downloadable media.
        return hasFileExtension || hasDownloadRoute || hasDownloadParameter
    }

    private fun extractFastDownloadTarget(raw: String): String? {
        val uri = parseUri(raw) ?: return null
        if (!uri.host.equals(FAST_DOWNLOAD_HOST, true) || !uri.scheme.equals("https", true)) return null
        val encoded = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { part ->
            if (part.substringBefore('=').equals("data", true)) part.substringAfter('=', "").takeIf { it.isNotBlank() } else null
        } ?: return null
        // Fast Download's query may carry standard or URL-safe Base64, sometimes
        // with '+' already converted to spaces by an intermediate URL parser.
        val normalized = encoded.replace(" ", "+")
        val decoded = sequenceOf(Base64.getDecoder(), Base64.getUrlDecoder())
            .mapNotNull { decoder -> runCatching { String(decoder.decode(normalized), Charsets.UTF_8).trim() }.getOrNull() }
            .firstOrNull { candidate ->
                isSafeDirectUrl(candidate) &&
                    runCatching { URI(candidate).host.equals(TERAFILE_WORKER_HOST, true) }.getOrDefault(false)
            } ?: return null
        return decoded
    }

    private fun fastDownloadFileName(raw: String): String? {
        val uri = parseUri(raw) ?: return null
        if (!uri.host.equals(FAST_DOWNLOAD_HOST, true)) return null
        val encoded = uri.rawQuery.orEmpty().split('&').firstNotNullOfOrNull { part ->
            if (part.substringBefore('=').equals("filename", true)) part.substringAfter('=', "").takeIf { it.isNotBlank() } else null
        } ?: return null
        val decoded = runCatching { var value = encoded; repeat(2) { value = URLDecoder.decode(value, "UTF-8") }; value }.getOrNull()?.trim() ?: return null
        return decoded.takeIf { it.isNotBlank() && it.length <= 180 && !it.contains('/') && it.substringAfterLast('.', "").lowercase(Locale.ROOT) in fileExtensions }
    }

    private fun fileFromUrl(url: String, disposition: String?, mime: String?, length: Long?, preferred: String? = null): TeraBoxFile {
        val name = preferred?.takeIf { it.isNotBlank() }
            ?: android.webkit.URLUtil.guessFileName(url, disposition, mime).takeIf { it.isNotBlank() && it != "downloadfile" }
            ?: fileNameFromUrl(url)
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it in fileExtensions }
            ?: when (mime?.substringBefore(';')?.lowercase(Locale.ROOT)) {
                "video/mp4" -> "mp4"; "video/webm" -> "webm"; "video/quicktime" -> "mov"
                "video/x-matroska" -> "mkv"; "audio/mpeg" -> "mp3"; "audio/mp4" -> "m4a"
                "image/jpeg" -> "jpg"; "image/png" -> "png"; "image/webp" -> "webp"
                "image/gif" -> "gif"; "application/pdf" -> "pdf"; "application/zip" -> "zip"
                else -> "bin"
            }
        val finalName = if (name.substringAfterLast('.', "").isBlank()) name + "." + ext else name
        return TeraBoxFile(finalName, url, length?.takeIf { it > 0L }, null, ext)
    }

    private fun fileNameFromUrl(url: String): String {
        val segment = runCatching { Uri.parse(url).lastPathSegment }.getOrNull()?.let { runCatching { URLDecoder.decode(it,"UTF-8") }.getOrDefault(it) }?.takeIf { it.isNotBlank() && it.length <= 160 }
        return segment ?: "terabox_file.mp4"
    }

    fun formatSize(bytes: Long?): String {
        if (bytes == null || bytes <= 0L) return "Ukuran tidak diketahui"
        val mb = bytes / 1024.0 / 1024.0
        return if (mb >= 1024) String.format(Locale.ROOT,"%.2f GB",mb/1024) else if (mb >= 1) String.format(Locale.ROOT,"%.1f MB",mb) else String.format(Locale.ROOT,"%.0f KB",bytes/1024.0)
    }

    private fun parseUri(raw: String): URI? {
        val clean = raw.trim()
        if (clean.isBlank() || clean.length > 4096 || clean.any(Char::isISOControl)) return null
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http","https") || uri.userInfo != null || (uri.port != -1 && uri.port !in 1..65535)) return null
        return uri
    }
}
