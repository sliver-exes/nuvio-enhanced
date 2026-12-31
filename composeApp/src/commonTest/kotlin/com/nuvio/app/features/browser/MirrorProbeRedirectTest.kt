package com.nuvio.app.features.browser

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MirrorProbeRedirectTest {
    private class Hop(val status: Int, val location: String? = null)

    private class Recorder(val script: (String) -> Hop) : MirrorProbeHttp {
        val calls = ArrayList<Pair<String, Map<String, String>>>()
        override suspend fun request(method: String, url: String, headers: Map<String, String>, range: String?, maxBytes: Int): MirrorReply? {
            calls += url to headers
            val hop = script(url)
            val replyHeaders = hop.location?.let { mapOf("location" to it) } ?: emptyMap()
            return MirrorReply(hop.status, url, replyHeaders, ByteArray(0))
        }
    }

    private val secret = mapOf("Cookie" to "sid=1", "Authorization" to "Bearer x", "Referer" to "https://a.test/p")

    @Test
    fun aLoopStopsAfterTheHopCapAndGivesTheRedirectAsIs() = runTest {
        val http = Recorder { Hop(302, "https://a.test/loop") }
        val reply = redirectSafe(http).request("GET", "https://a.test/loop", secret, null, 10)
        assertEquals(MAX_PROBE_REDIRECTS + 1, http.calls.size, "first request plus the capped hops")
        assertEquals(302, reply?.status)
    }

    @Test
    fun aRedirectWithNoLocationIsReturnedAsIs() = runTest {
        val http = Recorder { Hop(301) }
        val reply = redirectSafe(http).request("GET", "https://a.test/x", secret, null, 10)
        assertEquals(1, http.calls.size)
        assertEquals(301, reply?.status)
        assertEquals("https://a.test/x", reply?.url)
    }

    @Test
    fun anHttpsToHttpHopOnTheSameHostDropsTheCookie() = runTest {
        val http = Recorder { url -> if (url.startsWith("https://")) Hop(302, "http://a.test/plain") else Hop(200) }
        redirectSafe(http).request("GET", "https://a.test/start", secret, null, 10)
        assertEquals(2, http.calls.size)
        assertEquals("sid=1", http.calls[0].second["Cookie"])
        assertNull(http.calls[1].second["Cookie"], "no cookie over plain http")
        assertNull(http.calls[1].second["Authorization"])
        assertEquals("https://a.test/p", http.calls[1].second["Referer"], "other headers still go")
    }

    @Test
    fun aSameHostHttpToHttpsHopKeepsTheCookie() = runTest {
        val http = Recorder { url -> if (url.startsWith("http://")) Hop(301, "https://a.test/s") else Hop(200) }
        redirectSafe(http).request("GET", "http://a.test/start", secret, null, 10)
        assertEquals("sid=1", http.calls[1].second["Cookie"])
    }

    @Test
    fun credentialsStayOnlyOnTheSameHostWithoutADowngrade() {
        assertTrue(credentialsStay("https://a.test/x", "https://a.test/y"))
        assertFalse(credentialsStay("https://a.test/x", "http://a.test/y"))
        assertFalse(credentialsStay("https://a.test/x", "https://b.test/y"))
    }
}
