package dev.grabline.app.browser

import dev.grabline.app.ui.entry.linksIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddressInputTest {
    @Test fun fullAddressesAreKept() {
        assertEquals("https://example.com/a?b=1#c", AddressInput.address(" https://example.com/a?b=1#c "))
        assertEquals("HTTP://Example.com", AddressInput.address("HTTP://Example.com"))
    }

    @Test fun bareNamesBecomeAddresses() {
        assertEquals("https://example.com", AddressInput.address("example.com"))
        assertEquals("https://site.co.uk/file.zip?x=1", AddressInput.address("site.co.uk/file.zip?x=1"))
        assertEquals("https://example.com:8443/a", AddressInput.address("example.com:8443/a"))
        assertEquals("https://münchen.de", AddressInput.address("münchen.de"))
        assertEquals("http://192.168.1.5:8080/", AddressInput.address("192.168.1.5:8080/"))
        assertEquals("http://localhost:8000", AddressInput.address("localhost:8000"))
        assertEquals("http://nas:5000/", AddressInput.address("nas:5000/"))
    }

    @Test fun wordsAreSearches() {
        listOf("", "cats", "funny cats", "what is site.com", "1.5", "999.1.1.1", "report.pdf", "a..b", "-x.com", "user@mail.com", "x:99999")
            .forEach { assertNull(it, AddressInput.address(it)) }
    }

    @Test fun otherSchemesNeverOpen() {
        listOf("javascript:alert(1)", "file:///sdcard/a", "content://x/y", "intent://x#Intent;end", "data:text/html,x", "about:blank")
            .forEach { assertTrue(it, AddressInput.resolve(it, "duckduckgo").startsWith("https://duckduckgo.com/?q=")) }
    }

    @Test fun searchIsEncodedAndUnknownEngineFallsBack() {
        assertEquals("https://www.google.com/search?q=a+%26+b%3F", AddressInput.searchUrl("a & b?", "google"))
        assertEquals("https://duckduckgo.com/?q=x", AddressInput.searchUrl("x", "nope"))
    }

    @Test fun hosts() {
        assertEquals("example.com", AddressInput.host("https://u:p@Example.com:80/x"))
        assertEquals("example.com", AddressInput.displayHost("https://www.example.com/x"))
        assertEquals("", AddressInput.host("magnet:?xt=1"))
    }

    @Test fun theLinkBoxTakesTextLinksAndBareAddresses() {
        assertEquals(listOf("https://a.com/1", "https://b.com/2"), linksIn("see https://a.com/1 and https://b.com/2."))
        assertEquals(listOf("https://site.com/file.zip"), linksIn("site.com/file.zip"))
        assertEquals(emptyList<String>(), linksIn("just words"))
    }
}
