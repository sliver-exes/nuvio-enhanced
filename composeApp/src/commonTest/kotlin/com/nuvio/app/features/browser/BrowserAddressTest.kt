package com.nuvio.app.features.browser

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrowserAddressTest {

    @Test
    fun fullLinksStayAsTyped() {
        assertEquals("https://a.example/x?y=1", browserInputToUrl("  https://a.example/x?y=1 "))
        assertEquals("http://a.example", browserInputToUrl("http://a.example"))
    }

    @Test
    fun bareHostsGetHttps() {
        assertEquals("https://a.example/x", browserInputToUrl("a.example/x"))
        assertEquals("https://a.example:8080/p", browserInputToUrl("a.example:8080/p"))
    }

    @Test
    fun otherTextIsSearched() {
        assertEquals("https://duckduckgo.com/?q=big%20buck%20bunny", browserInputToUrl("big buck bunny"))
        assertEquals("https://duckduckgo.com/?q=bunny", browserInputToUrl("bunny"))
    }

    @Test
    fun nonWebSchemesAndEmptyInputAreRejected() {
        assertNull(browserInputToUrl(""))
        assertNull(browserInputToUrl("   "))
        assertNull(browserInputToUrl("javascript:alert(1)"))
        assertNull(browserInputToUrl("file:///sdcard/x"))
        assertNull(browserInputToUrl("intent://x#Intent;end"))
    }

    @Test
    fun sharedTextYieldsItsFirstLink() {
        assertEquals("https://a.example/p?q=1", firstHttpUrlIn("Look at this: https://a.example/p?q=1, nice"))
        assertEquals("http://b.example", firstHttpUrlIn("http://b.example"))
        assertNull(firstHttpUrlIn("no link here"))
        assertNull(firstHttpUrlIn(null))
    }
}
