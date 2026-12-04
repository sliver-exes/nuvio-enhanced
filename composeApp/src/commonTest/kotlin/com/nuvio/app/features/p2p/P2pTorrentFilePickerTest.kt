package com.nuvio.app.features.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P2pTorrentFilePickerTest {
    private fun files(vararg entries: Pair<String, Long>) =
        entries.mapIndexed { index, (path, size) -> P2pTorrentFile(index, path, size) }

    private val animeBatch = files(
        "Show/[Group] Show - 01 [1080p HEVC][AB12CD34].mkv" to 400L,
        "Show/[Group] Show - 02 [1080p HEVC][12345678].mkv" to 410L,
        "Show/[Group] Show - 10 [1080p HEVC][FFEEDDCC].mkv" to 420L,
        "Show/Extras/NCOP.mkv" to 90L,
        "Show/Show.nfo" to 1L,
    )

    @Test fun `explicit index wins when it exists`() {
        assertEquals(2, pickP2pTorrentFile(animeBatch, 2, null, 1, 1))
    }

    @Test fun `unknown explicit index falls back to episode match`() {
        assertEquals(1, pickP2pTorrentFile(animeBatch, 99, null, 1, 2))
    }

    @Test fun `anime absolute number picks the right episode`() {
        assertEquals(0, pickP2pTorrentFile(animeBatch, null, null, 1, 1))
        assertEquals(2, pickP2pTorrentFile(animeBatch, null, null, 1, 10))
    }

    @Test fun `episode missing from a pack returns null instead of a wrong file`() {
        assertNull(pickP2pTorrentFile(animeBatch, null, null, 1, 7))
    }

    @Test fun `season and episode markers are matched together`() {
        val pack = files(
            "Show.S01E05.1080p.WEB.mkv" to 100L,
            "Show.S02E05.1080p.WEB.mkv" to 100L,
            "Show.S02E06.1080p.WEB.mkv" to 100L,
        )
        assertEquals(1, pickP2pTorrentFile(pack, null, null, 2, 5))
        assertEquals(0, pickP2pTorrentFile(pack, null, null, 1, 5))
    }

    @Test fun `resolution and hash tokens are not mistaken for the episode`() {
        val pack = files(
            "Show - 05 [1080p][ABCD1234].mkv" to 100L,
            "Show - 06 [1080p][ABCD1235].mkv" to 100L,
        )
        assertEquals(0, pickP2pTorrentFile(pack, null, null, 1, 5))
        assertNull(pickP2pTorrentFile(pack, null, null, 1, 1080))
    }

    @Test fun `release year after the episode is ignored`() {
        val pack = files("Show - 05 (2021).mkv" to 100L, "Show - 06 (2021).mkv" to 100L)
        assertEquals(0, pickP2pTorrentFile(pack, null, null, 1, 5))
    }

    @Test fun `a single video file is taken even without an episode match`() {
        val single = files("weird name.mkv" to 900L, "readme.txt" to 1L)
        assertEquals(0, pickP2pTorrentFile(single, null, null, 1, 4))
    }

    @Test fun `file name hint selects an exact file`() {
        assertEquals(1, pickP2pTorrentFile(animeBatch, null, "[Group] Show - 02 [1080p HEVC][12345678].mkv", 1, null))
    }

    @Test fun `movies take the largest video`() {
        val movie = files("Movie.mkv" to 5_000L, "Sample/sample.mkv" to 50L, "Movie.srt" to 1L)
        assertEquals(0, pickP2pTorrentFile(movie, null, null, null, null))
    }

    @Test fun `torrent without video files yields null`() {
        assertNull(pickP2pTorrentFile(files("a.txt" to 1L, "b.nfo" to 1L), null, null, null, null))
    }

    @Test fun `largest file wins among duplicate episode matches`() {
        val pack = files("Show - 03 [720p].mkv" to 200L, "Show - 03 [1080p].mkv" to 500L)
        assertEquals(1, pickP2pTorrentFile(pack, null, null, 1, 3))
    }

    @Test fun `name matcher handles episode word forms`() {
        assertTrue(p2pNameMatchesEpisode("Show Episode 12.mkv", null, 12))
        assertTrue(p2pNameMatchesEpisode("Show.E012.mkv", null, 12))
        assertTrue(p2pNameMatchesEpisode("Show 1x12.mkv", 1, 12))
        assertFalse(p2pNameMatchesEpisode("Show 1x12.mkv", 2, 12))
    }
}
