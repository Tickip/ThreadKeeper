package com.tickip.threadkeeper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrefsTest {
    @Test fun normalizeAddsSchemeAndSlash() {
        assertEquals("http://192.0.2.10:8765/", Prefs.normalize("192.0.2.10:8765"))
        assertEquals("http://192.0.2.10:8765/", Prefs.normalize("  http://192.0.2.10:8765  "))
        assertEquals("https://threadkeeper.com/", Prefs.normalize("https://threadkeeper.com"))
        assertEquals("https://threadkeeper.com/stories/1", Prefs.normalize("https://threadkeeper.com/stories/1"))
        assertEquals("http://host:1/?a=b", Prefs.normalize("host:1?a=b"))
    }

    @Test fun normalizeRejectsUnusable() {
        assertNull(Prefs.normalize(""))
        assertNull(Prefs.normalize("   "))
        assertNull(Prefs.normalize("ftp://example.com"))
        assertNull(Prefs.normalize("http://"))
        assertNull(Prefs.normalize("http://bad host/"))
    }

    @Test fun defaultsAreNormalized() {
        assertEquals(Prefs.DEFAULT_SHARE_BASE, Prefs.normalize(Prefs.DEFAULT_SHARE_BASE))
    }

    @Test fun originFillsDefaultPortsAndLowercases() {
        assertEquals("http://192.0.2.10:8765", Prefs.origin("http://192.0.2.10:8765/stories/4?x=1"))
        assertEquals("https://threadkeeper.com:443", Prefs.origin("HTTPS://ThreadKeeper.com/a"))
        assertEquals("http://example.com:80", Prefs.origin("http://example.com"))
        assertNull(Prefs.origin(null))
        assertNull(Prefs.origin("not a url"))
        assertNull(Prefs.origin("mailto:someone@example.com"))
    }

    private val server = "http://192.0.2.10:8765/"

    @Test fun shareRewritesOriginKeepingPathAndQuery() {
        assertEquals(
            "https://threadkeeper.com/threads/42?view=all&x=%20y#dev-3",
            Prefs.shareUrl("http://192.0.2.10:8765/threads/42?view=all&x=%20y#dev-3", server, "https://threadkeeper.com"),
        )
        assertEquals("https://threadkeeper.com/", Prefs.shareUrl("http://192.0.2.10:8765", server, Prefs.DEFAULT_SHARE_BASE))
        assertEquals("https://threadkeeper.com/", Prefs.shareUrl("http://192.0.2.10:8765/", server, Prefs.DEFAULT_SHARE_BASE))
    }

    @Test fun shareUsesBaseOriginOnly() {
        assertEquals("https://example.org:8443/a?b=1", Prefs.shareUrl("http://192.0.2.10:8765/a?b=1", server, "example.org:8443/ignored/path".let { "https://$it" }))
        assertEquals("https://threadkeeper.com/a", Prefs.shareUrl("http://192.0.2.10:8765/a", server, "https://threadkeeper.com:443"))
        assertEquals("http://threadkeeper.com/a", Prefs.shareUrl("http://192.0.2.10:8765/a", server, "threadkeeper.com"))
    }

    @Test fun shareLeavesOtherLinksAlone() {
        assertEquals("https://elsewhere.com/x", Prefs.shareUrl("https://elsewhere.com/x", server, Prefs.DEFAULT_SHARE_BASE))
        assertEquals("http://192.0.2.10:9999/x", Prefs.shareUrl("http://192.0.2.10:9999/x", server, Prefs.DEFAULT_SHARE_BASE))
        // An unusable share address leaves the link unchanged rather than breaking it.
        assertEquals("http://192.0.2.10:8765/x", Prefs.shareUrl("http://192.0.2.10:8765/x", server, ""))
    }

    // Installs of 0.1.0/0.2.0 saved no server, only the last page; its origin becomes the server.
    @Test fun serverFromLastPageKeepsOnlyTheOrigin() {
        assertEquals("http://192.0.2.10:8765/", Prefs.serverFromLastPage("http://192.0.2.10:8765/threads/4?view=all#dev-2"))
        assertEquals("http://192.0.2.10:8765/", Prefs.serverFromLastPage("http://192.0.2.10:8765"))
        assertEquals("https://example.com/", Prefs.serverFromLastPage("HTTPS://Example.com:443/a"))
        assertEquals("http://example.com/", Prefs.serverFromLastPage("http://example.com:80/"))
        assertEquals("https://example.com:8443/", Prefs.serverFromLastPage("https://example.com:8443/x"))
        // The result is already a normalized server address.
        val migrated = Prefs.serverFromLastPage("http://192.0.2.10:8765/stories/1")
        assertEquals(migrated, Prefs.normalize(migrated!!))
    }

    @Test fun serverFromLastPageNeedsAUsablePage() {
        assertNull(Prefs.serverFromLastPage(null))
        assertNull(Prefs.serverFromLastPage(""))
        assertNull(Prefs.serverFromLastPage("not a url"))
        assertNull(Prefs.serverFromLastPage("about:blank"))
        assertNull(Prefs.serverFromLastPage("ftp://example.com/file"))
    }
}
