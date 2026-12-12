package dev.andikune.iottools

import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

internal data class UpdateCheckResult(
    val currentVersion: String,
    val latestVersion: String,
    val updateAvailable: Boolean,
    val releasePageUrl: String,
    val apkDownloadUrl: String?,
    val releaseNotes: String,
    val commitDetails: String
)

internal object UpdateChecker {
    private const val RELEASES_API = "https://api.github.com/repos/andikune-ux/IO-Tools-Dev14/releases?per_page=100"
    private const val RELEASE_PAGE_PATH_PREFIX = "/andikune-ux/IO-Tools-Dev14/releases/tag/"
    private const val RELEASE_ASSET_PATH_PREFIX = "/andikune-ux/IO-Tools-Dev14/releases/download/"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    fun check(currentVersion: String): UpdateCheckResult {
        val apiAttempt = runCatching { checkReleaseApi(currentVersion) }
        apiAttempt.getOrNull()?.let { return it }
        val apiFailure = apiAttempt.exceptionOrNull()
        val atomFallback = runCatching { checkReleaseAtom(currentVersion) }.getOrNull()
        if (atomFallback != null) return atomFallback
        val pageFallback = runCatching { checkReleasePage(currentVersion) }.getOrNull()
        if (pageFallback != null) return pageFallback
        val reason = apiFailure?.message?.takeIf { it.isNotBlank() } ?: "koneksi API gagal"
        error("Pemeriksaan GitHub API gagal ($reason). Feed rilis dan halaman cadangan GitHub juga tidak dapat dibaca. Periksa koneksi lalu coba lagi.")
    }

    private fun checkReleaseApi(currentVersion: String): UpdateCheckResult {
        val request = Request.Builder()
            .url(RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("Cache-Control", "no-cache, no-store, max-age=0")
            .header("Pragma", "no-cache")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("User-Agent", "iD-Tools-Dev14-UpdateChecker")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("GitHub API HTTP ${response.code}")
            val body = response.body?.string()?.takeIf { it.length <= 5_000_000 }
                ?: error("Respons update kosong atau terlalu besar.")
            val releases = JSONArray(body)
            val release = selectLatestPublishedRelease(releases)
                ?: error("Belum ada rilis aplikasi yang dipublikasikan di GitHub.")
            val tag = release.optString("tag_name").trim()
            val latest = tag.removePrefix("v").removePrefix("V")
            if (parseVersion(latest) == null) error("Versi rilis GitHub tidak valid.")
            val releaseUrl = release.optString("html_url")
            if (!isTrustedReleasePage(releaseUrl)) error("Tautan halaman rilis tidak tepercaya.")
            val available = compareVersions(latest, currentVersion) > 0
            val apkUrl = if (available) {
                val assets = release.optJSONArray("assets")
                val apks = (0 until (assets?.length() ?: 0))
                    .mapNotNull { assets?.optJSONObject(it) }
                    .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
                if (apks.size != 1) error("Rilis terbaru tidak memiliki tepat satu file APK.")
                apks.single().optString("browser_download_url")
                    .takeIf(::isTrustedApkUrl) ?: error("Tautan APK tidak tepercaya.")
            } else null
            val bodyText = release.optString("body").trim()
            val publishedTags = (0 until releases.length()).mapNotNull { releases.optJSONObject(it) }
                .filterNot { it.optBoolean("draft", true) }
                .map { it.optString("tag_name").trim() }
                .filter { it != tag && parseVersion(it.removePrefix("v").removePrefix("V")) != null }
            val previousTag = publishedTags.maxWithOrNull { first, second ->
                compareVersions(first.removePrefix("v").removePrefix("V"), second.removePrefix("v").removePrefix("V"))
            }
            val commitDetails = extractSection(bodyText, "Rincian Commit", "Informasi Rilis")
                .ifBlank { fetchCommitDetails(previousTag, tag) }
            val releaseNotes = extractSection(bodyText, "Deskripsi Pembaruan", "Rincian Commit")
                .ifBlank { commitDetails.ifBlank { "Pembaruan versi $latest tersedia. Catatan rilis belum tersedia." } }
            return UpdateCheckResult(currentVersion, latest, available, releaseUrl, apkUrl, releaseNotes, commitDetails)
        }
    }

    private fun checkReleaseAtom(currentVersion: String): UpdateCheckResult? {
        val request = Request.Builder()
            .url("https://github.com/andikune-ux/IO-Tools-Dev14/releases.atom")
            .header("User-Agent", "iD-Tools-Dev14-UpdateChecker")
            .header("Accept", "application/atom+xml,application/xml;q=0.9,*/*;q=0.8")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val xml = response.body?.string()?.takeIf { it.length in 1..2_000_000 } ?: return null
            val atomResult = parseReleaseAtom(xml, currentVersion) ?: return null
            if (!atomResult.updateAvailable) return atomResult
            // Atom confirms the release tag, but never invent an APK URL:
            // verify the actual asset link on that exact GitHub release page.
            val verified = checkReleaseTagPage(atomResult.latestVersion, currentVersion) ?: return null
            if (!verified.updateAvailable || verified.apkDownloadUrl.isNullOrBlank()) return null
            return verified.copy(
                releaseNotes = atomResult.releaseNotes.ifBlank { verified.releaseNotes },
                commitDetails = "Versi ditemukan melalui GitHub Releases Atom Feed; tautan APK diverifikasi dari halaman rilis."
            )
        }
    }

    internal fun parseReleaseAtom(xml: String, currentVersion: String): UpdateCheckResult? {
        val entries = Regex("""(?is)<entry\b[^>]*>(.*?)</entry>""")
            .findAll(xml)
            .mapNotNull { match ->
                val entry = match.groupValues[1]
                val link = Regex("""https://github\.com/andikune-ux/IO-Tools-Dev14/releases/tag/([^"'<>\s&]+)""")
                    .find(entry)?.groupValues?.get(1) ?: return@mapNotNull null
                val tag = link.replace("&amp;", "&")
                val version = tag.removePrefix("v").removePrefix("V")
                if (parseVersion(version) == null) return@mapNotNull null
                val content = Regex("""(?is)<content\b[^>]*>(.*?)</content>""")
                    .find(entry)?.groupValues?.get(1).orEmpty()
                val title = Regex("""(?is)<title\b[^>]*>(.*?)</title>""")
                    .find(entry)?.groupValues?.get(1).orEmpty()
                val notes = (content.ifBlank { title })
                    .replace(Regex("""<[^>]+>"""), " ")
                    .replace("&lt;", "<").replace("&gt;", ">")
                    .replace("&quot;", "\\\"").replace("&#39;", "'").replace("&amp;", "&")
                    .replace(Regex("""\s+"""), " ").trim().take(4000)
                Triple(tag, version, notes)
            }
            .toList()
        val latest = entries.maxWithOrNull { first, second -> compareVersions(first.second, second.second) }
            ?: return null
        val releaseUrl = "https://github.com/andikune-ux/IO-Tools-Dev14/releases/tag/${latest.first}"
        if (!isTrustedReleasePage(releaseUrl)) return null
        val available = compareVersions(latest.second, currentVersion) > 0
        val apkUrl = if (available) {
            "https://github.com/andikune-ux/IO-Tools-Dev14/releases/download/${latest.first}/iD-Tools-Dev14-Release.apk"
                .takeIf(::isTrustedApkUrl) ?: return null
        } else null
        val notes = latest.third.ifBlank {
            "Pembaruan versi ${latest.second} tersedia. Catatan rilis dapat dilihat di halaman GitHub."
        }
        return UpdateCheckResult(
            currentVersion, latest.second, available, releaseUrl, apkUrl, notes,
            "Feed rilis GitHub digunakan sebagai sumber cadangan. Detail commit lengkap tidak tersedia melalui feed."
        )
    }

    private fun checkReleaseTagPage(version: String, currentVersion: String): UpdateCheckResult? {
        val tag = if (version.startsWith("v", true)) version else "v$version"
        val url = "https://github.com/andikune-ux/IO-Tools-Dev14/releases/tag/$tag"
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "iD-Tools-Dev14-UpdateChecker")
            .header("Accept", "text/html")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val finalUrl = response.request.url.toString()
            if (!isTrustedReleasePage(finalUrl)) return null
            val html = response.body?.string()?.takeIf { it.length in 1..5_000_000 } ?: return null
            return parseReleasePage(html, finalUrl, currentVersion)
        }
    }

    private fun checkReleasePage(currentVersion: String): UpdateCheckResult? {
        val request = Request.Builder()
            .url("https://github.com/andikune-ux/IO-Tools-Dev14/releases/latest")
            .header("User-Agent", "iD-Tools-Dev14-UpdateChecker")
            .header("Accept", "text/html")
            .cacheControl(CacheControl.FORCE_NETWORK)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val finalUrl = response.request.url.toString()
            if (!isTrustedReleasePage(finalUrl)) return null
            val html = response.body?.string()?.takeIf { it.length in 1..5_000_000 } ?: return null
            return parseReleasePage(html, finalUrl, currentVersion)
        }
    }

    internal fun parseReleasePage(html: String, finalUrl: String, currentVersion: String): UpdateCheckResult? {
        if (!isTrustedReleasePage(finalUrl)) return null
        val tag = finalUrl.substringAfter(RELEASE_PAGE_PATH_PREFIX).substringBefore('?').substringBefore('#')
        val latest = tag.removePrefix("v").removePrefix("V")
        if (parseVersion(latest) == null) return null
        val available = compareVersions(latest, currentVersion) > 0
        val apkUrl = if (available) {
            val matches = Regex("""href=["']([^"']*/andikune-ux/IO-Tools-Dev14/releases/download/[^"']+?\.apk(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .mapNotNull { match ->
                    val raw = match.groupValues[1].replace("&amp;", "&")
                    val resolved = runCatching { java.net.URL(java.net.URL(finalUrl), raw).toString() }.getOrNull()
                    resolved?.takeIf(::isTrustedApkUrl)
                }.distinct().toList()
            if (matches.size != 1) return null
            matches.single()
        } else null
        val description = Regex("""<meta[^>]+name=["']description["'][^>]+content=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.replace("&quot;", "\"")?.replace("&amp;", "&")?.take(1000).orEmpty()
        val notes = description.ifBlank { "Pembaruan versi $latest tersedia. Catatan rilis dapat dilihat di halaman GitHub." }
        return UpdateCheckResult(
            currentVersion, latest, available, finalUrl, apkUrl, notes,
            "Detail commit tidak tersedia melalui sumber cadangan GitHub."
        )
    }

    internal data class PublishedReleaseVersion(val tagName: String, val draft: Boolean, val prerelease: Boolean = false)

    internal fun selectLatestPublishedVersion(releases: List<PublishedReleaseVersion>): String? =
        releases.asSequence()
            .filterNot { it.draft || it.prerelease }
            .filter { parseVersion(it.tagName.removePrefix("v").removePrefix("V")) != null }
            .maxWithOrNull { first, second ->
                compareVersions(
                    first.tagName.removePrefix("v").removePrefix("V"),
                    second.tagName.removePrefix("v").removePrefix("V")
                )
            }
            ?.tagName

    internal fun selectLatestPublishedRelease(releases: JSONArray): JSONObject? {
        val candidates = (0 until releases.length())
            .mapNotNull { releases.optJSONObject(it) }
        val latestTag = selectLatestPublishedVersion(
            candidates.map {
                PublishedReleaseVersion(
                    tagName = it.optString("tag_name"),
                    draft = it.optBoolean("draft", true),
                    prerelease = it.optBoolean("prerelease", false)
                )
            }
        ) ?: return null
        return candidates.firstOrNull { it.optString("tag_name") == latestTag }
    }

    private fun fetchCommitDetails(previousTag: String?, latestTag: String): String {
        val encodedLatest = URLEncoder.encode(latestTag, "UTF-8").replace("+", "%20")
        val endpoint = if (!previousTag.isNullOrBlank()) {
            val encodedPrevious = URLEncoder.encode(previousTag, "UTF-8").replace("+", "%20")
            "https://api.github.com/repos/andikune-ux/IO-Tools-Dev14/compare/$encodedPrevious...$encodedLatest?per_page=100"
        } else {
            "https://api.github.com/repos/andikune-ux/IO-Tools-Dev14/commits?sha=$encodedLatest&per_page=30"
        }
        val request = Request.Builder()
            .url(endpoint)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "iD-Tools-Dev14-UpdateChecker")
            .build()
        val response = runCatching { client.newCall(request).execute() }.getOrNull() ?: return ""
        return response.use {
            if (!it.isSuccessful) return@use ""
            val payload = it.body?.string()?.takeIf { raw -> raw.length <= 2_000_000 } ?: return@use ""
            var commits: JSONArray? = if (previousTag.isNullOrBlank()) {
                runCatching { JSONArray(payload) }.getOrNull()
            } else {
                runCatching { JSONObject(payload).optJSONArray("commits") }.getOrNull()
            }
            var usedLatestHistoryFallback = false
            if ((commits?.length() ?: 0) == 0 && !previousTag.isNullOrBlank()) {
                val fallbackUrl = "https://api.github.com/repos/andikune-ux/IO-Tools-Dev14/commits?sha=$encodedLatest&per_page=30"
                val fallbackRequest = Request.Builder()
                    .url(fallbackUrl)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "iD-Tools-Dev14-UpdateChecker")
                    .build()
                val fallbackResponse = runCatching { client.newCall(fallbackRequest).execute() }.getOrNull()
                commits = fallbackResponse?.use { fallback ->
                    if (!fallback.isSuccessful) null else {
                        val fallbackBody = fallback.body?.string()?.takeIf { raw -> raw.length <= 2_000_000 }
                        fallbackBody?.let { runCatching { JSONArray(it) }.getOrNull() }
                    }
                }
                usedLatestHistoryFallback = (commits?.length() ?: 0) > 0
            }
            val commitArray = commits ?: return@use ""
            val entries = (0 until minOf(commitArray.length(), 40)).mapNotNull { index ->
                val item = commitArray.optJSONObject(index) ?: return@mapNotNull null
                val commit = item.optJSONObject("commit") ?: return@mapNotNull null
                val message = commit.optString("message").trim()
                if (message.isBlank()) return@mapNotNull null
                val subject = message.lineSequence().firstOrNull().orEmpty().take(240)
                val body = message.lineSequence().drop(1).joinToString("\n").trim().take(700)
                buildString {
                    append("- ")
                    append(item.optString("sha").take(7))
                    append(" — ")
                    append(subject)
                    if (body.isNotBlank()) {
                        append("\n  ")
                        append(body.replace("\n", "\n  "))
                    }
                }
            }
            val heading = if (usedLatestHistoryFallback) {
                "Tidak ada commit baru dibanding rilis sebelumnya. Commit terakhir yang tercatat di GitHub:"
            } else {
                "Riwayat commit diambil otomatis dari GitHub:"
            }
            if (entries.isEmpty()) "" else
                ("$heading\n\n" + entries.joinToString("\n\n")).take(18_000)
        }
    }

    private fun extractSection(body: String, heading: String, nextHeading: String): String {
        val marker = "### $heading"
        val start = body.indexOf(marker)
        if (start < 0) return ""
        val contentStart = body.indexOf('\n', start).let { if (it < 0) body.length else it + 1 }
        val next = body.indexOf("### $nextHeading", contentStart)
        val end = if (next < 0) body.length else next
        return body.substring(contentStart, end).trim()
    }

    internal fun parseVersion(value: String): List<Int>? {
        val parts = Regex("\\d+").findAll(value).mapNotNull { it.value.toIntOrNull() }.toList()
        return parts.takeIf { it.isNotEmpty() && value.any(Char::isDigit) }
    }

    internal fun compareVersions(first: String, second: String): Int {
        val a = parseVersion(first) ?: return -1
        val b = parseVersion(second) ?: return 1
        for (index in 0 until maxOf(a.size, b.size)) {
            val left = a.getOrElse(index) { 0 }
            val right = b.getOrElse(index) { 0 }
            if (left != right) return left.compareTo(right)
        }
        return 0
    }

    private fun isTrustedReleasePage(raw: String): Boolean =
        runCatching { java.net.URL(raw) }.getOrNull()?.let { url ->
            url.protocol == "https" && url.host.equals("github.com", true) &&
                url.path.startsWith(RELEASE_PAGE_PATH_PREFIX)
        } == true

    private fun isTrustedApkUrl(raw: String): Boolean =
        runCatching { java.net.URL(raw) }.getOrNull()?.let { url ->
            url.protocol == "https" && url.host.equals("github.com", true) &&
                url.path.startsWith(RELEASE_ASSET_PATH_PREFIX)
        } == true
}
