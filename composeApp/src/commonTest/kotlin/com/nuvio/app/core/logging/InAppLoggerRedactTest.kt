package com.nuvio.app.core.logging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class InAppLoggerRedactTest {

    @Test
    fun `redactUrl hides key segments in the path`() {
        val out = InAppLogger.redactUrl("https://torrentio.example/realdebrid=SECRETKEY/stream/movie/tt123.json")
        assertFalse(out.contains("SECRETKEY"))
        assertEquals("https://torrentio.example/realdebrid=<redacted>/stream/movie/tt123.json", out)
    }

    @Test
    fun `redactUrl still drops query and credentials`() {
        val out = InAppLogger.redactUrl("https://user:pw@host.example/a/b.json?apikey=abc#frag")
        assertEquals("https://host.example/a/b.json", out)
    }

    @Test
    fun `redactUrl masks an addon config segment`() {
        val base64 = "eyJwcm92aWRlciI6InJlYWxkZWJyaWQiLCJhcGlrZXkiOiJTRUNSRVQifQ"
        val out = InAppLogger.redactUrl("https://addon.example/$base64/manifest.json")
        assertFalse(out.contains("eyJ"))
        assertFalse(out.contains("SECRET"))
        assertEquals("https://addon.example/<redacted>/manifest.json", out)
    }

    @Test
    fun `redactUrl masks an encoded json config segment`() {
        val out = InAppLogger.redactUrl("https://addon.example/%7B%22token%22%3A%22abc%22%7D/manifest.json")
        assertEquals("https://addon.example/<redacted>/manifest.json", out)
    }

    @Test
    fun `redactUrl keeps plain resource names`() {
        assertEquals(
            "https://addon.example/stream/series/tt0944947:1:2.json",
            InAppLogger.redactUrl("https://addon.example/stream/series/tt0944947:1:2.json"),
        )
    }

    @Test
    fun `throwableSummary hides a config url quoted in the message`() {
        val error = IllegalStateException("GET https://addon.example/sort=qualitysize|token=SECRET/manifest.json?apikey=K failed")
        val out = InAppLogger.throwableSummary(error)
        assertFalse(out.contains("SECRET"))
        assertFalse(out.contains("apikey=K"))
    }
}
