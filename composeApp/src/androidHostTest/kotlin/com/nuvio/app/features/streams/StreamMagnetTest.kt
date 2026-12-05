package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StreamMagnetTest {
    private val hash = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun buildsFromInfoHashWithNameAndTrackers() {
        val stream = StreamItem(
            infoHash = hash,
            sources = listOf("tracker:udp://t.example:1337/announce", "dht:$hash"),
            addonName = "A",
            addonId = "a",
            behaviorHints = StreamBehaviorHints(filename = "Show S01E05 [1080p].mkv"),
        )
        assertEquals(
            "magnet:?xt=urn:btih:$hash&dn=Show%20S01E05%20%5B1080p%5D.mkv&tr=udp%3A%2F%2Ft.example%3A1337%2Fannounce",
            stream.magnetUri(),
        )
    }

    @Test
    fun keepsTheAddonsOwnMagnet() {
        val stream = StreamItem(url = "magnet:?xt=urn:btih:$hash", addonName = "A", addonId = "a")
        assertEquals("magnet:?xt=urn:btih:$hash", stream.magnetUri())
    }

    @Test
    fun noTorrentNoMagnet() {
        assertNull(StreamItem(url = "https://x/v.mp4", addonName = "A", addonId = "a").magnetUri())
        assertEquals("magnet:?xt=urn:btih:$hash", StreamItem(infoHash = hash, addonName = "A", addonId = "a").magnetUri())
    }

    @Test
    fun noticeRowsHaveNothingToDownload() {
        val notice = StreamItem(name = "Donation needed.", addonName = "A", addonId = "a", externalUrl = "https://discord.gg/x")
        assertEquals(false, notice.hasDownloadSource())
        assertEquals(true, StreamItem(infoHash = hash, addonName = "A", addonId = "a").hasDownloadSource())
        assertEquals(true, StreamItem(url = "https://x/v.mp4", addonName = "A", addonId = "a").hasDownloadSource())
    }
}
