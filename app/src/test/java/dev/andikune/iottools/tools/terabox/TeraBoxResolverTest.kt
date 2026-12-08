package dev.andikune.iottools.tools.terabox

import dev.andikune.iottools.tools.common.AppDownloadManager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeraBoxResolverTest {
    @Test fun validatesPublicShareLinks() {
        assertTrue(TeraBoxResolver.isSupportedUrl("https://www.terabox.com/s/1AbCdEf123"))
        assertTrue(TeraBoxResolver.isSupportedUrl("https://1024terabox.com/s/1AbCdEf123"))
        assertTrue(TeraBoxResolver.isSupportedUrl("https://terabox.com/share/link?surl=AbCdEf123"))
        assertFalse(TeraBoxResolver.isSupportedUrl("https://terabox.com.evil.test/s/1AbCdEf123"))
        assertFalse(TeraBoxResolver.isSupportedUrl("ftp://terabox.com/s/1AbCdEf123"))
        assertFalse(TeraBoxResolver.isSupportedUrl("https://example.com/s/AbCdEf123"))
    }
    @Test fun extractsShareCode() {
        assertEquals("AbCdEf123",TeraBoxResolver.extractSurl("https://www.terabox.com/s/1AbCdEf123"))
        assertEquals("AbCdEf123",TeraBoxResolver.extractSurl("https://terabox.com/share/link?surl=AbCdEf123"))
    }
    @Test fun buildsResolverUrl() {
        val url=TeraBoxResolver.buildResolverUrl("https://1024terabox.com/s/1AbCdEf123")
        assertTrue(url.startsWith("https://teradownloader.com/download?l="))
        assertTrue(url.contains("%3A%2F%2F1024terabox.com"))
    }
    @Test fun parsesTrustedDownloadLinksOnly() {
        val json="""{"text":"File name: sample-video.mp4","links":[
          {"href":"https://download.terabox.com/file?id=1","text":"Download","download":""},
          {"href":"https://terabox.com.evil.test/file?id=2","text":"bad","download":""},
          {"href":"https://www.terabox.com/api/shorturlinfo?app_id=1","text":"API","download":""},
          {"href":"https://www.terabox.com/s/1AbCdEf123","text":"Share page","download":""},
          {"href":"http://download.terabox.com/file?id=3","text":"bad","download":""}],"nodes":[],"resources":[],"html":""}"""
        val files=TeraBoxResolver.parseResolverSnapshot(json)
        assertEquals(1,files.size)
        assertEquals("sample-video.mp4",files.single().name)
        assertEquals("https://download.terabox.com/file?id=1",files.single().directUrl)
    }
    @Test fun parsesEmbeddedDirectUrl() {
        val json="""{"text":"","links":[],"nodes":[],"resources":[],"html":"<script>const d='https://dm-data.teraboxlink.com/download/video.mp4';</script>"}"""
        val files=TeraBoxResolver.parseResolverSnapshot(json)
        assertEquals(1,files.size)
        assertEquals("https://dm-data.teraboxlink.com/download/video.mp4",files.single().directUrl)
    }
    @Test fun validatesDirectHostsAndChallengeFlag() {
        assertFalse(TeraBoxResolver.isSafeDirectUrl("http://download.terabox.com/file"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://download.terabox.com.evil.test/file"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://user:pass@download.terabox.com/file"))
        assertTrue(TeraBoxResolver.isSafeDirectUrl("https://download.terabox.com/file"))
        assertTrue(TeraBoxResolver.isSafeDirectUrl("https://dm-data.teraboxlink.com/download/video.mp4"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://www.terabox.com/api/shorturlinfo?app_id=1"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://www.terabox.com/s/1AbCdEf123"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://evil-terabox.com/download/file"))
        assertTrue(TeraBoxResolver.isCloudflareChallenge("""{"challenge":true}"""))
        assertFalse(TeraBoxResolver.isCloudflareChallenge("""{"challenge":false}"""))
    }
    @Test fun classifiesPopupFlowAndAdHosts() {
        assertTrue(TeraBoxResolver.isAllowedFlowHost("teradownloader.com"))
        assertTrue(TeraBoxResolver.isAllowedFlowHost("fastdl.teradownloader.com"))
        assertTrue(TeraBoxResolver.isAllowedFlowHost("play.terafile.workers.dev"))
        assertTrue(TeraBoxResolver.isAllowedFlowHost("challenges.cloudflare.com"))
        assertTrue(TeraBoxResolver.isAllowedFlowHost("www.terabox.com"))
        assertFalse(TeraBoxResolver.isAllowedFlowHost("play.google.com"))
        assertFalse(TeraBoxResolver.isAllowedFlowHost("evil-teradownloader.com"))
        assertTrue(TeraBoxResolver.isBlockedAdHost("play.google.com"))
        assertTrue(TeraBoxResolver.isBlockedAdHost("ads.doubleclick.net"))
        assertTrue(TeraBoxResolver.isBlockedAdUrl("market://details?id=com.terabox.app"))
        assertTrue(TeraBoxResolver.isBlockedAdUrl("intent://download/#Intent;scheme=https;end"))
        assertTrue(TeraBoxResolver.isBlockedAdUrl("https://play.google.com/store/apps/details?id=com.terabox.app"))
        assertFalse(TeraBoxResolver.isBlockedAdUrl("https://teradownloader.com/id"))
        assertFalse(TeraBoxResolver.isBlockedAdUrl("https://fastdl.teradownloader.com/?data=abc"))
        assertTrue(TeraBoxResolver.looksLikeHumanVerification("Just a moment... checking your browser"))
        assertFalse(TeraBoxResolver.looksLikeHumanVerification("Download ready"))
    }
    @Test fun doesNotExposeEncryptedFastDownloadIntermediateAsMedia() {
        val fastUrl = "https://fastdl.teradownloader.com/?data=aHR0cHM6Ly9wbGF5LnRlcmFmaWxlLndvcmtlcnMuZGV2L1UyRnNkR1ZrWDE5cG9RcXhIeEdSNHZXbiUyNTJGMjlwU080MXZ1S3NUWURWSXJiQlVBNXI2Tzg1bmpha2ZiTnQydlhUR0wwJTI1MkZqaU5mVUhpR3JkUGMzZXBlaVNIcWVGaUVBdXdjUWFTZno0M2JHY3VLc2NSNjRIcDd2SnFNMTU1MEhSVnAudmRv&filename=tiktokers%2520blnder.mp4"
        val json = org.json.JSONObject().put("location", fastUrl).put("text", "Finished Downloading")
            .put("links", org.json.JSONArray()).put("nodes", org.json.JSONArray())
            .put("resources", org.json.JSONArray()).put("html", "").toString()
        assertTrue(TeraBoxResolver.parseResolverSnapshot(json).isEmpty())
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://play.terafile.workers.dev/file.vdo"))
        assertFalse(TeraBoxResolver.isSafeDirectUrl("https://evil.workers.dev/file.vdo"))
    }

    @Test fun rejectsHtmlResponsesMasqueradingAsMedia() {
        val html = "<!doctype html><html><head><title>Verify</title></head></html>".toByteArray()
        val mp4 = ByteArray(16).also {
            it[4] = 'f'.code.toByte()
            it[5] = 't'.code.toByte()
            it[6] = 'y'.code.toByte()
            it[7] = 'p'.code.toByte()
            it[8] = 'i'.code.toByte()
            it[9] = 's'.code.toByte()
            it[10] = 'o'.code.toByte()
            it[11] = 'm'.code.toByte()
        }
        assertTrue(AppDownloadManager.isHtmlPayload("text/html; charset=UTF-8", mp4))
        assertTrue(AppDownloadManager.isHtmlPayload("application/octet-stream", html))
        assertFalse(AppDownloadManager.isHtmlPayload("video/mp4", mp4))
        assertTrue(AppDownloadManager.matchesFileSignature("video/mp4", mp4))
    }

}
