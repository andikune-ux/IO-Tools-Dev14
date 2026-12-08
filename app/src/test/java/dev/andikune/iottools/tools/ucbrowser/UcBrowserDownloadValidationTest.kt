package dev.andikune.iottools.tools.ucbrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UcBrowserDownloadValidationTest {
    @Test
    fun acceptsOnlyPublicHttpsDownloadUrls() {
        assertEquals(
            "https://example.com/files/video.mp4",
            UcBrowserDownloadService.normalizeDownloadUrl("example.com/files/video.mp4")
        )
        assertNull(UcBrowserDownloadService.normalizeDownloadUrl("http://example.com/file.zip"))
        assertNull(UcBrowserDownloadService.normalizeDownloadUrl("javascript:alert(1)"))
        assertNull(UcBrowserDownloadService.normalizeDownloadUrl("https://user:pass@example.com/file.zip"))
        assertNull(UcBrowserDownloadService.normalizeDownloadUrl("https://localhost/file.zip"))
        assertNull(UcBrowserDownloadService.normalizeDownloadUrl("https://127.0.0.1/file.zip"))
        assertNull(UcBrowserDownloadService.normalizeDownloadUrl("https://192.168.1.10/file.zip"))
        assertNull(UcBrowserDownloadService.normalizeDownloadUrl("https://2130706433/file.zip"))
    }

    @Test
    fun extractsAndSanitizesFileNames() {
        assertEquals(
            "video sample.mp4",
            UcBrowserDownloadService.fileNameFromUrl("https://example.com/files/video%20sample.mp4?token=abc")
        )
        assertEquals("download.bin", UcBrowserDownloadService.fileNameFromUrl("https://example.com/"))
        assertTrue(UcBrowserDownloadService.fileNameFromUrl("https://example.com/a%2Fb.zip").contains("_"))
    }

    @Test
    fun mapsCommonFileExtensionsToMimeTypes() {
        assertEquals("video/mp4", UcBrowserDownloadService.mimeTypeForUrl("https://example.com/a.mp4"))
        assertEquals("application/pdf", UcBrowserDownloadService.mimeTypeForUrl("https://example.com/a.pdf"))
        assertEquals("application/zip", UcBrowserDownloadService.mimeTypeForUrl("https://example.com/a.zip"))
        assertEquals("application/octet-stream", UcBrowserDownloadService.mimeTypeForUrl("https://example.com/a.unknown"))
    }
}
