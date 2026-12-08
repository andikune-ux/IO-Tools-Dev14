package dev.andikune.iottools.tools.terabox

import java.net.URLEncoder
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeraBoxFastDownloadTest {
    private val manifest = "https://play.terafile.workers.dev/U2FsdGVkX1%2Btoken%2Fvalue.vdo"

    private fun fastDlLink(encodedData: String, fileName: String? = null): String {
        val builder = StringBuilder("https://fastdl.teradownloader.com/")
            .append("?data=")
            .append(URLEncoder.encode(encodedData, "UTF-8"))
        if (fileName != null) {
            builder.append("&filename=").append(URLEncoder.encode(fileName, "UTF-8"))
        }
        return builder.toString()
    }

    @Test fun decodesManifestAndFileName() {
        val data = Base64.getEncoder().encodeToString(manifest.toByteArray())
        val request = TeraBoxFastDownload.decodeFastDlUrl(fastDlLink(data, "clip one.mp4"))
        assertNotNull(request)
        assertEquals(manifest, request!!.manifestUrl)
        assertEquals("clip one.mp4", request.fileName)
    }

    @Test fun decodesUrlSafeBase64() {
        val data = Base64.getEncoder().encodeToString(manifest.toByteArray())
            .replace('+', '-')
            .replace('/', '_')
        val request = TeraBoxFastDownload.decodeFastDlUrl(fastDlLink(data))
        assertNotNull(request)
        assertEquals(manifest, request!!.manifestUrl)
        assertTrue(request.fileName.endsWith(".mp4"))
    }

    @Test fun decodesDoubleEncodedFileName() {
        val data = Base64.getEncoder().encodeToString(manifest.toByteArray())
        val link = "https://fastdl.teradownloader.com/?data=" +
            URLEncoder.encode(data, "UTF-8") +
            "&filename=my%2520video%2520final.mp4"
        val request = TeraBoxFastDownload.decodeFastDlUrl(link)
        assertEquals("my video final.mp4", request?.fileName)
    }

    @Test fun rejectsUntrustedAndMalformedLinks() {
        assertTrue(TeraBoxFastDownload.isFastDlUrl(fastDlLink(Base64.getEncoder().encodeToString(manifest.toByteArray()))))
        assertNull(TeraBoxFastDownload.decodeFastDlUrl("https://fastdl.evil.test/?data=aHR0cHM6Ly9wbGF5LnRlcmFmaWxlLndvcmtlcnMuZGV2L3Rlc3QudmRv"))
        assertNull(TeraBoxFastDownload.decodeFastDlUrl("http://fastdl.teradownloader.com/?data=aHR0cHM6Ly9wbGF5LnRlcmFmaWxlLndvcmtlcnMuZGV2L3Rlc3QudmRv"))
        assertNull(TeraBoxFastDownload.decodeFastDlUrl("https://fastdl.teradownloader.com/?data=not-base64"))
        assertNull(
            TeraBoxFastDownload.decodeFastDlUrl(
                fastDlLink(Base64.getEncoder().encodeToString("https://evil.test/file.vdo".toByteArray()))
            )
        )
        assertNull(
            TeraBoxFastDownload.decodeFastDlUrl(
                fastDlLink(Base64.getEncoder().encodeToString("https://play.terafile.workers.dev/file.mp4".toByteArray()))
            )
        )
    }

    @Test fun parsesMediaPlaylistWithKeysAndSequence() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA-SEQUENCE:7
            #EXTINF:6.0,
            /seg/video-1.ts
            #EXT-X-KEY:METHOD=AES-128,URI="keys/k1.bin",IV=0x0123456789ABCDEF0123456789ABCDEF
            #EXTINF:6.0,
            ../seg/video-2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = TeraBoxFastDownload.parsePlaylist(
            playlist,
            "https://play.terafile.workers.dev/path/manifest.vdo"
        )!!
        assertEquals(2, parsed.segments.size)
        assertEquals("https://play.terafile.workers.dev/seg/video-1.ts", parsed.segments[0].url)
        assertEquals("https://play.terafile.workers.dev/seg/video-2.ts", parsed.segments[1].url)
        assertEquals("https://play.terafile.workers.dev/path/keys/k1.bin", parsed.segments[1].keyUrl)
        assertEquals("0123456789ABCDEF0123456789ABCDEF", parsed.segments[1].ivHex)
        assertEquals(7L, parsed.segments[0].sequence)
        assertEquals(8L, parsed.segments[1].sequence)
        assertNull(parsed.segments[0].keyUrl)
    }

    @Test fun parsesMasterPlaylistVariants() {
        val playlist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720
            https://play.terafile.workers.dev/high/index.m3u8
        """.trimIndent()
        val parsed = TeraBoxFastDownload.parsePlaylist(
            playlist,
            "https://play.terafile.workers.dev/path/master.m3u8"
        )!!
        assertEquals(2, parsed.variants.size)
        assertEquals(
            "https://play.terafile.workers.dev/high/index.m3u8",
            parsed.variants.maxByOrNull { it.bandwidth }?.url
        )
        assertEquals(2400000, parsed.variants.maxOf { it.bandwidth })
    }

    @Test fun rejectsNonPlaylistContent() {
        assertNull(TeraBoxFastDownload.parsePlaylist("""{"error_code":31360}""", manifest))
        assertNull(TeraBoxFastDownload.parsePlaylist("", manifest))
    }

    @Test fun resolvesRootRelativeSegmentUrls() {
        assertEquals(
            "https://play.terafile.workers.dev/abc/seg.ts",
            TeraBoxFastDownload.resolveUrl("https://play.terafile.workers.dev/x/manifest.vdo", "/abc/seg.ts")
        )
    }
}
