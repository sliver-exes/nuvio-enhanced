package com.nuvio.app.features.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class P2pTrackersTest {
    private val a = "udp://tracker.example:1337/announce"
    private val b = "http://other.example/announce"

    @Test
    fun keepsAddonOrderThenFallbackAndDropsDuplicates() {
        val merged = mergeP2pTrackers(
            listOf("tracker:$a", "dht:0123456789abcdef0123456789abcdef01234567"),
            listOf(b, a.uppercase(), "$b/"),
            fallback = listOf("udp://fallback.example:80/announce", a),
        )
        assertEquals(listOf(a, b, "udp://fallback.example:80/announce"), merged)
    }

    @Test
    fun readsTrackersOutOfMagnetLinks() {
        val magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567" +
            "&dn=Some%20Name&tr=udp%3A%2F%2Ftracker.example%3A1337%2Fannounce&tr=http%3A%2F%2Fother.example%2Fannounce"
        assertEquals(listOf(a, b), extractMagnetTrackers(magnet))
        assertEquals(listOf(a, b), mergeP2pTrackers(listOf(magnet)))
    }

    @Test
    fun ignoresJunkAndRespectsTheLimit() {
        assertEquals(emptyList(), mergeP2pTrackers(listOf("", "dht:abc", "not a url", "ftp://x/announce")))
        val many = (1..100).map { "udp://t$it.example:80/announce" }
        assertEquals(10, mergeP2pTrackers(many, limit = 10).size)
        assertEquals(1 + P2P_PUBLIC_TRACKERS.size, mergeP2pTrackers(listOf(a), fallback = P2P_PUBLIC_TRACKERS).size)
    }

    @Test
    fun publicListIsClean() {
        assertEquals(P2P_PUBLIC_TRACKERS.size, P2P_PUBLIC_TRACKERS.distinct().size)
        assertTrue(P2P_PUBLIC_TRACKERS.size <= P2P_MAX_TRACKERS)
    }
}
