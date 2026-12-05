package dev.andikune.iottools.tools.terabox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeraBoxResolverTest {
    @Test
    fun extractsShareIdsFromPathAndQueryForms() {
        assertEquals("AbCdEf123", TeraBoxResolver.extractSurl("https://www.terabox.com/s/1AbCdEf123"))
        assertEquals("AbCdEf123", TeraBoxResolver.extractSurl("https://terabox.com/share/link?surl=AbCdEf123"))
        assertNull(TeraBoxResolver.extractSurl("https://example.com/s/AbCdEf123"))
        assertNull(TeraBoxResolver.extractSurl("https://terabox.com/s/ab"))
    }

    @Test
    fun validatesSupportedShareHosts() {
        assertTrue(TeraBoxResolver.isSupportedUrl("https://www.terabox.com/s/1AbCdEf123"))
        assertTrue(TeraBoxResolver.isSupportedUrl("https://1024terabox.com/s/1AbCdEf123"))
        assertFalse(TeraBoxResolver.isSupportedUrl("https://terabox.com.evil.test/s/1AbCdEf123"))
        assertFalse(TeraBoxResolver.isSupportedUrl("ftp://terabox.com/s/1AbCdEf123"))
    }

    @Test
    fun buildsAnyDownSharePageAndDirectInfoEndpoint() {
        val infoUrl = TeraBoxResolver.shareInfoUrl("AbCdEf123", "abcdef0123456789")

        assertTrue(infoUrl.startsWith("https://www.terabox.com/api/shorturlinfo?"))
        assertTrue(infoUrl.contains("app_id=250528"))
        assertTrue(infoUrl.contains("jsToken=abcdef0123456789"))
        assertTrue(infoUrl.contains("shorturl=AbCdEf123"))
        assertTrue(infoUrl.contains("root=1"))

        assertEquals(
            "https://www.terabox.com/wap/share/filelist?surl=AbCdEf123",
            TeraBoxResolver.sharePageUrl("AbCdEf123")
        )
    }

    @Test
    fun buildsFallbackShareListEndpoints() {
        val defaultUrl = TeraBoxResolver.shareListUrl("AbCdEf123", "abcdef0123456789")
        val mirrorUrl = TeraBoxResolver.shareListUrl(
            "AbCdEf123",
            "abcdef0123456789",
            "www.1024tera.com"
        )

        assertTrue(defaultUrl.startsWith("https://www.terabox.com/share/list?"))
        assertTrue(defaultUrl.contains("app_id=250528"))
        assertTrue(defaultUrl.contains("jsToken=abcdef0123456789"))
        assertTrue(defaultUrl.contains("shorturl=AbCdEf123"))
        assertTrue(defaultUrl.contains("root=1"))
        assertTrue(mirrorUrl.startsWith("https://www.1024tera.com/share/list?"))
    }

    @Test
    fun extractsTokenFromKnownPageVariants() {
        assertEquals("abcdef0123456789abcdef", TeraBoxResolver.extractJsToken("""<script>var x={"jsToken":"abcdef0123456789abcdef"};</script>"""))
        assertEquals("abcdef0123456789abcdef", TeraBoxResolver.extractJsToken("jsToken%22%3A%22abcdef0123456789abcdef%22"))
        assertNull(TeraBoxResolver.extractJsToken("<html>no token</html>"))
    }

    @Test
    fun parsesOnlyDirectFilesAndSkipsDirectories() {
        val json = """{"errno":0,"list":[
            {"isdir":1,"server_filename":"folder","size":0},
            {"isdir":0,"server_filename":"clip.mp4","size":10485760,"dlink":"https://download.terabox.com/file?id=1","thumbs":{"url3":"https://img.terabox.com/thumb.jpg"}},
            {"isdir":0,"server_filename":"photo.jpg","size":2048,"dlink":"https://download.terabox.com/file?id=2"}
        ]}"""
        val files = TeraBoxResolver.parseShareInfo(json)
        assertEquals(2, files.size)
        assertEquals("clip.mp4", files[0].name)
        assertEquals(10485760L, files[0].sizeBytes)
        assertEquals("https://img.terabox.com/thumb.jpg", files[0].thumbnailUrl)
        assertEquals("jpg", files[1].extension)
    }

    @Test
    fun rejectsUnsafeDirectUrls() {
        assertFalse(TeraBoxResolver.isSafeDirectUrl("http://download.terabox.com/file"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://download.terabox.com.evil.test/file"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://user:pass@download.terabox.com/file"))
        assertTrue(TeraBoxResolver.isSafeDirectUrl("https://download.terabox.com/file"))
        assertTrue(TeraBoxResolver.isSafeDirectUrl("https://dm-data.teraboxlink.com/download/file"))
        assertTrue(TeraBoxResolver.isSafeDirectUrl("https://download.1024tera.com/file"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://evil-example.com/file"))
    }
}
