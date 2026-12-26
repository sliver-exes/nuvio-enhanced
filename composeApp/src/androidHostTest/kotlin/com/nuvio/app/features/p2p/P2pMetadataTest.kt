package com.nuvio.app.features.p2p

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import okio.Buffer

class P2pMetadataTest {
    private val info = "d6:lengthi5e4:name1:xe"
    private val torrent = "d8:announce3:udp4:info${info}e".toByteArray(Charsets.ISO_8859_1)
    private val hash = MessageDigest.getInstance("SHA-1").digest(info.toByteArray())
        .joinToString("") { "%02x".format(it) }

    @Test
    fun matchesTheInfoDictionaryHash() {
        assertTrue(torrentMatchesInfoHash(torrent, hash))
        assertFalse(torrentMatchesInfoHash(torrent, "0".repeat(40)))
        assertFalse(torrentMatchesInfoHash("<html>nope</html>".toByteArray(), hash))
    }

    @Test
    fun cacheWinsWhenThePeersAreSilent(): Unit = runBlocking {
        val never = CompletableDeferred<String>()
        val id = addTorrentWithMetadataRace(
            infoHash = hash, magnetUri = "magnet:?xt=urn:btih:$hash",
            addMagnet = { never.await() }, addTorrent = { "from-cache" },
            remove = {}, fetchCached = { torrent },
        )
        assertEquals("from-cache", id)
    }

    @Test
    fun peersWinWhenTheCacheHasNothing(): Unit = runBlocking {
        val id = addTorrentWithMetadataRace(
            infoHash = hash, magnetUri = "m",
            addMagnet = { "from-peers" }, addTorrent = { "x" },
            remove = {}, fetchCached = { null },
        )
        assertEquals("from-peers", id)
    }

    @Test
    fun retriesOnceThenFailsWithAClearError(): Unit = runBlocking {
        var adds = 0
        val removed = mutableListOf<String>()
        val never = CompletableDeferred<String>()
        val error = assertFailsWith<P2pStreamingException> {
            addTorrentWithMetadataRace(
                infoHash = hash, magnetUri = "m",
                addMagnet = { adds++; never.await() }, addTorrent = { "x" },
                remove = { removed += it }, fetchCached = { null },
                timeoutMs = 150, attempts = 2,
            )
        }
        assertEquals(2, adds)
        assertEquals(listOf(hash, hash), removed)
        assertTrue(error.message!!.contains("metadata"))
    }

    private val address = java.net.InetAddress.getByName("203.0.113.9")
    private fun failingDns(): okhttp3.Dns = okhttp3.Dns { throw java.net.UnknownHostException(it) }

    @Test
    fun systemDnsAnswerSkipsTheFallbacks() {
        var asked = 0
        val dns = DohFallbackDns(okhttp3.Dns { listOf(address) }, listOf({ _ -> asked++; emptyList() }))
        assertEquals(listOf(address), dns.lookup("itorrents.org"))
        assertEquals(0, asked)
    }

    @Test
    fun fallsBackToTheNextResolverWhenSystemDnsFails() {
        val asked = mutableListOf<String>()
        val dns = DohFallbackDns(
            failingDns(),
            listOf(
                { _ -> asked += "cloudflare"; throw java.io.IOException("blocked") },
                { _ -> asked += "google"; emptyList() },
                { _ -> asked += "quad9"; listOf(address) },
            ),
        )
        assertEquals(listOf(address), dns.lookup("itorrents.org"))
        assertEquals(listOf("cloudflare", "google", "quad9"), asked)
    }

    @Test
    fun failsWithTheSystemErrorWhenEveryResolverFails() {
        val dns = DohFallbackDns(failingDns(), listOf({ _ -> emptyList() }, { _ -> throw java.io.IOException("x") }))
        assertFailsWith<java.net.UnknownHostException> { dns.lookup("itorrents.org") }
    }

    @Test
    fun cacheMirrorsAreHttpTemplatesWithOneHashSlot() {
        assertTrue(CACHE_URLS.size >= 6)
        assertEquals(CACHE_URLS.size, CACHE_URLS.toSet().size)
        CACHE_URLS.forEach { template ->
            assertTrue(template.startsWith("http"), template)
            assertEquals(1, template.split("%s").size - 1, template)
        }
    }

    @Test
    fun cappedReadKeepsABodyAtTheLimitAndRefusesOneByteMore() {
        val atLimit = ByteArray(1000) { 1 }
        assertEquals(1000, readCapped(Buffer().write(atLimit), 1000)?.size)
        assertEquals(null, readCapped(Buffer().write(ByteArray(1001)), 1000))
    }

    @Test
    fun theMirrorLimitMatchesTheEngine() {
        assertEquals(4L * 1024 * 1024, MAX_TORRENT_BYTES)
    }
}
