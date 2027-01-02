package dev.andikune.iottools.tools.linkbypass

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString.Companion.decodeBase64
import java.net.IDN
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit

internal const val MAX_REDIRECTS = 10
internal const val MAX_RESPONSE_BYTES = 512 * 1024
data class LinkResolution(val originalUrl: String, val destinationUrl: String, val redirectsFollowed: Int, val detail: String, val providerName: String = "Unknown")
class LinkResolutionException(message: String) : Exception(message)

internal fun normalizeHttpUrl(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || value.length > 8192 || value.any { it.isISOControl() || it.isWhitespace() }) return null
    if (listOf("javascript:", "file:", "intent:", "content:").any { value.startsWith(it, true) }) return null
    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
    if (scheme !in setOf("http", "https") || uri.rawUserInfo != null) return null
    val rawHost = uri.host?.removePrefix("[")?.removeSuffix("]") ?: return null
    val host = if (rawHost.contains(':')) rawHost.lowercase(Locale.ROOT) else
        runCatching { IDN.toASCII(rawHost, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT) }.getOrNull() ?: return null
    if (host.isBlank() || host.length > 253 || (uri.port != -1 && uri.port !in setOf(80, 443))) return null
    // IP literals bypass OkHttp's DNS callback, so validate them before constructing a request.
    if (host.contains(':') || host.matches(Regex("[0-9.]+"))) {
        val literal = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return null
        if (!isPublicDestinationAddress(literal)) return null
    }
    val authorityHost = if (host.contains(':')) "[$host]" else host
    val port = if (uri.port == -1 || (scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443)) "" else ":${uri.port}"
    val path = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
    return URI("$scheme://$authorityHost$port$path" + (uri.rawQuery?.let { "?$it" } ?: "")).toASCIIString()
}

internal fun isPublicDestinationAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address
    if (address is Inet4Address || bytes.size == 4) {
        val a = bytes[0].toInt() and 255
        val b = bytes[1].toInt() and 255
        val c = bytes[2].toInt() and 255
        return when {
            a == 0 || a == 10 || a == 127 || a >= 224 -> false
            a == 100 && b in 64..127 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 168 -> false
            a == 192 && b == 0 -> false
            a == 192 && b == 88 && c == 99 -> false
            a == 198 && b in 18..19 -> false
            a == 198 && b == 51 && c == 100 -> false
            a == 203 && b == 0 && c == 113 -> false
            else -> true
        }
    }
    if (address is Inet6Address || bytes.size == 16) {
        val mapped = bytes.take(10).all { it.toInt() == 0 } &&
            (bytes[10].toInt() and 255) == 255 && (bytes[11].toInt() and 255) == 255
        if (mapped) return isPublicDestinationAddress(InetAddress.getByAddress(bytes.copyOfRange(12, 16)))
        val first = bytes[0].toInt() and 255
        val second = bytes[1].toInt() and 255
        if (first !in 0x20..0x3f) return false
        if (first == 0x20 && second == 0x01) {
            val third = bytes[2].toInt() and 255
            val fourth = bytes[3].toInt() and 255
            if ((third == 0 && fourth <= 1) || (third == 0x0d && fourth == 0xb8)) return false
        }
        return true
    }
    return false
}

internal fun extractRedirectParameter(url: String): String? {
    val uri = runCatching { URI(url) }.getOrNull() ?: return null
    val accepted = setOf("url", "u", "target", "dest", "destination", "redirect", "redirect_url", "redirect_uri", "continue", "next", "out", "link", "to")
    for (part in (uri.rawQuery ?: return null).split("&")) {
        val keyRaw = part.substringBefore("=")
        val key = runCatching { URLDecoder.decode(keyRaw, "UTF-8") }.getOrDefault(keyRaw).lowercase(Locale.ROOT)
        if (key !in accepted) continue
        val raw = part.substringAfter("=", "")
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val candidate = normalizeHttpUrl(decoded) ?: continue
        if (candidate != url) return candidate
    }
    return null
}

private fun metaAttribute(tag: String, name: String): String? {
    val pattern = Regex("(?is)\\b" + Regex.escape(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
    val match = pattern.find(tag) ?: return null
    return (1..3).firstNotNullOfOrNull { index -> match.groups[index]?.value }
}

internal fun extractMetaRefresh(html: String, baseUrl: String): String? {
    if (html.length > MAX_RESPONSE_BYTES) return null
    val tag = Regex("""(?is)<meta\b[^>]*>""").findAll(html).firstOrNull { candidate ->
        metaAttribute(candidate.value, "http-equiv").equals("refresh", ignoreCase = true)
    }?.value ?: return null
    val content = metaAttribute(tag, "content")?.takeIf { it.length in 1..4096 } ?: return null
    val match = Regex("""(?is)(?:^|;)\s*url\s*=\s*(?:"([^"]*)"|'([^']*)'|(.+?))\s*$""").find(content)
        ?: return null
    val target = (1..3).firstNotNullOfOrNull { index -> match.groups[index]?.value?.trim()?.takeIf(String::isNotEmpty) }
        ?: return null
    val resolved = runCatching { URI(baseUrl).resolve(target) }.getOrNull() ?: return null
    // java.net.URI.normalize() preserves leading "/.." segments; browsers clamp
    // relative traversal at the URL root. Normalize path segments explicitly.
    val segments = mutableListOf<String>()
    resolved.rawPath.orEmpty().split("/").forEach { segment ->
        when (segment) {
            "", "." -> Unit
            ".." -> if (segments.isNotEmpty()) segments.removeAt(segments.lastIndex)
            else -> segments.add(segment)
        }
    }
    val normalizedPath = "/" + segments.joinToString("/")
    val trailingSlash = resolved.rawPath.orEmpty().endsWith("/") ||
        resolved.rawPath.orEmpty().endsWith("/.") ||
        resolved.rawPath.orEmpty().endsWith("/..")
    val path = if (trailingSlash && normalizedPath != "/") "$normalizedPath/" else normalizedPath
    val resolvedUrl = buildString {
        append(resolved.scheme).append("://").append(resolved.rawAuthority).append(path)
        resolved.rawQuery?.let { append("?").append(it) }
    }
    return normalizeHttpUrl(resolvedUrl)
}


internal fun detectLinkProvider(url: String): String {
    val host = runCatching { URI(url).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
        .removePrefix("www.")
    // Provider names are informational. Unless a dedicated handler exists below,
    // these hosts use the same safe HTTP redirect and static navigation extraction.
    val providers = listOf(
        "bit.ly" to "Bitly", "tinyurl.com" to "TinyURL", "t.co" to "X/Twitter",
        "is.gd" to "is.gd", "cutt.ly" to "Cuttly", "rebrand.ly" to "Rebrandly",
        "shorturl.at" to "ShortURL", "v.gd" to "V.GD", "linkvertise.com" to "Linkvertise",
        "ouo.io" to "Ouo", "ouo.press" to "Ouo", "exe.io" to "Exe.io",
        "shrinkme.io" to "ShrinkMe", "adf.ly" to "AdFly", "sfl.gl" to "SFL",
        "adshnk.com" to "AdShrink", "adshrink.it" to "AdShrink", "shrink-service.it" to "AdShrink",
        "adfoc.us" to "AdFoc.us",
        "boost.ink" to "Boost.ink", "bst.gg" to "Boost.ink", "bst.wtf" to "Boost.ink",
        "booo.st" to "Boost.ink", "boost.fusedgt.com" to "Boost.ink",
        "thedragonslayer2.github.io" to "Dragon Slayer",
        "empebau.eu" to "Empebau",
        "leasurepartment.xyz" to "Leasurepartment", "letsboost.net" to "LetsBoost",
        "loot-link.com" to "Loot-link", "loot-links.com" to "Loot-link",
        "lootlinks.com" to "Loot-link", "lootdest.org" to "Loot-link",
        "links-loot.com" to "Loot-link", "linksloot.net" to "Loot-link",
        "lootlink.org" to "Loot-link",
        "mboost.me" to "MBoost", "rekonise.com" to "Rekonise", "rkns.link" to "Rekonise",
        "shorte.st" to "Shorte.st", "sh.st" to "Shorte.st",
        "gestyy.com" to "Shorte.st", "destyy.com" to "Shorte.st",
        "social-unlock.com" to "Social Unlock", "socialwolvez.com" to "SocialWolvez",
        "sub1s.com" to "Sub1s", "sub2get.com" to "Sub2Get",
        "subtolink.com" to "SubToLink", "subfinal.com" to "SubFinal",
        "sub2unlock.com" to "Sub2Unlock", "unlocknow.net" to "UnlockNow"
    )
    return providers.firstOrNull { (domain, _) -> host == domain || host.endsWith(".$domain") }
        ?.second ?: if (host.isBlank()) "Unknown" else host
}

/**
 * Reads only static, inline JavaScript navigation hints. It never evaluates scripts,
 * runs page code, submits forms, or attempts to defeat access challenges.
 */
internal fun extractJavascriptRedirect(html: String, baseUrl: String): String? {
    if (html.length > MAX_RESPONSE_BYTES) return null
    val scripts = Regex("""(?is)<script\b[^>]*>(.*?)</script\s*>""")
        .findAll(html).map { it.groupValues[1] }.toList()
    val patterns = listOf(
        Regex("""(?is)(?:window\s*\.\s*)?location\s*\.\s*href\s*=\s*(['"])(.*?)\1"""),
        Regex("""(?is)(?:window\s*\.\s*)?location\s*\.\s*(?:replace|assign)\s*\(\s*(['"])(.*?)\1\s*\)"""),
        Regex("""(?is)(?:window\s*\.\s*)?location\s*=\s*(['"])(.*?)\1"""),
        Regex("""(?is)window\s*\.\s*open\s*\(\s*(['"])(.*?)\1""")
    )
    for (script in scripts) {
        if (script.length > 128 * 1024) continue
        val candidates = patterns.mapNotNull { it.find(script)?.groupValues?.get(2) }
        for (raw in candidates) {
            val decoded = raw.replace("\\/", "/")
            val absolute = runCatching { URI(baseUrl).resolve(decoded).toString() }.getOrNull() ?: continue
            val safe = normalizeHttpUrl(absolute)
            if (safe != null && safe != baseUrl) return safe
        }
        val encoded = Regex("""(?is)atob\s*\(\s*(['"])([A-Za-z0-9_+/\-=]{8,4096})\1\s*\)""")
            .find(script)?.groupValues?.get(2)
        if (encoded != null) {
            val bytes = runCatching {
                val normalized = encoded.replace('-', '+').replace('_', '/')
                normalized.padEnd((normalized.length + 3) / 4 * 4, '=').decodeBase64()?.toByteArray()
            }.getOrNull()
            val decoded = bytes?.toString(StandardCharsets.UTF_8)
            val target = decoded?.let { runCatching { URI(baseUrl).resolve(it).toString() }.getOrNull() }
                ?.let(::normalizeHttpUrl)
            if (target != null && target != baseUrl) return target
        }
    }
    return null
}


/**
 * Extracts only static Ouo navigation hints. It does not submit forms,
 * emulate ad timers, or bypass CAPTCHA/human-verification pages.
 */
internal fun extractOuoStaticTarget(html: String, baseUrl: String): String? {
    if (html.length > MAX_RESPONSE_BYTES) return null
    val metaTags = Regex("""(?is)<meta\b[^>]*>""").findAll(html)
    for (match in metaTags) {
        val tag = match.value
        // Parse the content attribute only. Searching for a standalone "url"
        // attribute can accidentally match url= embedded inside content="...".
        val content = metaAttribute(tag, "content")
        val contentUrl = content?.let {
            val value = Regex("""(?is)(?:^|;)\s*url\s*=\s*(.*?)\s*$""")
                .find(it)?.groupValues?.get(1)?.trim()
                ?.trim('"', '\'')
            value?.takeIf { target -> target.isNotBlank() && target.length <= 4096 }
        }
        val rawTarget = contentUrl ?: continue
        val absolute = runCatching { URI(baseUrl).resolve(rawTarget).toString() }.getOrNull() ?: continue
        normalizeHttpUrl(absolute)?.let { if (it != baseUrl) return it }
    }
    return extractJavascriptRedirect(html, baseUrl)
}


/**
 * AdFly ysmm decoder adapted from KaramelliS/shortlink-bypass (MIT).
 * The decoded value is accepted only after strict HTTP(S) URL normalization.
 */
internal fun decodeAdflyYsmm(token: String): String? {
    val alphabet = "ABCEDFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    if (token.length !in 32..8192 || token.any { it != '=' && alphabet.indexOf(it) < 0 }) return null

    val first = buildString {
        token.forEachIndexed { index, char -> if (index % 2 == 0) append(char) }
    }
    val secondReversed = buildString {
        token.forEachIndexed { index, char -> if (index % 2 == 1) append(char) }
    }.reversed()
    val combined = (first + secondReversed).toCharArray()

    for (index in 0 until combined.lastIndex) {
        val left = alphabet.indexOf(combined[index])
        val right = alphabet.indexOf(combined[index + 1])
        if (left >= 0 && right >= 0) {
            val decodedIndex = left xor right
            if (decodedIndex < alphabet.length) combined[index] = alphabet[decodedIndex]
        }
    }

    val decodedBytes = runCatching {
        String(combined).decodeBase64()?.toByteArray()
    }.getOrNull() ?: return null
    val decoded = decodedBytes.toString(StandardCharsets.UTF_8)
    if (decoded.length <= 16) return null
    return normalizeHttpUrl(decoded.substring(16))
}

internal fun extractAdflyTarget(html: String): String? {
    if (html.length > MAX_RESPONSE_BYTES) return null
    val token = Regex("""(?is)\bvar\s+ysmm\s*=\s*(['"])([A-Za-z0-9_+/=-]{32,8192})\1""")
        .find(html)?.groupValues?.get(2) ?: return null
    return decodeAdflyYsmm(token)
}


internal data class LinkvertiseIdentifier(val userId: String, val slug: String)

internal fun parseLinkvertiseIdentifier(rawUrl: String): LinkvertiseIdentifier? {
    val normalized = normalizeHttpUrl(rawUrl) ?: return null
    val uri = runCatching { URI(normalized) }.getOrNull() ?: return null
    val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("www.") ?: return null
    if (host != "linkvertise.com" && !host.endsWith(".linkvertise.com")) return null
    val parts = uri.path.split("/").filter(String::isNotBlank)
    val segments = if (parts.firstOrNull() == "access") parts.drop(1) else parts
    if (segments.size < 2) return null
    val userId = segments[0]
    val slug = segments[1]
    if (userId.length !in 1..128 || slug.length !in 1..256) return null
    if (listOf(userId, slug).any { it == "." || it == ".." || it.any { c -> c.isISOControl() } }) return null
    return LinkvertiseIdentifier(userId, slug)
}


/** Parse a GraphQL field only when the response is valid and contains no errors. */
private fun linkvertisePayload(json: String, objectName: String, fieldName: String): String? {
    if (json.length > MAX_RESPONSE_BYTES) return null
    val root = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
    if (root.has("errors")) return null
    val value = root.optJSONObject("data")?.optJSONObject(objectName)?.optString(fieldName)
        ?.takeIf { it.isNotBlank() && it != "null" } ?: return null
    return value
}

internal fun parseLinkvertiseAccessToken(json: String): String? =
    linkvertisePayload(json, "getDetailPageContent", "access_token")

internal fun parseLinkvertiseTargetToken(json: String): String? =
    linkvertisePayload(json, "completeDetailPageContent", "TARGET")

internal fun parseLinkvertiseFinalUrl(json: String): String? =
    linkvertisePayload(json, "getDetailPageTarget", "url")?.let(::normalizeHttpUrl)

private class LinkvertiseCookieJar : okhttp3.CookieJar {
    private val cookies = java.util.concurrent.ConcurrentHashMap<String, okhttp3.Cookie>()

    override fun saveFromResponse(url: okhttp3.HttpUrl, cookies: List<okhttp3.Cookie>) {
        cookies.forEach { cookie ->
            val key = "${cookie.name}|${cookie.domain}|${cookie.path}"
            if (cookie.expiresAt <= System.currentTimeMillis()) this.cookies.remove(key)
            else this.cookies[key] = cookie
        }
    }

    override fun loadForRequest(url: okhttp3.HttpUrl): List<okhttp3.Cookie> {
        val now = System.currentTimeMillis()
        val result = mutableListOf<okhttp3.Cookie>()
        val iterator = cookies.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val cookie = entry.value
            if (cookie.expiresAt <= now) {
                cookies.remove(entry.key, cookie)
            } else if (cookie.matches(url)) {
                result += cookie
            }
        }
        return result
    }
}

private fun postLinkvertiseGraphQl(
    client: OkHttpClient,
    operationName: String,
    query: String,
    variables: org.json.JSONObject
): String? {
    val payload = org.json.JSONObject()
        .put("operationName", operationName)
        .put("query", query)
        .put("variables", variables)
    val body = payload.toString().toRequestBody(
        "application/json; charset=utf-8".toMediaType()
    )
    val request = Request.Builder()
        .url("https://publisher.linkvertise.com/graphql")
        .header("User-Agent", "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 Chrome/120.0.0.0 Mobile Safari/537.36 IO-Tools/1.4")
        .header("Accept", "application/json")
        .header("Origin", "https://linkvertise.com")
        .header("Referer", "https://linkvertise.com/")
        .post(body)
        .build()
    return try {
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw LinkResolutionException("GraphQL Linkvertise menolak permintaan (HTTP ${response.code}).")
            }
            val responseBody = response.body
                ?: throw LinkResolutionException("Respons GraphQL Linkvertise kosong.")
            if (responseBody.contentLength() > MAX_RESPONSE_BYTES) {
                throw LinkResolutionException("Respons GraphQL Linkvertise terlalu besar.")
            }
            val source = responseBody.source()
            val buffer = okio.Buffer()
            while (buffer.size < MAX_RESPONSE_BYTES &&
                source.read(buffer, minOf(8192L, MAX_RESPONSE_BYTES - buffer.size)) != -1L
            ) { }
            if (!source.exhausted()) {
                throw LinkResolutionException("Respons GraphQL Linkvertise melebihi batas ukuran.")
            }
            buffer.readString(StandardCharsets.UTF_8)
        }
    } catch (error: LinkResolutionException) {
        throw error
    } catch (error: Exception) {
        throw LinkResolutionException("Gagal meminta data Linkvertise: ${error.message ?: error.javaClass.simpleName}")
    }
}

private fun resolveLinkvertiseDestination(
    client: OkHttpClient,
    originalUrl: String,
    identifier: LinkvertiseIdentifier
): String {
    val identification = org.json.JSONObject()
        .put("userIdAndUrl", org.json.JSONObject()
            .put("user_id", identifier.userId)
            .put("url", identifier.slug))

    val detailQuery = "mutation getDetailPageContent(\$a:PublicLinkIdentificationInput!,\$o:String,\$ad:CustomAdOfferProviderAdditionalData!){getDetailPageContent(linkIdentificationInput:\$a,origin:\$o,additional_data:\$ad){access_token}}"
    val detailVariables = org.json.JSONObject()
        .put("linkIdentificationInput", identification)
        .put("origin", "sharing")
        .put("additional_data", org.json.JSONObject()
            .put("taboola", org.json.JSONObject()
                .put("user_id", "fallbackUserId")
                .put("url", originalUrl)))
    val accessToken = postLinkvertiseGraphQl(
        client, "getDetailPageContent", detailQuery, detailVariables
    )?.let(::parseLinkvertiseAccessToken)
        ?: throw LinkResolutionException("Linkvertise tidak memberikan access token yang valid.")

    val completeQuery = "mutation completeDetailPageContent(\$a:PublicLinkIdentificationInput!,\$c:CompleteDetailPageContentInput!){completeDetailPageContent(linkIdentificationInput:\$a,completeDetailPageContentInput:\$c){TARGET}}"
    val completeVariables = org.json.JSONObject()
        .put("linkIdentificationInput", identification)
        .put("completeDetailPageContentInput", org.json.JSONObject().put("access_token", accessToken))
    val targetToken = postLinkvertiseGraphQl(
        client, "completeDetailPageContent", completeQuery, completeVariables
    )?.let(::parseLinkvertiseTargetToken)
        ?: throw LinkResolutionException("Linkvertise gagal menyelesaikan halaman detail.")

    val targetQuery = "mutation getDetailPageTarget(\$a:PublicLinkIdentificationInput!,\$t:String!){getDetailPageTarget(linkIdentificationInput:\$a,token:\$t){url}}"
    val targetVariables = org.json.JSONObject()
        .put("linkIdentificationInput", identification)
        .put("token", targetToken)
    return postLinkvertiseGraphQl(
        client, "getDetailPageTarget", targetQuery, targetVariables
    )?.let(::parseLinkvertiseFinalUrl)
        ?: throw LinkResolutionException("Linkvertise tidak mengembalikan URL tujuan HTTP/HTTPS yang valid.")
}

class LinkBypassResolver {
    suspend fun resolve(input: String): LinkResolution {
        val original = normalizeHttpUrl(input)
            ?: throw LinkResolutionException("URL tidak valid. Gunakan tautan HTTP atau HTTPS yang lengkap.")
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (addresses.isEmpty() || addresses.any { !isPublicDestinationAddress(it) }) {
                    throw java.net.UnknownHostException("Host mengarah ke IP privat, lokal, atau jaringan khusus.")
                }
                return addresses
            }
        }
        val client = OkHttpClient.Builder().dns(dns).cookieJar(LinkvertiseCookieJar()).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS).build()
        if (detectLinkProvider(original) == "SFL") {
            return SflLinkBypassHandler.resolve(original, client)
        }
        val visited = linkedSetOf<String>()
        var linkvertiseChecked = false
        var current = original
        var hops = 0
        while (true) {
            if (!visited.add(current)) throw LinkResolutionException("Loop redirect terdeteksi. Proses dihentikan.")
            if (!linkvertiseChecked && detectLinkProvider(original) == "Linkvertise") {
                linkvertiseChecked = true
                val identifier = parseLinkvertiseIdentifier(current)
                    ?: throw LinkResolutionException("Format tautan Linkvertise tidak dikenali.")
                current = resolveLinkvertiseDestination(client, original, identifier)
                hops++
                if (hops > MAX_REDIRECTS) throw LinkResolutionException("Melebihi batas $MAX_REDIRECTS redirect.")
                continue
            }
            val parameterTarget = extractRedirectParameter(current)
            if (parameterTarget != null) {
                current = parameterTarget
                hops++
                if (hops > MAX_REDIRECTS) throw LinkResolutionException("Melebihi batas $MAX_REDIRECTS redirect.")
                continue
            }
            val request = Request.Builder().url(current)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 12; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("Upgrade-Insecure-Requests", "1")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "none")
                .header("Range", "bytes=0-${MAX_RESPONSE_BYTES - 1}").get().build()
            val response = try {
                client.newCall(request).execute()
            } catch (error: Exception) {
                throw LinkResolutionException("Gagal mengakses tautan: ${error.message ?: error.javaClass.simpleName}")
            }
            response.use { result ->
                if (result.code in setOf(301, 302, 303, 307, 308)) {
                    val location = result.header("Location")
                        ?: throw LinkResolutionException("Server memberi redirect tanpa alamat tujuan.")
                    current = normalizeHttpUrl(runCatching { URI(current).resolve(location).toString() }.getOrNull().orEmpty())
                        ?: throw LinkResolutionException("Redirect menuju URL atau skema yang tidak diizinkan.")
                    hops++
                    if (hops > MAX_REDIRECTS) throw LinkResolutionException("Melebihi batas $MAX_REDIRECTS redirect.")
                    continue
                }
                if (result.code == 404 || result.code == 410) throw LinkResolutionException("Tautan tidak ditemukan atau sudah kedaluwarsa (HTTP ${result.code}).")
                if (result.code !in 200..299) {
                    val rejectingHost = runCatching { URI(current).host }.getOrNull() ?: "host tidak diketahui"
                    throw LinkResolutionException(
                        "$rejectingHost menolak request resolver (HTTP ${result.code}). " +
                            "Coba buka tautan di browser; situs mungkin memerlukan sesi browser atau verifikasi."
                    )
                }
                val type = result.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                if (type.contains("html") || type.contains("xhtml") || type.isBlank()) {
                    val body = result.body
                    if (body != null) {
                        if (body.contentLength() > MAX_RESPONSE_BYTES) throw LinkResolutionException("Halaman terlalu besar untuk diperiksa dengan aman.")
                        val source = body.source()
                        val buffer = okio.Buffer()
                        while (buffer.size < MAX_RESPONSE_BYTES && source.read(buffer, minOf(8192L, MAX_RESPONSE_BYTES - buffer.size)) != -1L) { }
                        if (!source.exhausted()) throw LinkResolutionException("Halaman melebihi batas $MAX_RESPONSE_BYTES byte.")
                        val html = buffer.readString(StandardCharsets.UTF_8)
                        val provider = detectLinkProvider(original)
                        val providerTarget = when (provider) {
                            "AdFly" -> extractAdflyTarget(html)
                            "Ouo" -> extractOuoStaticTarget(html, current)
                            else -> null
                        }
                        val metaTarget = providerTarget ?: extractMetaRefresh(html, current)
                        val scriptTarget = if (metaTarget == null) extractJavascriptRedirect(html, current) else null
                        val extractedTarget = metaTarget ?: scriptTarget
                        if (extractedTarget != null) {
                            current = extractedTarget
                            hops++
                            if (hops > MAX_REDIRECTS) throw LinkResolutionException("Melebihi batas $MAX_REDIRECTS redirect.")
                            continue
                        }
                    }
                }
                return LinkResolution(
                    original, current, hops,
                    "Provider: ${detectLinkProvider(original)} • Redirect diperiksa: $hops",
                    detectLinkProvider(original)
                )
            }
        }
    }
}
