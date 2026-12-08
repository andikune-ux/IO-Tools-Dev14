package dev.andikune.iottools.tools.terabox

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import android.webkit.ConsoleMessage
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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentPaste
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class TeraBoxStage(val title: String, val detail: String)

private enum class TeraBoxContentView { Panel, Webview }


private const val TERABOX_NETWORK_DIAGNOSTICS_HOOK = """
(function() {
  if (window.__nsioNetworkHookInstalled) return;
  window.__nsioNetworkHookInstalled = true;
  function url(raw) {
    try { const u = new URL(String(raw), location.href); return u.origin + u.pathname; }
    catch (_) { return String(raw || '').split(/[?#]/)[0].slice(0,220); }
  }
  function watch(raw) {
    try {
      const h = new URL(String(raw), location.href).hostname.toLowerCase();
      return h === 'teradownloader.com' || h.endsWith('.teradownloader.com') || h === 'terafile.workers.dev' || h.endsWith('.terafile.workers.dev');
    } catch (_) { return false; }
  }
  function report(kind, method, raw, status, detail) {
    try {
      const safe = String(detail || '').replace(/(Bearer\s+)[A-Za-z0-9._~-]+/gi, '$1[redacted]').replace(/([\w-]*(?:token|key|password|cookie)[\w-]*\s*[:=]\s*)[^,;\s]+/gi, '$1[redacted]').slice(0,420);
      if (window.NSIOBlobBridge && window.NSIOBlobBridge.recordNetworkDiagnostic)
        window.NSIOBlobBridge.recordNetworkDiagnostic(kind, method, url(raw), String(status), safe);
    } catch (_) {}
  }
  function errorText(body) {
    const t = String(body || '').slice(0,1800);
    return /(error|failed|failure|denied|invalid|expired|blocked|captcha|not found|unauthorized|forbidden|exception|success\s*[:=]\s*false)/i.test(t) ? t.replace(/\s+/g,' ').slice(0,420) : '';
  }
  if (window.fetch) {
    const original = window.fetch;
    window.fetch = function(input, init) {
      const raw = typeof input === 'string' ? input : (input && input.url) || '';
      const method = (init && init.method) || (input && input.method) || 'GET';
      const relevant = watch(raw);
      let request;
      try { request = original.apply(this, arguments); }
      catch (e) { if (relevant) report('fetch-throw',method,raw,'network',e && e.message); throw e; }
      if (!relevant) return request;
      return request.then(response => {
        if (!response.ok) report('fetch-http',method,raw,response.status,response.statusText);
        try {
          const type = String((response.headers && response.headers.get('content-type')) || '').toLowerCase();
          const length = Number((response.headers && response.headers.get('content-length')) || 0);
          // Never clone media segments, wasm binaries, or large bodies: a second
          // copy of the video would double memory use and can crash the WebView.
          const skipBody = /^(video|audio)\//.test(type) || type.indexOf('octet-stream') >= 0 ||
            type.indexOf('mp2t') >= 0 || type.indexOf('wasm') >= 0 ||
            (length > 0 && length > 1500000);
          if (!skipBody) response.clone().text().then(body => { const e=errorText(body); if(e) report('fetch-body',method,raw,response.status,e); }).catch(()=>{});
        } catch (_) {}
        return response;
      }, e => { report('fetch-network',method,raw,'network',e && e.message); throw e; });
    };
  }
  if (window.XMLHttpRequest) {
    const p=XMLHttpRequest.prototype, open=p.open, send=p.send;
    p.open=function(method,raw){ this.__nsioMethod=method||'GET'; this.__nsioUrl=String(raw||''); this.__nsioWatch=watch(this.__nsioUrl); return open.apply(this,arguments); };
    p.send=function(){
      if(this.__nsioWatch && !this.__nsioObserved){
        this.__nsioObserved=true;
        this.addEventListener('loadend',function(){
          try {
            const status=this.status||0;
            const type=String(this.getResponseHeader('content-type')||'').toLowerCase();
            const skipBody = this.responseType && this.responseType !== 'text' ||
              /^(video|audio)\//.test(type) || type.indexOf('octet-stream') >= 0 || type.indexOf('mp2t') >= 0;
            if(status>=400){
              let body=this.statusText||'';
              try { if(!skipBody && typeof this.responseText==='string') body+=' '+this.responseText.slice(0,1600); } catch(_){}
              report('xhr-http',this.__nsioMethod,this.__nsioUrl,status,errorText(body)||body);
            } else {
              let body=''; try { if(!skipBody && typeof this.responseText==='string') body=this.responseText; } catch(_){}
              const e=errorText(body); if(e) report('xhr-body',this.__nsioMethod,this.__nsioUrl,status,e);
            }
            if(status===0) report('xhr-network',this.__nsioMethod,this.__nsioUrl,'network','Permintaan berakhir tanpa respons HTTP.');
          } catch(_){}
        });
      }
      try { return send.apply(this,arguments); }
      catch(e){ if(this.__nsioWatch) report('xhr-send',this.__nsioMethod,this.__nsioUrl,'network',e&&e.message); throw e; }
    };
  }
})();
""";

private const val TERABOX_FFMPEG_COMPAT_HOOK = """
(function() {
  if (window.__nsioFfmpegCompat && window.__nsioFfmpegCompat.installed) return 'already-installed';
  const state = {
    installed: true,
    patched: false,
    sharedArrayBuffer: typeof SharedArrayBuffer !== 'undefined',
    crossOriginIsolated: !!window.crossOriginIsolated
  };
  window.__nsioFfmpegCompat = state;
  // Multithreaded ffmpeg.wasm (core-mt) needs SharedArrayBuffer, which Android
  // WebView does not expose. Swap the CDN URLs to the single-thread core so the
  // site's own worker can still merge the HLS segments.
  if (state.sharedArrayBuffer) return 'native-multithread';
  if (!window.fetch) return 'no-fetch';
  const originalFetch = window.fetch;
  function isCoreWorker(raw) {
    return String(raw).indexOf('ffmpeg-core.worker.js') >= 0;
  }
  function isCoreMt(raw) {
    return String(raw).indexOf('@ffmpeg/core-mt@') >= 0;
  }
  window.fetch = function(input, init) {
    let raw = '';
    if (typeof input === 'string') raw = input;
    else if (input && typeof input.url === 'string') raw = input.url;
    if (raw && isCoreWorker(raw)) {
      state.patched = true;
      return Promise.resolve(new Response(
        '/* IO Tools: single-thread ffmpeg core does not use this worker. */\nself.onmessage = function () {};',
        { status: 200, headers: { 'Content-Type': 'text/javascript' } }
      ));
    }
    if (raw && isCoreMt(raw)) {
      state.patched = true;
      const mapped = String(raw).split('@ffmpeg/core-mt@').join('@ffmpeg/core@');
      if (typeof input === 'string') return originalFetch.call(this, mapped, init);
      try { return originalFetch.call(this, new Request(mapped, input), init); }
      catch (_) { return originalFetch.call(this, mapped, init); }
    }
    return originalFetch.apply(this, arguments);
  };
  return 'patched-single-thread';
})();
""";

private const val TERABOX_BLOB_CAPTURE_HOOK = """
(function() {
  if (window.__nsioBlobHookInstalled) return 'already-installed';
  window.__nsioBlobHookInstalled = true;
  window.__nsioBlobCaptureStarted = false;
  async function captureBlob(blob, blobUrl) {
    if (window.__nsioBlobCaptureStarted || !blob || !(blob instanceof Blob) || blob.size <= 0) return;
    window.__nsioBlobCaptureStarted = true;
    try {
      const anchor = Array.from(document.querySelectorAll('a[href^="blob:"]')).find(a => !blobUrl || a.href === blobUrl);
      const queryName = new URL(window.location.href).searchParams.get('filename');
      const visibleName = (document.body ? document.body.innerText : '').match(/[A-Za-z0-9 _.-]+\.(?:mp4|mkv|webm|mov|mp3|m4a|jpg|jpeg|png|webp|gif|pdf)/i);
      const name = (anchor && anchor.getAttribute('download')) || queryName || (visibleName && visibleName[0]) || document.title || 'terabox_file';
      if (!window.NSIOBlobBridge || !window.NSIOBlobBridge.begin(name, blob.type || 'application/octet-stream', String(blob.size))) throw new Error('Jembatan penyimpanan Blob gagal dimulai.');
      const reader = blob.stream().getReader();
      while (true) {
        const part = await reader.read();
        if (part.done) break;
        const bytes = part.value;
        for (let offset = 0; offset < bytes.length; offset += 48 * 1024) {
          const slice = bytes.subarray(offset, Math.min(offset + 48 * 1024, bytes.length));
          let binary = '';
          for (let i = 0; i < slice.length; i += 0x8000) binary += String.fromCharCode.apply(null, slice.subarray(i, Math.min(i + 0x8000, slice.length)));
          if (!window.NSIOBlobBridge.append(btoa(binary))) throw new Error('Transfer potongan Blob gagal.');
        }
      }
      if (!window.NSIOBlobBridge.finish()) throw new Error('File Blob tidak berhasil diselesaikan.');
      window.__nsioBlobCaptureDone = true;
    } catch (e) {
      window.__nsioBlobCaptureError = String(e && e.message || e);
      try { window.NSIOBlobBridge && window.NSIOBlobBridge.fail(window.__nsioBlobCaptureError); } catch (_) {}
      window.__nsioBlobCaptureStarted = false;
    }
  }
  window.__nsioBlobQueue = [];
  const originalCreateObjectURL = URL.createObjectURL.bind(URL);
  URL.createObjectURL = function(object) {
    const result = originalCreateObjectURL(object);
    if (object instanceof Blob && object.size > 0) window.__nsioBlobQueue.push({ blob: object, url: result });
    return result;
  };
  const originalAnchorClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function() {
    if (this.href && this.href.startsWith('blob:')) {
      const queued = window.__nsioBlobQueue.find(item => item.url === this.href);
      if (queued) setTimeout(() => captureBlob(queued.blob, queued.url), 0);
    }
    return originalAnchorClick.call(this);
  };
  document.addEventListener('click', function(event) {
    const anchor = event.target && event.target.closest ? event.target.closest('a[href^="blob:"]') : null;
    if (anchor) setTimeout(() => {
      if (!window.__nsioBlobCaptureStarted) fetch(anchor.href).then(r => {
        if (!r.ok) throw new Error('Blob link gagal dibaca: HTTP ' + r.status);
        return r.blob();
      }).then(blob => captureBlob(blob, anchor.href)).catch(e => window.__nsioBlobCaptureError = String(e && e.message || e));
    }, 50);
  }, true);
  return 'installed';
})();
"""

private const val TERABOX_POPUP_GUARD_HOOK = """
(function() {
  if (window.__nsioPopupGuardInstalled) return 'already-installed';
  window.__nsioPopupGuardInstalled = true;
  var flowHosts = [
    'teradownloader.com', 'terafile.workers.dev', 'challenges.cloudflare.com', 'terabox.com', 'terabox.app',
    'teraboxapp.com', '1024terabox.com', '1024tera.com', '4funbox.com',
    'freeterabox.com', 'mirrobox.com', 'nephobox.com', 'momerybox.com',
    'tibibox.com', 'teraboxlink.com', 'terasharelink.com', 'teraboxshare.com',
    'terafileshare.com', 'dubox.com'
  ];
  function allowed(host) {
    if (!host) return false;
    host = String(host).toLowerCase().replace(/^www\./, '');
    for (var i = 0; i < flowHosts.length; i++) {
      if (host === flowHosts[i] || host.slice(-(flowHosts[i].length + 1)) === '.' + flowHosts[i]) return true;
    }
    return false;
  }
  var nativeOpen = window.open;
  window.open = function(url) {
    try {
      if (url === undefined || url === null || url === '' || String(url).indexOf('about:blank') === 0) {
        return nativeOpen.apply(window, arguments);
      }
      var parsed = new URL(String(url), location.href);
      if (!allowed(parsed.hostname)) return null;
    } catch (e) {
      return null;
    }
    return nativeOpen.apply(window, arguments);
  };
  try {
    if (window.opener && !allowed(location.hostname)) {
      window.close();
      return 'closed-ad-popup';
    }
  } catch (e) {}
  return 'installed';
})();
"""

private val teraBoxStages = listOf(
    TeraBoxStage("Website", "TeraDownloader"),
    TeraBoxStage("Proses", "Membaca hasil link"),
    TeraBoxStage("FastDL", "Menyiapkan file"),
    TeraBoxStage("File", "Unduhan siap")
)

@Composable
fun TeraBoxDownloaderScreen() {
    val context = LocalContext.current
    val downloadState by AppDownloadManager.downloadState.collectAsState()
    val webView = remember(context) { WebView(context) }
    val blobBridges = remember(webView) { mutableMapOf<WebView, TeraBoxBlobBridge>() }
    val handledBlobFiles = remember(webView) { mutableSetOf<String>() }
    var blobMonitorVersion by remember { mutableStateOf(0) }
    var teraBoxDownloadStarted by remember { mutableStateOf(false) }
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
    var contentView by remember { mutableStateOf(TeraBoxContentView.Panel) }
    var autoRevealNote by remember { mutableStateOf<String?>(null) }
    var lastProgressAt by remember { mutableStateOf(System.currentTimeMillis()) }
    var stallAttempts by remember { mutableStateOf(0) }
    var blockedPopupCount by remember { mutableStateOf(0) }
    var pageLoading by remember { mutableStateOf(false) }
    var canGoBack by remember { mutableStateOf(false) }
    var pageReady by remember { mutableStateOf(false) }
    var loadGeneration by remember { mutableStateOf(0) }
    var currentStage by remember { mutableStateOf(0) }
    val completedStages = remember { mutableStateListOf<Int>() }
    var pageHint by remember { mutableStateOf("Menunggu website dibuka.") }
    var error by remember { mutableStateOf<String?>(null) }
    var fastDlRequest by remember { mutableStateOf<TeraBoxFastDlRequest?>(null) }
    var fastDlAutoTried by remember { mutableStateOf(false) }
    var fastDlNativeActive by remember { mutableStateOf(false) }
    val fastDlJob = remember { arrayOfNulls<Job>(1) }
    val nativeScope = rememberCoroutineScope()

    fun touchProgress() {
        lastProgressAt = System.currentTimeMillis()
        stallAttempts = 0
        blockedPopupCount = 0
    }

    fun revealForManual(note: String) {
        autoRevealNote = note
        contentView = TeraBoxContentView.Webview
        lastProgressAt = System.currentTimeMillis()
    }

    fun continueAutomation() {
        autoRevealNote = null
        contentView = TeraBoxContentView.Panel
        touchProgress()
    }

    fun noteBlockedPopup() {
        blockedPopupCount += 1
        if (blockedPopupCount >= 2 && currentStage <= 1 && !fastDlNativeActive) {
            revealForManual(
                "Iklan popup mencoba menghalangi proses otomatis. Tutup popup di halaman ini, " +
                    "lalu tekan “Lanjutkan otomatis”."
            )
        }
    }

    fun startNativeFastDl(auto: Boolean) {
        val request = fastDlRequest ?: return
        if (fastDlNativeActive) return
        fastDlAutoTried = true
        fastDlNativeActive = true
        teraBoxDownloadStarted = true
        error = null
        contentView = TeraBoxContentView.Panel
        autoRevealNote = null
        touchProgress()
        pageHint = "Sumber FastDL terdeteksi. Mengunduh otomatis tanpa ffmpeg…"
        for (stage in 0..1) if (stage !in completedStages) completedStages.add(stage)
        currentStage = 2
        val appContext = context.applicationContext
        AppDownloadManager.beginBlobCapture(appContext, request.fileName, "video/mp4", -1L)
        fastDlJob[0]?.cancel()
        fastDlJob[0] = nativeScope.launch {
            val result = TeraBoxFastDownload.download(appContext, request) { downloaded, _ ->
                AppDownloadManager.updateBlobCaptureProgress(appContext, request.fileName, downloaded, -1L)
            }
            result.fold(
                onSuccess = { file ->
                    fastDlNativeActive = false
                    if (2 !in completedStages) completedStages.add(2)
                    currentStage = 3
                    pageHint = "Unduhan langsung selesai. Menyimpan ke Download/IO-Tools…"
                    AppDownloadManager.startDownloadFromFile(
                        context = appContext,
                        sourceFile = file.file,
                        suggestedFileName = file.fileName,
                        title = "TeraBox · ${file.fileName}",
                        mimeType = file.mimeType,
                        preserveCaptureProgress = true
                    )
                },
                onFailure = { failure ->
                    fastDlNativeActive = false
                    val message = failure.message ?: "Unduhan langsung gagal."
                    error = "Unduhan langsung gagal: $message"
                    pageHint = "FastDL dan unduhan langsung gagal. Ulangi dari halaman TeraDownloader."
                    AppDownloadManager.failBlobCapture(appContext, request.fileName, message)
                }
            )
        }
    }

    fun autofillAndSubmit(target: WebView) {
        val encodedLink = org.json.JSONObject.quote(link.trim())
        val script = """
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
              const actions = Array.from(document.querySelectorAll('button,input[type=button],input[type=submit],a[role=button]'))
                .filter(b => !b.disabled && b.getClientRects().length);
              const action = actions.find(b => /download|unduh|process|proses|start|lanjut|get link|result/i.test(
                [b.innerText, b.textContent, b.value, b.getAttribute('aria-label')].join(' ')
              ));
              if (!action) return 'filled';
              setTimeout(function() { action.click(); }, 250);
              return 'filled-clicked';
            })();
        """.trimIndent()
        target.evaluateJavascript(script) { result ->
            pageHint = when {
                result?.contains("filled-clicked") == true -> "Tautan diisikan. Sistem memproses otomatis…"
                result?.contains("filled") == true -> "Tautan diisikan. Menunggu proses otomatis…"
                else -> "Kolom link belum ditemukan. Sistem akan mencoba lagi…"
            }
        }
    }

    LaunchedEffect(blobMonitorVersion, webViewVisible) {
        while (webViewVisible) {
            activeWebView.evaluateJavascript(
                "String((document.body ? document.body.innerText : '') + ' ' + (window.__nsioBlobCaptureError || ''))"
            ) { diagnostic ->
                val networkDetails = blobBridges[activeWebView]?.networkDiagnosticSnapshot().orEmpty()
                val diagnosticText = diagnostic.orEmpty()
                if (diagnosticText.contains("An error occurred during download", true)) {
                    // Native path is started as soon as FastDL URL is decoded.
                    // This block only captures extra diagnostics; it should not start a second download.
                    if (!fastDlAutoTried) {
                        error = buildString {
                            append("FastDL melaporkan kegagalan saat menyiapkan unduhan.")
                            if (networkDetails.isNotBlank()) append("\nDiagnostik jaringan:\n").append(networkDetails)
                        }
                    }
                } else if (diagnosticText.contains("Blob", true) &&
                    diagnosticText.contains("gagal", true)
                ) {
                    error = "FastDL Blob: ${diagnosticText.take(260)}"
                }
                if (contentView == TeraBoxContentView.Panel && !fastDlNativeActive &&
                    TeraBoxResolver.looksLikeHumanVerification(diagnosticText)
                ) {
                    revealForManual(
                        "Situs meminta verifikasi manusia. Selesaikan verifikasi di halaman ini, " +
                            "lalu tekan “Lanjutkan otomatis”."
                    )
                }
            }
            blobBridges.values.toList().forEach { bridge ->
                val file = bridge.completedFile
                if (file != null && file.isFile && handledBlobFiles.add(file.absolutePath) && !fastDlAutoTried && !fastDlNativeActive) {
                    val mime = bridge.mimeType.substringBefore(';').lowercase(Locale.ROOT)
                    val extension = when (mime) {
                        "video/mp4" -> "mp4"; "video/webm" -> "webm"; "video/quicktime" -> "mov"
                        "video/x-matroska" -> "mkv"; "image/jpeg" -> "jpg"; "image/png" -> "png"
                        "image/webp" -> "webp"; "image/gif" -> "gif"; "audio/mpeg" -> "mp3"
                        else -> file.extension.ifBlank { "bin" }
                    }
                    val suggested = bridge.fileName.let { name ->
                        if (name.substringAfterLast('.', "").isNotBlank()) name else "$name.$extension"
                    }
                    teraBoxDownloadStarted = true
                    for (stage in 0..2) if (stage !in completedStages) completedStages.add(stage)
                    currentStage = 3
                    pageHint = "File Blob berhasil diterima. Menyimpan ke Download/IO-Tools…"
                    AppDownloadManager.startDownloadFromFile(
                        context = context, sourceFile = file, suggestedFileName = suggested,
                        title = "TeraBox · $suggested", mimeType = mime,
                        preserveCaptureProgress = true
                    )
                }
            }
            delay(400L)
        }
    }

    LaunchedEffect(downloadState.status, downloadState.downloadedUri, downloadState.errorMessage, teraBoxDownloadStarted) {
        if (teraBoxDownloadStarted) {
            when (downloadState.status) {
                dev.andikune.iottools.tools.common.DownloadStatus.COMPLETED -> {
                    if (3 !in completedStages) completedStages.add(3)
                    currentStage = 3
                    pageHint = "File berhasil disimpan di Download/IO-Tools."
                    error = null
                }
                dev.andikune.iottools.tools.common.DownloadStatus.ERROR -> {
                    pageHint = if (fastDlAutoTried) {
                        "Unduhan TeraBox gagal. Lihat detail kesalahan di kartu unduhan."
                    } else {
                        "File diterima, tetapi penyimpanan gagal."
                    }
                    error = downloadState.errorMessage ?: downloadState.statusMessage
                }
                else -> Unit
            }
        }
    }

    fun updateStage(rawUrl: String?, finished: Boolean) {
        val uri = runCatching { android.net.Uri.parse(rawUrl.orEmpty()) }.getOrNull() ?: return
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
        val path = uri.path.orEmpty().lowercase(Locale.ROOT)
        val normalizedPath = path.trimEnd('/').ifBlank { "/" }
        val detected = when {
            host == "teradownloader.com" && normalizedPath == "/id" -> 0
            host == "teradownloader.com" && normalizedPath.startsWith("/download") -> 1
            host == "fastdl.teradownloader.com" -> {
                TeraBoxFastDownload.decodeFastDlUrl(rawUrl.orEmpty())?.let { request ->
                    if (fastDlRequest?.fastDlUrl != request.fastDlUrl) fastDlAutoTried = false
                    fastDlRequest = request
                }
                2
            }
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
        if (currentStage != detected) {
            currentStage = detected
            touchProgress()
        }
        pageHint = when (detected) {
            0 -> "Website TeraDownloader terbuka. Tautan sedang diisikan otomatis…"
            1 -> "TeraDownloader sedang memproses tautan dan menyiapkan hasil…"
            else -> if (fastDlNativeActive || fastDlAutoTried) {
                "Sumber FastDL terdeteksi. Mengunduh otomatis…"
            } else {
                "Sumber FastDL terdeteksi. Menyiapkan unduhan otomatis…"
            }
        }
        // Native-first auto download: once FastDL manifest is decoded, start immediately.
        if (detected == 2 && fastDlRequest != null && !fastDlNativeActive && !fastDlAutoTried) {
            startNativeFastDl(auto = true)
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
        teraBoxDownloadStarted = false
        handledBlobFiles.clear()
        fastDlJob[0]?.cancel()
        fastDlJob[0] = null
        fastDlRequest = null
        fastDlAutoTried = false
        fastDlNativeActive = false
        webViewVisible = true
        contentView = TeraBoxContentView.Panel
        autoRevealNote = null
        touchProgress()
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
            child.setDownloadListener(null)
            child.removeJavascriptInterface("NSIOBlobBridge")
            blobBridges.remove(child)?.close()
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
        closing.setDownloadListener(null)
        closing.removeJavascriptInterface("NSIOBlobBridge")
        blobBridges.remove(closing)?.close()
        closing.destroy()
        activeWebView = webViews.last()
        activeWebView.visibility = View.VISIBLE
        updateStage(activeWebView.url, true)
        refreshBackState()
    }

    fun destroyPopup(target: WebView) {
        if (target === webView) return
        val index = webViews.indexOf(target)
        if (index <= 0) return
        webContainer.removeView(target)
        target.stopLoading()
        target.setDownloadListener(null)
        target.removeJavascriptInterface("NSIOBlobBridge")
        blobBridges.remove(target)?.close()
        target.destroy()
        webViews.removeAt(index)
        if (activeWebView === target) {
            activeWebView = webViews.last()
            activeWebView.visibility = View.VISIBLE
        }
        refreshBackState()
        updateStage(activeWebView.url, true)
    }

    fun closeAllPopups() {
        while (webViews.size > 1) {
            closePopup()
        }
        activeWebView = webView
        webView.visibility = View.VISIBLE
    }

    // Watchdog: if the automated flow stalls while the Panel is shown, close stray
    // popups and retry once; if it stalls again, reveal the manual Webview with a note.
    LaunchedEffect(webViewVisible, contentView) {
        while (webViewVisible && contentView == TeraBoxContentView.Panel) {
            delay(5_000L)
            if (fastDlNativeActive || fastDlRequest != null || currentStage >= 2) continue
            if (System.currentTimeMillis() - lastProgressAt < 45_000L) continue
            stallAttempts += 1
            if (stallAttempts <= 1) {
                closeAllPopups()
                pageHint = "Proses tertahan. Menutup popup dan mencoba ulang otomatis…"
                val currentUrl = activeWebView.url.orEmpty()
                if (currentUrl.contains("teradownloader.com/id", ignoreCase = true)) {
                    autofillAndSubmit(activeWebView)
                }
                lastProgressAt = System.currentTimeMillis()
            } else {
                revealForManual(
                    "Proses otomatis tertahan. Kemungkinan ada popup iklan atau verifikasi manusia. " +
                        "Tutup popup/selesaikan verifikasi di halaman ini, lalu tekan “Lanjutkan otomatis”."
                )
            }
        }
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
            val bridge = TeraBoxBlobBridge(
                context.applicationContext,
                onBegin = { name, mime, total ->
                    AppDownloadManager.beginBlobCapture(context.applicationContext, name, mime, total)
                },
                onProgress = { name, downloaded, total ->
                    AppDownloadManager.updateBlobCaptureProgress(context.applicationContext, name, downloaded, total)
                },
                onFailure = { name, message ->
                    AppDownloadManager.failBlobCapture(context.applicationContext, name, message)
                }
            )
            blobBridges[target] = bridge
            target.addJavascriptInterface(bridge, "NSIOBlobBridge")
            target.isFocusable = true
            target.isFocusableInTouchMode = true
            target.webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    val message = consoleMessage?.message()?.trim().orEmpty()
                    val level = consoleMessage?.messageLevel()
                    // Some sites emit styled console objects ("%c%o") as routine diagnostics.
                    // They are not JavaScript exceptions and must not be shown as download errors.
                    // Ignore Chrome DevTools styled console formatting (%c, %d, %o, etc.).
                    // These are presentation arguments, not exceptions from the downloader.
                    val isFormattedConsoleOutput =
                        Regex("%[a-zA-Z]").containsMatchIn(message) &&
                            (message.contains("font-size:", ignoreCase = true) ||
                                message.contains("color:", ignoreCase = true) ||
                                message.contains("[object Object]", ignoreCase = true) ||
                                message.contains("NaN", ignoreCase = true)) ||
                        (message.contains("[object Object]", ignoreCase = true) &&
                            !message.contains("Uncaught", ignoreCase = true))
                    if (level == ConsoleMessage.MessageLevel.ERROR &&
                        message.isNotBlank() && !isFormattedConsoleOutput
                    ) {
                        val host = runCatching { android.net.Uri.parse(target.url.orEmpty()).host }.getOrNull()
                        val line = consoleMessage?.lineNumber()?.takeIf { it > 0 }?.let { " baris $it" }.orEmpty()
                        error = "JavaScript ${host ?: "FastDL"}$line: ${message.take(260)}"
                    }
                    return true
                }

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
                    // Keep the popup hidden until its first URL is validated. Ad/Play Store
                    // popups must never steal focus from the automated flow.
                    popup.visibility = View.GONE
                    webContainer.addView(
                        popup,
                        FrameLayout.LayoutParams(
                            FrameLayout.LayoutParams.MATCH_PARENT,
                            FrameLayout.LayoutParams.MATCH_PARENT
                        )
                    )
                    webViews.add(popup)
                    val transport = resultMsg.obj as? WebView.WebViewTransport ?: run {
                        webContainer.removeView(popup)
                        webViews.remove(popup)
                        popup.destroy()
                        return false
                    }
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    refreshBackState()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    // FastDL can call window.close() after displaying its own failure page.
                    // Auto-closing here hides the failure and exposes the original landing page,
                    // making it look as if the downloader restarted. Keep the last page visible;
                    // the user can leave it with the explicit Back/Close control.
                    if (window != null && window === activeWebView) {
                        pageLoading = false
                        pageReady = true
                        pageHint = "Halaman lanjutan mencoba menutup dirinya. Halaman dipertahankan agar hasil atau pesan kegagalan tetap terlihat."
                        refreshBackState()
                    }
                }
            }
            target.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    view?.evaluateJavascript(TERABOX_FFMPEG_COMPAT_HOOK, null)
                    view?.evaluateJavascript(TERABOX_NETWORK_DIAGNOSTICS_HOOK, null)
                    view?.evaluateJavascript(TERABOX_POPUP_GUARD_HOOK, null)
                    if (view === activeWebView) {
                        pageLoading = true
                        pageReady = false
                        updateStage(url, false)
                        refreshBackState()
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    view?.evaluateJavascript(TERABOX_FFMPEG_COMPAT_HOOK, null)
                    view?.evaluateJavascript(TERABOX_NETWORK_DIAGNOSTICS_HOOK, null)
                    view?.evaluateJavascript(TERABOX_BLOB_CAPTURE_HOOK, null)
                    view?.evaluateJavascript(TERABOX_POPUP_GUARD_HOOK, null)
                    if (view != null && view !== webView &&
                        TeraBoxResolver.isBlockedAdUrl(url.orEmpty())
                    ) {
                        // Popup that slipped past the URL guard: close it silently.
                        destroyPopup(view)
                        noteBlockedPopup()
                        return
                    }
                    view?.evaluateJavascript("(document.body ? document.body.innerText : '').slice(0, 5000)") { rawText ->
                        if (rawText.orEmpty().contains("An error occurred during download", true)) {
                            error = "FastDL menampilkan error saat menyiapkan unduhan. File belum diterima aplikasi; periksa pesan JavaScript dan jaringan."
                            pageHint = "FastDL gagal sebelum file diteruskan ke pengelola unduhan."
                        }
                    }
                    if (view === activeWebView) {
                        updateStage(url, true)
                        // Native-first: once FastDL is detected, start download automatically
                        // in background (no manual "Start Download"/"Download Now" clicks).
                        val readyRequest = fastDlRequest
                        if (readyRequest != null && !fastDlNativeActive && !fastDlAutoTried) {
                            startNativeFastDl(true)
                        }
                    }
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
                            if (result?.contains("filled") == true) {
                                pageHint = "Tautan diisikan otomatis. Sistem melanjutkan proses unduhan…"
                                // Auto-submit the site's own process/download action.
                                view?.evaluateJavascript(
                                    """
                                    (function() {
                                      const buttons = Array.from(document.querySelectorAll('button,input[type=button],input[type=submit],a[role=button]'))
                                        .filter(b => !b.disabled && b.getClientRects().length);
                                      const target = buttons.find(b => /download|unduh|process|proses|start|lanjut|get link|result/i.test(
                                        [b.innerText, b.textContent, b.value, b.getAttribute('aria-label')].join(' ')
                                      ));
                                      if (!target) return 'not-found';
                                      target.click();
                                      return 'clicked';
                                    })();
                                    """.trimIndent(),
                                    null
                                )
                            } else {
                                pageHint = "Website terbuka. Jika kolom tidak terisi otomatis, sistem akan mencoba lagi."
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
                    val rawUrl = request?.url?.toString().orEmpty()
                    val scheme = request?.url?.scheme?.lowercase(Locale.ROOT).orEmpty()
                    val host = request?.url?.host.orEmpty()
                    val isPopup = view != null && view !== webView

                    // Ad networks, Play Store and app-store deep links are blocked silently.
                    if (TeraBoxResolver.isBlockedAdUrl(rawUrl)) {
                        if (isPopup) destroyPopup(view!!)
                        noteBlockedPopup()
                        return true
                    }
                    if (scheme != "https" && scheme != "http" && scheme != "about" && scheme != "javascript") {
                        return true
                    }
                    if (isPopup && scheme != "about" && !TeraBoxResolver.isAllowedFlowHost(host)) {
                        // Popup left the allowed flow (ad/tracker/unknown host): close it.
                        destroyPopup(view!!)
                        noteBlockedPopup()
                        return true
                    }
                    if (isPopup && scheme != "about" && activeWebView !== view) {
                        // Validated popup: promote it to the active page.
                        webViews.forEach { page -> if (page !== view) page.visibility = View.GONE }
                        view!!.visibility = View.VISIBLE
                        activeWebView = view
                        pageHint = "Halaman lanjutan dibuka di dalam WebView."
                        refreshBackState()
                    }
                    return false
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
                    val status = response?.statusCode ?: 0
                    val host = request?.url?.host.orEmpty()
                    if (status >= 400 && (
                            host == "teradownloader.com" || host.endsWith(".teradownloader.com") ||
                            host == "terafile.workers.dev" || host.endsWith(".terafile.workers.dev")
                        )
                    ) {
                        error = "Permintaan FastDL gagal: HTTP $status dari $host."
                        if (request?.isForMainFrame == true) {
                            pageLoading = false
                            pageReady = false
                        }
                    }
                }
            }
            target.setDownloadListener(DownloadListener { url, userAgent, disposition, mimeType, _ ->
                if (url.startsWith("blob:", true)) {
                    pageHint = "FastDL menghasilkan Blob. IO Tools sedang menerima file melalui jembatan internal."
                    blobMonitorVersion += 1
                    return@DownloadListener
                }
                if (url.startsWith("data:", true)) {
                    error = "FastDL menghasilkan data URL yang tidak didukung sebagai unduhan aman."
                    return@DownloadListener
                }
                if (!TeraBoxResolver.isSafeDirectUrl(url)) {
                    val scheme = runCatching { android.net.Uri.parse(url).scheme }.getOrNull() ?: "unknown"
                    error = "Permintaan unduhan terdeteksi, tetapi URL $scheme belum termasuk sumber media HTTPS yang diizinkan. Tidak ada file yang diunduh."
                    pageHint = "FastDL meminta unduhan melalui URL yang belum lolos validasi."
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
                teraBoxDownloadStarted = true
                for (stage in 0..2) {
                    if (stage !in completedStages) completedStages.add(stage)
                }
                currentStage = 3
                pageHint = "Permintaan file diterima. Mengunduh dan menyimpan ke Download/IO-Tools…"
                blobMonitorVersion += 1
                pageLoading = false
                error = null
            })
        }

        configurePage(webView)
        onDispose {
            fastDlJob[0]?.cancel()
            fastDlJob[0] = null
            if (fastDlNativeActive) {
                fastDlRequest?.let { request ->
                    AppDownloadManager.failBlobCapture(
                        context.applicationContext,
                        request.fileName,
                        "Unduhan langsung dibatalkan karena layar ditutup."
                    )
                }
            }
            webViews.toList().forEach { page ->
                page.stopLoading()
                page.setDownloadListener(null)
                page.removeJavascriptInterface("NSIOBlobBridge")
                blobBridges.remove(page)?.close()
                page.destroy()
            }
            webViews.clear()
            blobBridges.clear()
        }
    }

    BackHandler(enabled = webViewVisible) {
        if (contentView == TeraBoxContentView.Webview) {
            contentView = TeraBoxContentView.Panel
        } else {
            goBackOnePage()
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(SlateCanvas).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (!webViewVisible) {
            Text("TERABOX DOWNLOADER", color = TextPrimary, style = MaterialTheme.typography.titleLarge)
            Text(
                "Tempel tautan berbagi TeraBox. Halaman lanjutan dan popup diproses di dalam IO Tools tanpa menampilkan tab browser.",
                color = TextSecondary,
                style = MaterialTheme.typography.bodySmall
            )
        }
        Card(colors = CardDefaults.cardColors(containerColor = SlateElevated), shape = RoundedCornerShape(14.dp)) {
            Column(
                Modifier.fillMaxWidth().padding(if (contentView == TeraBoxContentView.Webview) 8.dp else 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!webViewVisible) {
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
                            Text(" Proses otomatis")
                        }
                    }
                } else {
                    // Panel / Webview toggle is always visible while the flow runs.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TeraBoxViewModeTab(
                            label = "Panel",
                            selected = contentView == TeraBoxContentView.Panel,
                            modifier = Modifier.weight(1f)
                        ) { contentView = TeraBoxContentView.Panel }
                        TeraBoxViewModeTab(
                            label = "Webview",
                            selected = contentView == TeraBoxContentView.Webview,
                            modifier = Modifier.weight(1f)
                        ) { contentView = TeraBoxContentView.Webview }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = ::goBackOnePage,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.ArrowBack, contentDescription = null)
                            Text(if (canGoBack) " Kembali" else " Tutup")
                        }
                        Text(
                            when {
                                pageLoading -> "Membaca halaman…"
                                pageReady -> "Halaman terbaca"
                                else -> "Menunggu halaman"
                            },
                            color = TextSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = ::openLink,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Muat ulang")
                        }
                    }
                    if (contentView == TeraBoxContentView.Panel) {
                        TeraBoxStageIndicator(
                            currentStage = currentStage,
                            completedStages = completedStages.toSet(),
                            loading = pageLoading
                        )
                        Text(
                            pageHint,
                            color = TextSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        fastDlRequest?.let { request ->
                            Text(
                                if (fastDlNativeActive) "Mengunduh otomatis: ${request.fileName}"
                                else "Sumber terdeteksi: ${request.fileName}",
                                color = TextSecondary,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else {
                        autoRevealNote?.let { note ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(AccentCyan.copy(alpha = 0.12f))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    note,
                                    color = AccentCyan,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Button(
                                    onClick = ::continueAutomation,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = AccentCyan,
                                        contentColor = Color.Black
                                    )
                                ) {
                                    Text("Lanjutkan otomatis")
                                }
                            }
                        }
                        Text(
                            "Mode Webview: halaman manual ditampilkan. Tutup popup yang menghalangi proses, " +
                                "lalu tekan “Lanjutkan otomatis” untuk kembali ke Panel.",
                            color = TextSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                error?.let {
                    Text(
                        it,
                        color = AccentRose,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        if (webViewVisible && contentView == TeraBoxContentView.Webview) {
            TeraBoxStageIndicator(
                currentStage = currentStage,
                completedStages = completedStages.toSet(),
                loading = pageLoading
            )
        }
        // WebView stays attached and active in the background so the site's JS
        // keeps running. It is only shown when the user opens the Webview tab.
        AndroidView(
            factory = { webContainer },
            modifier = if (webViewVisible && contentView == TeraBoxContentView.Webview) {
                Modifier.fillMaxWidth().weight(1f)
            } else {
                Modifier.size(1.dp).alpha(0f)
            }
        )
        DownloadProgressCard()
        if (!webViewVisible) {
            Text(
                "Proses unduhan berjalan otomatis. Jika situs meminta verifikasi manusia, sistem akan menampilkan halaman WebView.",
                color = AccentEmerald,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun TeraBoxViewModeTab(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) AccentCyan.copy(alpha = 0.16f) else SlateCanvas)
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            color = if (selected) AccentCyan else TextSecondary,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

@Composable
private fun TeraBoxStageIndicator(
    currentStage: Int,
    completedStages: Set<Int>,
    loading: Boolean
) {
    val lastIndex = teraBoxStages.lastIndex
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            teraBoxStages.forEachIndexed { index, stage ->
                val isDone = index in completedStages && (index != currentStage || currentStage == lastIndex)
                val isActive = index == currentStage && !isDone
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
                            modifier = Modifier.size(22.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            when {
                                isDone -> Icon(
                                    Icons.Default.Check,
                                    contentDescription = "Selesai",
                                    tint = AccentEmerald,
                                    modifier = Modifier.size(18.dp)
                                )
                                isActive -> {
                                    CircularProgressIndicator(
                                        modifier = Modifier.fillMaxSize(),
                                        color = AccentCyan,
                                        strokeWidth = 2.dp
                                    )
                                    Box(
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(AccentCyan)
                                    )
                                }
                                else -> Box(
                                    Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(TextSecondary.copy(alpha = 0.35f))
                                )
                            }
                        }
                        if (index < lastIndex) {
                            Spacer(
                                Modifier
                                    .weight(1f)
                                    .padding(horizontal = 3.dp)
                                    .height(2.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isDone) AccentEmerald
                                        else TextSecondary.copy(alpha = 0.25f)
                                    )
                            )
                        }
                    }
                    Text(
                        stage.title,
                        color = when {
                            isDone -> AccentEmerald
                            isActive -> AccentCyan
                            else -> TextPrimary
                        },
                        style = MaterialTheme.typography.labelSmall
                    )
                    Text(
                        when {
                            isDone -> "Selesai"
                            isActive && loading -> "Memuat"
                            isActive -> "Proses"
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
