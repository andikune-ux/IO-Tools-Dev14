package dev.andikune.iottools.tools.instagram
import dev.andikune.iottools.tools.instagram.InstagramDownloaderService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramUrlValidationTest {
    @Test
    fun extractsShortcodeFromSupportedPublicUrlForms() {
        assertEquals("ABC_123", InstagramDownloaderService.extractShortcode("https://www.instagram.com/p/ABC_123/"))
        assertEquals("ABC-123", InstagramDownloaderService.extractShortcode("https://instagram.com/reel/ABC-123/?igsh=abc"))
        assertEquals("ABC123", InstagramDownloaderService.extractShortcode("https://m.instagram.com/tv/ABC123/"))
    }

    @Test
    fun acceptsInstagramShareAndShortLinkInputsForSafeResolution() {
        assertTrue(InstagramDownloaderService.isSupportedInstagramInputUrl("https://www.instagram.com/share/H-fKq9_tG"))
        assertTrue(InstagramDownloaderService.isSupportedInstagramInputUrl("https://instagram.com/share/AbC_123/"))
        assertTrue(InstagramDownloaderService.isSupportedInstagramInputUrl("https://vm.instagram.com/AbC123/"))
        assertTrue(InstagramDownloaderService.isSupportedInstagramInputUrl("https://www.instagr.am/p/ABC123/"))
        assertFalse(InstagramDownloaderService.isSupportedInstagramInputUrl("https://www.instagram.com/share/"))
        assertFalse(InstagramDownloaderService.isSupportedInstagramInputUrl("https://vm.instagram.com/"))
        assertFalse(InstagramDownloaderService.isSupportedInstagramInputUrl("https://instagram.com/share/abc/../../accounts/login/"))
        assertFalse(InstagramDownloaderService.isSupportedInstagramInputUrl("https://instagram.com.evil.example/share/ABC123"))
    }

    @Test
    fun resolvesSharePagePermalinkFromCanonicalOpenGraphAndClientRedirectMetadata() {
        assertEquals(
            "https://www.instagram.com/reel/AbC_123/",
            InstagramDownloaderService.extractResolvedContentUrl(
                """<html><head><link rel="canonical" href="https://www.instagram.com/reel/AbC_123/?igsh=xyz"></head></html>""",
                "https://www.instagram.com/share/H9wDY0gsX"
            )
        )
        assertEquals(
            "https://www.instagram.com/p/XYZ789/",
            InstagramDownloaderService.extractResolvedContentUrl(
                """<meta property="og:url" content="https://www.instagram.com/p/XYZ789/">""",
                "https://www.instagram.com/share/H9wDY0gsX"
            )
        )
        assertEquals(
            "https://www.instagram.com/tv/TV123/",
            InstagramDownloaderService.extractResolvedContentUrl(
                """<script>window.location.href = "https://www.instagram.com/tv/TV123/";</script>""",
                "https://www.instagram.com/share/H9wDY0gsX"
            )
        )
        assertNull(
            InstagramDownloaderService.extractResolvedContentUrl(
                """<link rel="canonical" href="https://evil.example/p/ABC123/">""",
                "https://www.instagram.com/share/H9wDY0gsX"
            )
        )
    }

    @Test
    fun resolvesRelativePermalinkEmbeddedInSharePagePayload() {
        assertEquals(
            "https://www.instagram.com/reel/Rel123/",
            InstagramDownloaderService.extractResolvedContentUrl(
                """<script>window.__data = {"permalink":"/reel/Rel123/"};</script>""",
                "https://www.instagram.com/share/F-uoLXl9i"
            )
        )
    }

    @Test
    fun resolvesSharePermalinkFromReorderedAttributesAndEscapedJson() {
        assertEquals(
            "https://www.instagram.com/reel/Order123/",
            InstagramDownloaderService.extractResolvedContentUrl(
                """<link href="https://www.instagram.com/reel/Order123/?igsh=abc" rel="canonical">""",
                "https://www.instagram.com/share/H9wDY0gsX"
            )
        )
        assertEquals(
            "https://www.instagram.com/p/Json456/",
            InstagramDownloaderService.extractResolvedContentUrl(
                """<script type="application/json">{"data":{"permalink":"\/p\/Json456\/"}}</script>""",
                "https://www.instagram.com/share/H9wDY0gsX"
            )
        )
        assertNull(
            InstagramDownloaderService.extractResolvedContentUrl(
                """<script>{"permalink":"https://evil.example/reel/Bad123/"}</script>""",
                "https://www.instagram.com/share/H9wDY0gsX"
            )
        )
    }

    @Test
    fun extractsModernGraphQlVideoPayload() {
        val html = """<script type="application/json">{"data":{"shortcode_media":{"shortcode":"DftOQHkzeF6","is_video":true,"video_url":"https://scontent.cdninstagram.com/video.mp4","display_url":"https://scontent.cdninstagram.com/preview.jpg"}}}</script>"""
        val result = InstagramDownloaderService.extractPublicMediaObject(html, "0", "DftOQHkzeF6")
        assertNotNull(result)
        assertEquals("DftOQHkzeF6", result?.optString("shortcode"))
    }

    @Test
    fun findsReelObjectUsingVideoResourcesAndThumbnailUrlFields() {
        val html = """<script type="application/json">{"data":{"media":{"code":"REEL789","is_video":true,"video_resources":[{"src":"https://scontent.cdninstagram.com/reel.mp4","width":1080}],"thumbnail_url":"https://scontent.cdninstagram.com/thumb.jpg"}}}</script>"""
        val result = InstagramDownloaderService.extractPublicMediaObject(html, "0", "REEL789")
        assertNotNull(result)
        assertEquals("REEL789", result?.optString("code"))
    }

    @Test
    fun extractsMediaFromPublicJsonScriptsWithoutDataSjsAttribute() {
        val html = """<html><script type="application/json">{"data":{"shortcode_media":{"code":"ABC_123","image_versions2":{"candidates":[{"url":"https://scontent.cdninstagram.com/photo.jpg","width":1080}]}}}}</script></html>"""
        val result = InstagramDownloaderService.extractPublicMediaObject(html, "123456", "ABC_123")
        assertNotNull(result)
        assertEquals("ABC_123", result?.optString("code"))
    }

    @Test
    fun extractsMediaFromJsonWrappedInJavascriptAssignment() {
        val html = """<script>window.__data = {"items":[{"id":"123456","video_versions":[{"url":"https://scontent.cdninstagram.com/video.mp4","width":1080}]}]};</script>"""
        val result = InstagramDownloaderService.extractPublicMediaObject(html, "123456", "OTHER")
        assertNotNull(result)
        assertEquals("123456", result?.optString("id"))
    }

    @Test
    fun rejectsUntrustedInstagramHostsAndMalformedUrls() {
        assertNull(InstagramDownloaderService.extractShortcode("https://instagram.com.evil.example/p/ABC123/"))
        assertNull(InstagramDownloaderService.extractShortcode("https://evil.example/p/ABC123/"))
        assertNull(InstagramDownloaderService.extractShortcode("ftp://instagram.com/p/ABC123/"))
        assertNull(InstagramDownloaderService.extractShortcode("https://instagram.com/accounts/login/"))
    }

    @Test
    fun classifiesVideoAndImageFormatsWithoutTreatingUnknownExtensionsAsPhotos() {
        assertTrue(InstagramDownloaderService.isVideoMediaFormat(null, "mp4"))
        assertTrue(InstagramDownloaderService.isVideoMediaFormat("h264", ""))
        assertFalse(InstagramDownloaderService.isVideoMediaFormat("none", "mp4"))
        assertTrue(InstagramDownloaderService.isImageMediaFormat("jpg"))
        assertTrue(InstagramDownloaderService.isImageMediaFormat("webp"))
        assertFalse(InstagramDownloaderService.isImageMediaFormat(""))
        assertFalse(InstagramDownloaderService.isImageMediaFormat("m3u8"))
    }

    @Test
    fun onlyAcceptsHttpsInstagramMediaCdnUrls() {
        assertTrue(InstagramDownloaderService.isAllowedMediaUrl("https://scontent.cdninstagram.com/media/video.mp4"))
        assertTrue(InstagramDownloaderService.isAllowedMediaUrl("https://video.xx.fbcdn.net/media/video.mp4"))
        assertFalse(InstagramDownloaderService.isAllowedMediaUrl("http://scontent.cdninstagram.com/media/video.mp4"))
        assertFalse(InstagramDownloaderService.isAllowedMediaUrl("https://cdninstagram.com.evil.example/video.mp4"))
        assertFalse(InstagramDownloaderService.isAllowedMediaUrl("https://evil.example/video.mp4"))
        assertFalse(InstagramDownloaderService.isAllowedMediaUrl("https://user:pass@scontent.cdninstagram.com/video.mp4"))
        assertFalse(InstagramDownloaderService.isAllowedMediaUrl("https://scontent..cdninstagram.com/video.mp4"))
        assertFalse(InstagramDownloaderService.isAllowedMediaUrl("https://scontent.cdninstagram.com:8443/video.mp4"))
        assertFalse(InstagramDownloaderService.isAllowedMediaUrl("https://127.0.0.1/video.mp4"))
    }
}
