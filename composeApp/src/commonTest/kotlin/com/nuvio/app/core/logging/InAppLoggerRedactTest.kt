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
}
