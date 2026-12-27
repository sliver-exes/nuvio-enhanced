package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.StreamItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadedStreamMatchTest {
    private fun download(
        sourceUrl: String = "https://cdn.test/v.mkv",
        torrent: DownloadTorrentSource? = null,
        videoId: String = "tt1:1:2",
        parent: String = "tt1",
        season: Int? = 1,
        episode: Int? = 2,
    ) = DownloadItem(
        id = "d-$videoId-$sourceUrl",
        contentType = "series",
        parentMetaId = parent,
        parentMetaType = "series",
        videoId = videoId,
        title = "Show",
        seasonNumber = season,
        episodeNumber = episode,
        streamTitle = "s",
        providerName = "p",
        sourceUrl = sourceUrl,
        torrent = torrent,
        fileName = "v.mkv",
        status = DownloadStatus.Completed,
        createdAtEpochMs = 0,
        updatedAtEpochMs = 0,
    )

    private fun stream(url: String? = null, infoHash: String? = null, fileIdx: Int? = null) =
        StreamItem(url = url, infoHash = infoHash, fileIdx = fileIdx, addonName = "a", addonId = "a")

    @Test
    fun urlMatchIgnoresCaseOfHostPortFragmentAndTrailingSlash() {
        val d = download(sourceUrl = "https://CDN.test:443/v.mkv?t=1")
        assertTrue(d.matchesStream(stream(url = " https://cdn.test/v.mkv?t=1#x ")))
        assertTrue(download("https://cdn.test/dir/").matchesStream(stream(url = "https://cdn.test/dir")))
    }

    @Test
    fun urlMatchKeepsQueryAndPathCase() {
        val d = download(sourceUrl = "https://cdn.test/v.mkv?t=1")
        assertFalse(d.matchesStream(stream(url = "https://cdn.test/v.mkv?t=2")))
        assertFalse(download("https://cdn.test/A.mkv").matchesStream(stream(url = "https://cdn.test/a.mkv")))
    }

    @Test
    fun torrentMatchesByInfoHashAndFile() {
        val d = download(torrent = DownloadTorrentSource(infoHash = "ABCDEF0123456789ABCDEF0123456789ABCDEF01", fileIdx = 3))
        val hash = "abcdef0123456789abcdef0123456789abcdef01"
        assertTrue(d.matchesStream(stream(infoHash = hash, fileIdx = 3)))
        assertFalse(d.matchesStream(stream(infoHash = hash, fileIdx = 4)))
        assertTrue(d.matchesStream(stream(infoHash = hash)))
        assertFalse(d.matchesStream(stream(infoHash = "0000000000000000000000000000000000000000", fileIdx = 3)))
    }

    @Test
    fun torrentSchemeUrlMatchesByItsHashAndDirectDownloadNeverByHash() {
        val t = download(torrent = DownloadTorrentSource(infoHash = "abcdef0123456789abcdef0123456789abcdef01"))
        assertTrue(t.matchesStream(stream(url = "torrent://abcdef0123456789abcdef0123456789abcdef01")))
        assertFalse(t.matchesStream(stream(url = "https://cdn.test/v.mkv")))
        assertFalse(download().matchesStream(stream(infoHash = "abcdef0123456789abcdef0123456789abcdef01")))
        assertFalse(download().matchesStream(stream()))
    }

    @Test
    fun slotKeepsOnlyThisVideosDownloads() {
        val mine = download(videoId = "tt1:1:2")
        val other = download(videoId = "tt1:1:3", episode = 3)
        val movie = download(videoId = "tt9", parent = "tt9", season = null, episode = null)
        assertEquals(listOf(mine), listOf(mine, other, movie).forSlot("tt1", 1, 2, "tt1:1:2"))
        assertEquals(listOf(movie), listOf(mine, other, movie).forSlot("tt9", null, null, "tt9"))
    }

    @Test
    fun emptyIndexMatchesNothing() {
        assertNull(DownloadedStreamIndex.Empty.match(stream(url = "https://cdn.test/v.mkv")))
    }
}
