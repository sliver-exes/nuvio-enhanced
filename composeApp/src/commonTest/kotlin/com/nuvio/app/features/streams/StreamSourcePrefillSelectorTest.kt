package com.nuvio.app.features.streams

import com.nuvio.app.features.downloads.DownloadPreferredResolution
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamSourcePrefillSelectorTest {
    private fun stream(name: String, size: Long? = null) = StreamItem(
        name = name,
        url = "https://example.test/${name.replace(' ', '-')}.mkv",
        addonName = "Test",
        addonId = "test",
        behaviorHints = StreamBehaviorHints(videoSize = size),
    )

    @Test fun `chooses smallest at or above preferred resolution`() {
        val streams = listOf(stream("2160p", 80_000_000), stream("1080p", 30_000_000), stream("720p", 15_000_000))
        assertEquals("1080p", StreamSourcePrefillSelector.selectForBatch(streams, DownloadPreferredResolution.P1080)?.stream?.name)
    }

    @Test fun `falls back to highest lower resolution`() {
        val streams = listOf(stream("720p", 30_000_000), stream("1080p", 60_000_000))
        assertEquals("1080p", StreamSourcePrefillSelector.selectForBatch(streams, DownloadPreferredResolution.P2160)?.stream?.name)
    }

    @Test fun `unknown resolution falls back to smallest stream`() {
        val streams = listOf(stream("WEB-DL", 35_000_000), stream("BluRay", 20_000_000))
        assertEquals("BluRay", StreamSourcePrefillSelector.selectForBatch(streams)?.stream?.name)
    }

    @Test fun `known size beats unknown size`() {
        val streams = listOf(stream("720p", null), stream("720p", 25_000_000))
        assertEquals(25_000_000L, StreamSourcePrefillSelector.selectForBatch(streams)?.sizeBytes)
    }

    @Test fun `skips a smaller torrent when debrid cannot resolve it`() {
        // No debrid is configured in tests, so the torrent has no way to become a download.
        val torrent = StreamItem(
            name = "1080p torrent",
            infoHash = "0123456789abcdef0123456789abcdef01234567",
            addonName = "Test",
            addonId = "addon:test",
            behaviorHints = StreamBehaviorHints(videoSize = 20_000_000),
        )
        val streams = listOf(torrent, stream("1080p direct", 40_000_000))
        assertEquals("1080p direct", StreamSourcePrefillSelector.selectForBatch(streams, DownloadPreferredResolution.P1080)?.stream?.name)
    }

    private fun torrent(name: String, hash: String, size: Long? = null) = StreamItem(
        name = name,
        infoHash = hash,
        addonName = "Test",
        addonId = "addon:test",
        behaviorHints = StreamBehaviorHints(videoSize = size),
    )

    private val hashA = "0123456789abcdef0123456789abcdef01234567"
    private val hashB = "89abcdef0123456789abcdef0123456789abcdef"

    @Test fun `torrent is chosen when it is the only source and torrents are supported`() {
        val streams = listOf(torrent("1080p torrent", hashA, 20_000_000))
        assertEquals(null, StreamSourcePrefillSelector.selectForBatch(streams, DownloadPreferredResolution.P1080))
        assertEquals(
            "1080p torrent",
            StreamSourcePrefillSelector.selectForBatch(streams, DownloadPreferredResolution.P1080, torrentsSupported = true)?.stream?.name,
        )
    }

    @Test fun `direct stream beats a torrent even when the torrent is better`() {
        val streams = listOf(torrent("2160p torrent", hashA, 20_000_000), stream("720p direct", 60_000_000))
        assertEquals(
            "720p direct",
            StreamSourcePrefillSelector.selectForBatch(streams, DownloadPreferredResolution.P2160, torrentsSupported = true)?.stream?.name,
        )
    }

    @Test fun `torrents follow the preferred resolution among themselves`() {
        val streams = listOf(torrent("720p torrent", hashA, 15_000_000), torrent("1080p torrent", hashB, 40_000_000))
        assertEquals(
            "1080p torrent",
            StreamSourcePrefillSelector.selectForBatch(streams, DownloadPreferredResolution.P1080, torrentsSupported = true)?.stream?.name,
        )
    }

    private fun release(addon: String, file: String, size: String) = StreamItem(
        name = file,
        description = "$size | $file",
        url = "https://example.test/$addon/$file.mkv",
        addonName = addon,
        addonId = addon,
    )

    private fun match(reference: StreamItem, vararg streams: StreamItem) =
        StreamSourcePrefillSelector.selectMatching(reference, streams.toList())?.stream?.name

    private val picked = release("alpha", "Show.S01E01.1080p.WEB-DL", "1.4 GB")

    @Test fun `match keeps same addon and same resolution over other addons`() {
        assertEquals(
            "Show.S01E02.1080p.WEB-DL",
            match(
                picked,
                release("beta", "Show.S01E02.2160p.WEB-DL", "6.1 GB"),
                release("beta", "Show.S01E02.1080p.WEB-DL", "2.9 GB"),
                release("alpha", "Show.S01E02.1080p.WEB-DL", "1.4 GB"),
            ),
        )
    }

    @Test fun `match takes the closest name of the same addon and resolution`() {
        assertEquals(
            "Show.S01E03.1080p.WEB-DL",
            match(
                picked,
                release("alpha", "Show.S01E03.1080p.BluRay", "3.2 GB"),
                release("alpha", "Show.S01E03.1080p.WEB-DL", "1.4 GB"),
            ),
        )
    }

    @Test fun `match finds nothing when the addon lacks the resolution`() {
        assertEquals(
            null,
            match(
                picked,
                release("alpha", "Show.S01E04.720p.WEB-DL", "700 MB"),
                release("alpha", "Show.S01E04.2160p.WEB-DL", "6.1 GB"),
                release("beta", "Show.S01E04.1080p.WEB-DL", "2.9 GB"),
            ),
        )
    }

    @Test fun `size is read from the stream text`() {
        assertEquals(1_400_000_000L, StreamSourcePrefillSelector.sizeBytes(picked))
    }

    @Test fun `picker lists resolution then size descending`() {
        val sorted = StreamSourcePrefillSelector.sortForPicker(
            listOf(
                release("a", "Show.S01E06.1080p.A", "1.4 GB"),
                release("a", "Show.S01E06.2160p.B", "6.1 GB"),
                release("a", "Show.S01E06.1080p.C", "2.9 GB"),
                release("a", "Show.S01E06.2160p.D", "8.0 GB"),
            ),
        )
        assertEquals(
            listOf("Show.S01E06.2160p.D", "Show.S01E06.2160p.B", "Show.S01E06.1080p.C", "Show.S01E06.1080p.A"),
            sorted.map { it.name },
        )
    }

    private fun textStream(description: String) = StreamItem(
        name = "x",
        url = "https://example.test/x.mkv",
        description = description,
        addonName = "Test",
        addonId = "test",
    )

    @Test fun `size text with thousands separator is read as an integer`() {
        assertEquals(1_400_000_000L, StreamSourcePrefillSelector.sizeBytes(textStream("1,400 MB")))
    }

    @Test fun `size text ignores bitrates and reads the file size`() {
        assertEquals(2_900_000_000L, StreamSourcePrefillSelector.sizeBytes(textStream("8 MB/s 2.9 GB")))
    }

    @Test fun `size text with decimal comma still works`() {
        assertEquals(1_500_000_000L, StreamSourcePrefillSelector.sizeBytes(textStream("1,5 GB")))
    }
}
