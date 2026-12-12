package dev.andikune.iottools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun comparesRunNumberAsPartOfVersion() {
        assertEquals(1, UpdateChecker.compareVersions("1.4.0-681", "1.4.0-680"))
        assertEquals(0, UpdateChecker.compareVersions("v1.4.0-680", "1.4.0-680"))
        assertEquals(-1, UpdateChecker.compareVersions("1.4.0-9", "1.4.0-10"))
    }

    @Test
    fun selectsHighestPublishedVersionInsteadOfFirstReleaseEntry() {
        val releases = listOf(
            UpdateChecker.PublishedReleaseVersion("v1.4.0-681", draft = false),
            UpdateChecker.PublishedReleaseVersion("v1.4.0-683", draft = false),
            UpdateChecker.PublishedReleaseVersion("v1.4.0-999", draft = true),
            UpdateChecker.PublishedReleaseVersion("v1.5.0-1000", draft = false, prerelease = true),
            UpdateChecker.PublishedReleaseVersion("notes-only", draft = false),
            UpdateChecker.PublishedReleaseVersion("v1.4.0-682", draft = false)
        )

        assertEquals("v1.4.0-683", UpdateChecker.selectLatestPublishedVersion(releases))
    }

    @Test
    fun returnsNullWhenThereIsNoValidPublishedRelease() {
        val releases = listOf(
            UpdateChecker.PublishedReleaseVersion("v1.4.0-999", draft = true),
            UpdateChecker.PublishedReleaseVersion("not-a-version", draft = false)
        )

        assertNull(UpdateChecker.selectLatestPublishedVersion(releases))
    }

    @Test
    fun atomFeedFallbackFindsLatestPublishedReleaseAndItsApk() {
        val xml = """
            <feed>
              <entry>
                <title>Release v1.4.0-960</title>
                <link rel="alternate" href="https://github.com/andikune-ux/IO-Tools-Dev14/releases/tag/v1.4.0-960"/>
                <content type="html">Rilis lama</content>
              </entry>
              <entry>
                <title>Release v1.4.0-962</title>
                <link rel="alternate" href="https://github.com/andikune-ux/IO-Tools-Dev14/releases/tag/v1.4.0-962"/>
                <content type="html">Perbaikan terbaru</content>
              </entry>
            </feed>
        """.trimIndent()
        val result = UpdateChecker.parseReleaseAtom(xml, "1.4.0-960")
        assertEquals("1.4.0-962", result?.latestVersion)
        assertEquals(true, result?.updateAvailable)
        assertEquals(
            "https://github.com/andikune-ux/IO-Tools-Dev14/releases/download/v1.4.0-962/iD-Tools-Dev14-Release.apk",
            result?.apkDownloadUrl
        )
        assertEquals("Perbaikan terbaru", result?.releaseNotes)
    }

    @Test
    fun atomFeedFallbackRejectsUntrustedReleaseEntries() {
        val xml = """
            <feed>
              <entry>
                <title>Release v1.4.0-962</title>
                <link rel="alternate" href="https://example.com/releases/tag/v1.4.0-962"/>
              </entry>
            </feed>
        """.trimIndent()
        assertNull(UpdateChecker.parseReleaseAtom(xml, "1.4.0-960"))
    }

    @Test
    fun fallbackReleasePageFindsLatestVersionAndTrustedApkWhenApiIsUnavailable() {
        val html = """<a href="/andikune-ux/IO-Tools-Dev14/releases/download/v1.4.0-962/iD-Tools-Dev14-Release.apk">APK</a>"""
        val result = UpdateChecker.parseReleasePage(
            html,
            "https://github.com/andikune-ux/IO-Tools-Dev14/releases/tag/v1.4.0-962",
            "1.4.0-960"
        )
        assertEquals("1.4.0-962", result?.latestVersion)
        assertEquals(true, result?.updateAvailable)
        assertEquals(
            "https://github.com/andikune-ux/IO-Tools-Dev14/releases/download/v1.4.0-962/iD-Tools-Dev14-Release.apk",
            result?.apkDownloadUrl
        )
    }

    @Test
    fun fallbackReleasePageRejectsUntrustedApkLinks() {
        val html = """<a href="https://example.com/file.apk">APK</a>"""
        assertNull(
            UpdateChecker.parseReleasePage(
                html,
                "https://github.com/andikune-ux/IO-Tools-Dev14/releases/tag/v1.4.0-962",
                "1.4.0-960"
            )
        )
    }

    @Test
    fun fallbackReleasePageDoesNotOfferApkWhenAlreadyCurrent() {
        val html = """<a href="/andikune-ux/IO-Tools-Dev14/releases/download/v1.4.0-962/app.apk">APK</a>"""
        val result = UpdateChecker.parseReleasePage(
            html,
            "https://github.com/andikune-ux/IO-Tools-Dev14/releases/tag/v1.4.0-962",
            "1.4.0-962"
        )
        assertEquals(false, result?.updateAvailable)
        assertNull(result?.apkDownloadUrl)
    }
}
