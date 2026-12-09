package dev.andikune.iottools.tools.linkbypass

import kotlinx.coroutines.delay
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * Native SFL API flow. It only proceeds when the service explicitly reports that
 * no CAPTCHA or passcode is required. It never solves or circumvents challenges.
 */
internal object SflLinkBypassHandler {
    private const val SFL_HOST = "sfl.gl"
    private const val APP_HOST = "app.khaddavi.net"
    private const val MAX_FLOW_REDIRECTS = 5
    private const val MAX_FIELD_LENGTH = 4096

    internal data class EntryForm(val action: String, val rayId: String, val alias: String)

    internal fun isSflHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return false
        return host == SFL_HOST || host == "www.$SFL_HOST"
    }

    internal fun isAppHost(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull() ?: return false
        return host == APP_HOST
    }

    internal fun parseEntryForm(html: String, baseUrl: String): EntryForm? {
        if (html.length > MAX_RESPONSE_BYTES) return null
        val form = Regex("""(?is)<form\b([^>]*)>(.*?)</form\s*>""").find(html) ?: return null
        val attrs = form.groupValues[1]
        val method = htmlAttribute(attrs, "method")?.lowercase(Locale.ROOT) ?: "get"
        if (method != "get") return null
        val rawAction = htmlAttribute(attrs, "action")?.takeIf(String::isNotBlank) ?: return null
        val action = runCatching { URI(baseUrl).resolve(decodeHtmlEntities(rawAction)).toString() }.getOrNull()
            ?.let(::normalizeHttpUrl) ?: return null
        if (!isAppHost(action)) return null

        val fields = mutableMapOf<String, String>()
        Regex("""(?is)<input\b([^>]*)>""").findAll(form.groupValues[2]).forEach { match ->
            val inputAttrs = match.groupValues[1]
            if (htmlAttribute(inputAttrs, "type")?.equals("hidden", true) != true) return@forEach
            val name = htmlAttribute(inputAttrs, "name")?.takeIf(String::isNotBlank) ?: return@forEach
            val value = decodeHtmlEntities(htmlAttribute(inputAttrs, "value").orEmpty())
            if (name.length <= 128 && value.length <= MAX_FIELD_LENGTH) fields[name] = value
        }
        val rayId = fields["ray_id"]?.takeIf { it.isNotBlank() && it.length <= 256 } ?: return null
        val alias = fields["alias"]?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
        if (rayId.any(Char::isISOControl) || alias.any(Char::isISOControl)) return null
        return EntryForm(action, rayId, alias)
    }

    internal fun extractReadyTarget(html: String, readyUrl: String): String? {
        if (html.length > MAX_RESPONSE_BYTES || !isSflHost(readyUrl)) return null
        return extractJavascriptRedirect(html, readyUrl)
    }

    private fun htmlAttribute(attributes: String, name: String): String? {
        val pattern = Regex(
            """(?is)(?:^|\s)${Regex.escape(name)}\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))"""
        )
        val match = pattern.find(attributes) ?: return null
        return (1..3).firstNotNullOfOrNull { match.groups[it]?.value }
    }

    private fun decodeHtmlEntities(value: String): String = value
        .replace("&amp;", "&", ignoreCase = true)
        .replace("&quot;", "\"", ignoreCase = true)
        .replace("&#39;", "'", ignoreCase = true)
        .replace("&apos;", "'", ignoreCase = true)
        .replace("&lt;", "<", ignoreCase = true)
        .replace("&gt;", ">", ignoreCase = true)

    private data class HttpResult(val url: String, val code: Int, val headers: okhttp3.Headers, val body: String)

    private fun readBoundedBody(response: okhttp3.Response): String {
        val body = response.body ?: return ""
        if (body.contentLength() > MAX_RESPONSE_BYTES) {
            throw LinkResolutionException("Respons SFL melebihi batas ukuran.")
        }
        val source = body.source()
        val buffer = okio.Buffer()
        while (buffer.size < MAX_RESPONSE_BYTES &&
            source.read(buffer, minOf(8192L, MAX_RESPONSE_BYTES - buffer.size)) != -1L
        ) { }
        if (!source.exhausted()) throw LinkResolutionException("Respons SFL melebihi batas ukuran.")
        return buffer.readString(StandardCharsets.UTF_8)
    }

    private fun executeGet(
        client: OkHttpClient,
        initialUrl: String,
        allowedHosts: Set<String>,
        referer: String? = null,
        followRedirects: Boolean = true
    ): HttpResult {
        var current = normalizeHttpUrl(initialUrl)
            ?: throw LinkResolutionException("URL permintaan SFL tidak valid.")
        var hops = 0
        while (true) {
            val host = runCatching { URI(current).host?.lowercase(Locale.ROOT) }.getOrNull()
            if (host !in allowedHosts) throw LinkResolutionException("SFL mengarahkan ke host yang tidak diizinkan.")
            val builder = Request.Builder().url(current)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 12; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
                .get()
            if (referer != null) builder.header("Referer", referer)
            val response = try {
                client.newCall(builder.build()).execute()
            } catch (error: Exception) {
                throw LinkResolutionException("Gagal mengakses SFL: ${error.message ?: error.javaClass.simpleName}")
            }
            response.use { result ->
                if (result.code in setOf(301, 302, 303, 307, 308)) {
                    if (!followRedirects) return HttpResult(current, result.code, result.headers, "")
                    if (hops >= MAX_FLOW_REDIRECTS) throw LinkResolutionException("Redirect internal SFL terlalu banyak.")
                    val location = result.header("Location")
                        ?: throw LinkResolutionException("Redirect SFL tidak memiliki alamat tujuan.")
                    current = normalizeHttpUrl(runCatching { URI(current).resolve(location).toString() }.getOrNull().orEmpty())
                        ?: throw LinkResolutionException("Redirect SFL menuju URL yang tidak aman.")
                    val nextHost = runCatching { URI(current).host?.lowercase(Locale.ROOT) }.getOrNull()
                    if (nextHost !in allowedHosts) throw LinkResolutionException("Redirect SFL menuju host yang tidak diizinkan.")
                    hops++
                } else {
                    return HttpResult(current, result.code, result.headers, readBoundedBody(result))
                }
            }
        }
    }

    private fun postJson(
        client: OkHttpClient,
        path: String,
        articleUrl: String,
        payload: JSONObject,
        idempotencyKey: Boolean = false
    ): JSONObject {
        val endpoint = "https://$APP_HOST$path"
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder().url(endpoint)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 12; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
            .header("Accept", "application/json, text/plain, */*")
            .header("Origin", "https://$APP_HOST")
            .header("Referer", articleUrl)
            .apply { if (idempotencyKey) header("Idempotency-Key", UUID.randomUUID().toString()) }
            .post(body).build()
        val response = try {
            client.newCall(request).execute()
        } catch (error: Exception) {
            throw LinkResolutionException("Gagal menghubungi API SFL: ${error.message ?: error.javaClass.simpleName}")
        }
        response.use {
            if (!it.isSuccessful) {
                val reason = if (it.code == 403 || it.code == 429) "SFL/Cloudflare menolak akses" else "API SFL gagal"
                throw LinkResolutionException("$reason (HTTP ${it.code}). Coba buka tautan melalui browser.")
            }
            val text = readBoundedBody(it)
            return runCatching { JSONObject(text) }.getOrElse {
                throw LinkResolutionException("API SFL mengirim respons JSON yang tidak valid.")
            }
        }
    }

    suspend fun resolve(inputUrl: String, client: OkHttpClient): LinkResolution {
        val original = normalizeHttpUrl(inputUrl)
            ?: throw LinkResolutionException("URL SFL tidak valid.")
        if (!isSflHost(original)) throw LinkResolutionException("Handler SFL hanya menerima domain sfl.gl.")

        val entry = executeGet(client, original, setOf(SFL_HOST, "www.$SFL_HOST"))
        if (entry.code == 403 || entry.code == 429) {
            throw LinkResolutionException("SFL/Cloudflare menolak koneksi langsung (HTTP ${entry.code}). TLS atau sesi browser mungkin diwajibkan; resolver tidak menggunakan proxy pihak ketiga.")
        }
        if (entry.code !in 200..299) throw LinkResolutionException("Halaman awal SFL gagal dibuka (HTTP ${entry.code}).")
        val form = parseEntryForm(entry.body, entry.url)
            ?: throw LinkResolutionException("Form redirect SFL tidak ditemukan atau formatnya berubah.")

        val actionUrl = form.action.toHttpUrlOrNull()
            ?: throw LinkResolutionException("Alamat form SFL tidak valid.")
        val redirectUrl = actionUrl.newBuilder()
            .addQueryParameter("ray_id", form.rayId)
            .addQueryParameter("alias", form.alias)
            .build().toString()
        val redirect = executeGet(client, redirectUrl, setOf(APP_HOST), entry.url, followRedirects = false)
        if (redirect.code !in setOf(301, 302, 303, 307, 308)) {
            throw LinkResolutionException("Backend SFL tidak mengembalikan redirect artikel (HTTP ${redirect.code}).")
        }
        val articleLocation = redirect.headers["Location"]
            ?: throw LinkResolutionException("Backend SFL tidak memberikan alamat artikel.")
        val articleUrl = normalizeHttpUrl(runCatching { URI(redirect.url).resolve(articleLocation).toString() }.getOrNull().orEmpty())
            ?: throw LinkResolutionException("Alamat artikel SFL tidak valid.")
        if (!isAppHost(articleUrl)) throw LinkResolutionException("Redirect artikel SFL menuju host yang tidak diizinkan.")
        val article = executeGet(client, articleUrl, setOf(APP_HOST), redirect.url)
        if (article.code !in 200..299) throw LinkResolutionException("Halaman artikel SFL gagal dibuka (HTTP ${article.code}).")

        val session = postJson(client, "/api/session", article.url, JSONObject())
        val captcha = if (session.has("captcha") && !session.isNull("captcha")) session.optString("captcha") else ""
        if (captcha.isNotBlank() && !captcha.equals("none", true)) {
            throw LinkResolutionException("SFL meminta CAPTCHA ($captcha). Resolver tidak melewati atau menyelesaikan CAPTCHA.")
        }
        if (session.optBoolean("passcode", false)) {
            throw LinkResolutionException("SFL meminta passcode. Masukkan melalui halaman resmi SFL di browser.")
        }
        val step = session.optInt("step", 1)
        if (step !in 1..20) throw LinkResolutionException("SFL mengembalikan tahap verifikasi yang tidak dikenal.")
        delay(if (step == 1) 10_000L else 3_000L)

        val verify = postJson(
            client, "/api/verify", article.url,
            JSONObject().put("_a", true).put("captcha", JSONObject.NULL).put("passcode", JSONObject.NULL),
            idempotencyKey = true
        )
        val verifyMessage = verify.optString("message", "respons tidak dikenal")
        if (!verifyMessage.equals("OK", true)) {
            throw LinkResolutionException("Verifikasi SFL belum berhasil: $verifyMessage.")
        }

        val go = postJson(
            client, "/api/go", article.url,
            JSONObject().put("key", form.alias).put("size", 0).put("_dvc", "desktop"),
            idempotencyKey = true
        )
        val readyUrl = normalizeHttpUrl(go.optString("url"))
            ?: throw LinkResolutionException("API SFL tidak memberikan URL halaman tujuan sementara.")
        if (!isSflHost(readyUrl) || !runCatching { URI(readyUrl).rawPath.startsWith("/ready/go") }.getOrDefault(false)) {
            throw LinkResolutionException("API SFL mengembalikan URL halaman sementara yang tidak dikenal.")
        }
        val ready = executeGet(client, readyUrl, setOf(SFL_HOST, "www.$SFL_HOST"), article.url)
        if (ready.code !in 200..299) throw LinkResolutionException("Halaman akhir SFL gagal dibuka (HTTP ${ready.code}).")
        val destination = extractReadyTarget(ready.body, ready.url)
            ?: throw LinkResolutionException("Halaman akhir SFL belum memuat URL tujuan statis. Tidak ada skrip yang dijalankan.")
        if (destination == original || destination == ready.url) {
            throw LinkResolutionException("SFL belum memberikan URL tujuan yang berbeda dari tautan awal.")
        }
        return LinkResolution(
            original, destination, 4,
            "SFL • Alur API selesai; tujuan diekstrak dari halaman ready. CAPTCHA tidak dilewati.",
            "SFL"
        )
    }
}
