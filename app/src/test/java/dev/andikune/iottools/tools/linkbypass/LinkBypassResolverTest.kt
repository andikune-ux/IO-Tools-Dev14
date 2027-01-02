package dev.andikune.iottools.tools.linkbypass

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkBypassResolverTest {
    @Test
    fun acceptsOnlySafeHttpAndHttpsUrls() {
        assertEquals("https://example.com/path?q=1", normalizeHttpUrl("https://Example.com/path?q=1"))
        assertEquals("http://example.com/", normalizeHttpUrl("http://example.com"))
        assertNull(normalizeHttpUrl("javascript:alert(1)"))
        assertNull(normalizeHttpUrl("file:///etc/passwd"))
        assertNull(normalizeHttpUrl("https://user:pass@example.com"))
        assertNull(normalizeHttpUrl("ftp://example.com/file"))
        assertNull(normalizeHttpUrl("https://example.com:8443"))
        assertNull(normalizeHttpUrl("https://127.0.0.1/"))
        assertNull(normalizeHttpUrl("http://10.0.0.1/"))
        assertNull(normalizeHttpUrl("http://192.168.1.1/"))
        assertNull(normalizeHttpUrl("http://[::1]/"))
        assertNull(normalizeHttpUrl("http://169.254.169.254/latest/meta-data/"))
    }

    @Test
    fun permitsPublicIpLiterals() {
        assertEquals("https://8.8.8.8/", normalizeHttpUrl("https://8.8.8.8/"))
        assertTrue(isPublicDestinationAddress(InetAddress.getByName("1.1.1.1")))
        assertTrue(isPublicDestinationAddress(InetAddress.getByName("2001:4860:4860::8888")))
    }

    @Test
    fun blocksPrivateReservedAndSpecialAddresses() {
        listOf(
            "0.0.0.0", "10.0.0.1", "100.64.0.1", "127.0.0.1", "169.254.1.1",
            "172.16.0.1", "192.168.1.1", "198.18.0.1", "224.0.0.1",
            "::", "::1", "fc00::1", "fe80::1", "2001:db8::1", "::ffff:127.0.0.1"
        ).forEach { assertFalse("$it must be blocked", isPublicDestinationAddress(InetAddress.getByName(it))) }
    }

    @Test
    fun extractsKnownRedirectQueryParameters() {
        assertEquals(
            "https://destination.example/file",
            extractRedirectParameter("https://short.example/go?url=https%3A%2F%2Fdestination.example%2Ffile")
        )
        assertNull(extractRedirectParameter("https://short.example/go?campaign=spring"))
        assertNull(extractRedirectParameter("https://short.example/go?url=javascript%3Aalert(1)"))
    }

    @Test
    fun followsMetaRefreshTargetsOnlyWhenHttpBased() {
        val html = """<html><head><meta http-equiv="refresh" content="0; url=https://destination.example/final"></head></html>"""
        assertEquals("https://destination.example/final", extractMetaRefresh(html, "https://short.example/start"))
        val reversedAttributes = """<meta content='0; URL="../final"' http-equiv='refresh'>"""
        assertEquals("https://short.example/final", extractMetaRefresh(reversedAttributes, "https://short.example/start"))
        val unsafe = """<meta http-equiv="refresh" content="0; url=javascript:alert(1)">"""
        assertNull(extractMetaRefresh(unsafe, "https://short.example/"))
        assertNull(extractMetaRefresh("<html>no redirect</html>", "https://short.example/"))
    }

    @Test
    fun detectsKnownProvidersAndFallsBackToHost() {
        assertEquals("Bitly", detectLinkProvider("https://bit.ly/abc"))
        assertEquals("Linkvertise", detectLinkProvider("https://publisher.linkvertise.com/abc"))
        assertEquals("SFL", detectLinkProvider("https://sfl.gl/ready/go/abc"))
        assertEquals("SFL", detectLinkProvider("https://www.sfl.gl/ready/go/abc"))
        assertEquals("AdShrink", detectLinkProvider("https://go.adshnk.com/a"))
        assertEquals("AdShrink", detectLinkProvider("https://adshrink.it/a"))
        assertEquals("AdFoc.us", detectLinkProvider("https://adfoc.us/serve/sitelinks"))
        assertEquals("Boost.ink", detectLinkProvider("https://bst.gg/abc"))
        assertEquals("Boost.ink", detectLinkProvider("https://sub.boost.fusedgt.com/abc"))
        assertEquals("Loot-link", detectLinkProvider("https://loot-links.com/s/abc"))
        assertEquals("Rekonise", detectLinkProvider("https://rkns.link/abc"))
        assertEquals("Shorte.st", detectLinkProvider("https://sh.st/abc"))
        assertEquals("Social Unlock", detectLinkProvider("https://social-unlock.com/abc"))
        assertEquals("Sub2Unlock", detectLinkProvider("https://sub2unlock.com/abc"))
        assertEquals("sfl.gl.evil.example", detectLinkProvider("https://sfl.gl.evil.example/abc"))
        assertEquals("adshnk.com.evil.example", detectLinkProvider("https://adshnk.com.evil.example/a"))
        assertEquals("custom.example", detectLinkProvider("https://custom.example/path"))
    }

    @Test
    fun extractsStaticJavascriptRedirectsWithoutExecutingCode() {
        val html = """<html><script>window.location.href = "https://destination.example/final";</script></html>"""
        assertEquals("https://destination.example/final", extractJavascriptRedirect(html, "https://short.example/"))
        val relative = """<script>location.replace("../final");</script>"""
        assertEquals("https://short.example/final", extractJavascriptRedirect(relative, "https://short.example/start/"))
        val unsafe = """<script>location.assign("javascript:alert(1)");</script>"""
        assertNull(extractJavascriptRedirect(unsafe, "https://short.example/"))
        assertNull(extractJavascriptRedirect("<p>no script</p>", "https://short.example/"))
    }


    @Test
    fun decodesAdflyYsmmFixtureAndRejectsUnsafeTargets() {
        val token = "zl/U7C4YK+GE1RlIQkdl+yipaIUpC+HnlJ9xLHac/1mkAzhrVFIgPmO79IzdRbtC"
        assertEquals("https://destination.example/file", decodeAdflyYsmm(token))
        assertNull(decodeAdflyYsmm("not-a-valid-ysmm-token"))
        val unsafeToken = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        assertNull(extractAdflyTarget("""<script>var ysmm = '$unsafeToken';</script>"""))
    }

    @Test
    fun extractsAdflyTokenFromHtmlFixture() {
        val html = """<script>var ysmm = 'zl/U7C4YK+GE1RlIQkdl+yipaIUpC+HnlJ9xLHac/1mkAzhrVFIgPmO79IzdRbtC';</script>"""
        assertEquals("https://destination.example/file", extractAdflyTarget(html))
        assertNull(extractAdflyTarget("<html>no ysmm here</html>"))
    }


    @Test
    fun parsesLinkvertiseIdentifiersWithoutAcceptingLookalikeDomains() {
        assertEquals(LinkvertiseIdentifier("12345", "abc-def"), parseLinkvertiseIdentifier("https://linkvertise.com/12345/abc-def"))
        assertEquals(LinkvertiseIdentifier("12345", "abc-def"), parseLinkvertiseIdentifier("https://publisher.linkvertise.com/12345/abc-def"))
        assertEquals(LinkvertiseIdentifier("12345", "abc-def"), parseLinkvertiseIdentifier("https://linkvertise.com/access/12345/abc-def"))
        assertNull(parseLinkvertiseIdentifier("https://linkvertise.com/12345"))
        assertNull(parseLinkvertiseIdentifier("https://linkvertise.com.evil.example/12345/abc"))
        assertNull(parseLinkvertiseIdentifier("https://evil.example/12345/abc"))
    }

    @Test
    fun parsesEachLinkvertiseGraphQlStageAndRejectsUnsafeFinalUrl() {
        val access = """{"data":{"getDetailPageContent":{"access_token":"access-token-123"}}}"""
        assertEquals("access-token-123", parseLinkvertiseAccessToken(access))
        val target = """{"data":{"completeDetailPageContent":{"TARGET":"target-token-456"}}}"""
        assertEquals("target-token-456", parseLinkvertiseTargetToken(target))
        val finalUrl = """{"data":{"getDetailPageTarget":{"url":"https://destination.example/path?q=1"}}}"""
        assertEquals("https://destination.example/path?q=1", parseLinkvertiseFinalUrl(finalUrl))

        val unsafe = """{"data":{"getDetailPageTarget":{"url":"javascript:alert(1)"}}}"""
        assertNull(parseLinkvertiseFinalUrl(unsafe))
        val errors = """{"errors":[{"message":"denied"}]}"""
        assertNull(parseLinkvertiseAccessToken(errors))
        assertNull(parseLinkvertiseTargetToken(errors))
        assertNull(parseLinkvertiseFinalUrl(errors))
        assertNull(parseLinkvertiseAccessToken("""{"data":{}}"""))
    }


    @Test
    fun extractsOuoStaticMetaAndJavascriptTargetsWithoutExecutingPageCode() {
        val meta = """<html><head><meta content="0;url=https://destination.example/final"></head></html>"""
        assertEquals("https://destination.example/final", extractOuoStaticTarget(meta, "https://ouo.io/start"))
        val relative = """<meta content="0; url='../final'">"""
        assertEquals("https://ouo.io/final", extractOuoStaticTarget(relative, "https://ouo.io/start/"))
        val script = """<script>window.location = "/final";</script>"""
        assertEquals("https://ouo.io/final", extractOuoStaticTarget(script, "https://ouo.io/start"))
        val unsafe = """<meta content="0;url=javascript:alert(1)">"""
        assertNull(extractOuoStaticTarget(unsafe, "https://ouo.io/start"))
        assertNull(extractOuoStaticTarget("<html>verification required</html>", "https://ouo.io/start"))
    }

    @Test
    fun parsesSflEntryFormAndRejectsUntrustedBackendHosts() {
        val html = """<form action="https://app.khaddavi.net/redirect.php" method="GET">
            <input type="hidden" name="ray_id" value="ray123">
            <input type="hidden" name="alias" value="LZ4aE">
        </form>"""
        assertEquals(
            SflLinkBypassHandler.EntryForm("https://app.khaddavi.net/redirect.php", "ray123", "LZ4aE"),
            SflLinkBypassHandler.parseEntryForm(html, "https://sfl.gl/LZ4aE")
        )
        val hostile = html.replace("app.khaddavi.net", "app.khaddavi.net.evil.example")
        assertNull(SflLinkBypassHandler.parseEntryForm(hostile, "https://sfl.gl/LZ4aE"))
        val postForm = html.replace("method=\"GET\"", "method=\"POST\"")
        assertNull(SflLinkBypassHandler.parseEntryForm(postForm, "https://sfl.gl/LZ4aE"))
    }

    @Test
    fun restrictsSflAndBackendHostsToExactDomains() {
        assertTrue(SflLinkBypassHandler.isSflHost("https://sfl.gl/abc"))
        assertTrue(SflLinkBypassHandler.isSflHost("https://www.sfl.gl/abc"))
        assertFalse(SflLinkBypassHandler.isSflHost("https://sfl.gl.evil.example/abc"))
        assertFalse(SflLinkBypassHandler.isSflHost("https://evil-sfl.gl/abc"))
        assertTrue(SflLinkBypassHandler.isAppHost("https://app.khaddavi.net/redirect.php"))
        assertFalse(SflLinkBypassHandler.isAppHost("https://app.khaddavi.net.evil.example/redirect.php"))
    }

    @Test
    fun extractsOnlySafeStaticTargetFromSflReadyPage() {
        val html = """<script>window.location.href = "https:\/\/destination.example\/file";</script>"""
        assertEquals(
            "https://destination.example/file",
            SflLinkBypassHandler.extractReadyTarget(html, "https://sfl.gl/ready/go?t=abc")
        )
        val unsafe = """<script>window.location.href = "javascript:alert(1)";</script>"""
        assertNull(SflLinkBypassHandler.extractReadyTarget(unsafe, "https://sfl.gl/ready/go?t=abc"))
        assertNull(SflLinkBypassHandler.extractReadyTarget(html, "https://sfl.gl.evil.example/ready/go"))
    }

    @Test
    fun enforcesRedirectAndResponseLimits() {
        assertEquals(10, MAX_REDIRECTS)
        assertEquals(512 * 1024, MAX_RESPONSE_BYTES)
    }
}
