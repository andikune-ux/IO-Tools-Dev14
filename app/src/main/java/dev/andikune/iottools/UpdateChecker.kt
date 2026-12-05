package dev.andikune.iottools

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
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
        val request = Request.Builder()
            .url(RELEASES_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "iD-Tools-Dev14-UpdateChecker")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("GitHub merespons HTTP ${response.code}.")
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
                    .takeIf(::isTrustedApkUrl)
                    ?: error("Tautan APK tidak tepercaya.")
            } else null

            val bodyText = release.optString("body").trim()
            val commitDetails = extractSection(bodyText, "Rincian Commit", "Informasi Rilis")
            val releaseNotes = extractSection(bodyText, "Deskripsi Pembaruan", "Rincian Commit")
                .ifBlank {
                    commitDetails.ifBlank {
                        "Pembaruan versi $latest tersedia. Catatan rilis belum diisi pada halaman GitHub untuk versi ini."
                    }
                }
            return UpdateCheckResult(currentVersion, latest, available, releaseUrl, apkUrl, releaseNotes, commitDetails)
        }
    }

    internal data class PublishedReleaseVersion(val tagName: String, val draft: Boolean)

    internal fun selectLatestPublishedVersion(releases: List<PublishedReleaseVersion>): String? =
        releases.asSequence()
            .filterNot { it.draft }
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
                PublishedReleaseVersion(it.optString("tag_name"), it.optBoolean("draft", true))
            }
        ) ?: return null
        return candidates.firstOrNull { it.optString("tag_name") == latestTag }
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
