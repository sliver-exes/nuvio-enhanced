package com.nuvio.app.features.webresolver

import kotlin.test.Test
import kotlin.test.assertEquals

class WebResolverHostReplaceTest {
    @Test
    fun secondAutomaticResolveCancelsTheFirst() {
        var firstCancelled = 0
        var secondCancelled = 0
        WebResolverHost.resolveAutomatically(WebResolverRequest("https://a"), {}, { firstCancelled++ })
        WebResolverHost.resolveAutomatically(WebResolverRequest("https://b"), {}, { secondCancelled++ })
        assertEquals(1, firstCancelled)
        assertEquals(0, secondCancelled)
        WebResolverHost.cancelAutomaticResolve()
    }

    @Test
    fun secondOpenClosesTheFirst() {
        var firstClosed = 0
        WebResolverHost.open(WebResolverRequest("https://a"), {}, { firstClosed++ })
        WebResolverHost.open(WebResolverRequest("https://b"), {}, {})
        assertEquals(1, firstClosed)
    }
}
