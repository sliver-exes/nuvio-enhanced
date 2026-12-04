package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DownloadTorrentSourceTest {
    private val hash = "0123456789ABCDEF0123456789abcdef01234567"

    private fun stream(
        url: String? = null,
        infoHash: String? = null,
        fileIdx: Int? = null,
        filename: String? = null,
        sources: List<String> = emptyList(),
    ) = StreamItem(
        name = "nyaa",
        url = url,
        infoHash = infoHash,
        fileIdx = fileIdx,
        sources = sources,
        addonName = "AnyScraper",
        addonId = "addon:anyscraper",
        behaviorHints = StreamBehaviorHints(filename = filename),
    )

    @Test fun `info hash stream becomes a torrent source with its hints`() {
        val source = stream(
            infoHash = hash,
            fileIdx = 3,
            filename = " Show - 03.mkv ",
            sources = listOf("tracker:udp://tracker.example:1337/announce", "dht:$hash"),
        ).torrentDownloadSource()
        assertEquals(
            DownloadTorrentSource(
                infoHash = hash.lowercase(),
                fileIdx = 3,
                filename = "Show - 03.mkv",
                trackers = listOf("udp://tracker.example:1337/announce"),
            ),
            source,
        )
    }

    @Test fun `magnet link stream becomes a torrent source`() {
        val source = stream(url = "magnet:?xt=urn:btih:$hash&dn=Show").torrentDownloadSource()
        assertEquals(hash.lowercase(), source?.infoHash)
        assertNull(source?.fileIdx)
    }

    @Test fun `stream with a direct link is not a torrent download`() {
        assertNull(stream(url = "https://example.test/video.mkv", infoHash = hash).torrentDownloadSource())
    }

    @Test fun `stream without a hash is not a torrent download`() {
        assertNull(stream(url = "magnet:?dn=Show").torrentDownloadSource())
        assertNull(stream().torrentDownloadSource())
    }

    @Test fun `candidate check follows platform support`() {
        val torrent = stream(infoHash = hash)
        assertEquals(false, torrent.isTorrentDownloadCandidate(supported = false))
        assertEquals(true, torrent.isTorrentDownloadCandidate(supported = true))
    }
}
