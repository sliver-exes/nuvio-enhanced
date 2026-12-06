package com.nuvio.app.features.p2p

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking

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
}
