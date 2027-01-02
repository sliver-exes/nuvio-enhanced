package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class DownloadArtworkBackfillTest {
    private fun item(
        id: String,
        metaId: String = id,
        poster: String? = null,
        season: Int? = null,
        episode: Int? = null,
    ) = DownloadItem(
        id = id, contentType = if (season == null) "movie" else "series", parentMetaId = metaId,
        parentMetaType = if (season == null) "movie" else "series", videoId = id, title = id, streamTitle = "", providerName = "",
        sourceUrl = "https://e.com/$id", fileName = "$id.mkv", status = DownloadStatus.Completed, poster = poster,
        seasonNumber = season, episodeNumber = episode, createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
    )

    private fun meta(id: String, poster: String? = "https://img/$id.jpg", videos: List<MetaVideo> = emptyList()) =
        MetaDetails(id = id, type = "movie", name = id, poster = poster, background = poster?.let { "$it.bg" }, videos = videos)

    @Test
    fun onlyARecordWithNoArtworkAtAllNeedsIt() {
        assertTrue(DownloadArtworkBackfill.needsArtwork(item("tt1")))
        assertFalse(DownloadArtworkBackfill.needsArtwork(item("tt1", poster = "https://img/p.jpg")))
        assertFalse(DownloadArtworkBackfill.needsArtwork(item("b", metaId = "browser:b")))
        assertFalse(DownloadArtworkBackfill.needsArtwork(item("r", metaId = "rclone:gd:a.mkv")))
    }

    @Test
    fun theLaterLookupFillsThePosterAndKeepsWhatTheRecordHas() = runTest {
        val found = HashMap<String, ResolvedArtwork>()
        DownloadArtworkBackfill.resolve(listOf(item("tt1"), item("tt2", poster = "mine")), { _, id -> meta(id) }, { id, art -> found[id] = art })
        assertEquals(setOf("tt1"), found.keys)
        assertEquals("https://img/tt1.jpg", found.getValue("tt1").poster)
        val merged = DownloadArtworkBackfill.merge(item("tt2", poster = "mine"), ResolvedArtwork("https://other", "https://bg", null))
        assertEquals("mine", merged.poster)
        assertEquals("https://bg", merged.background)
    }

    @Test
    fun anEpisodeGetsItsOwnImageAndTheShowIsAskedOnce() = runTest {
        var asked = 0
        val videos = listOf(MetaVideo(id = "s:1:2", title = "Two", season = 1, episode = 2, thumbnail = "https://img/ep2.jpg"))
        val found = HashMap<String, ResolvedArtwork>()
        val items = listOf(item("a", metaId = "tt9", season = 1, episode = 2), item("b", metaId = "tt9", season = 1, episode = 3))
        DownloadArtworkBackfill.resolve(items, { _, id -> asked++; meta(id, videos = videos) }, { id, art -> found[id] = art })
        assertEquals(1, asked)
        assertEquals("https://img/ep2.jpg", found.getValue("a").episodeThumbnail)
        assertNull(found.getValue("b").episodeThumbnail)
    }

    @Test
    fun aTitleWithoutArtworkIsNotAskedAgainButALostConnectionIs() = runTest {
        val tried = HashSet<String>()
        var calls = 0
        DownloadArtworkBackfill.resolve(listOf(item("tt1")), { _, id -> calls++; meta(id, poster = null) }, { _, _ -> error("no artwork") }, tried)
        DownloadArtworkBackfill.resolve(listOf(item("tt1")), { _, _ -> calls++; null }, { _, _ -> error("no artwork") }, tried)
        assertEquals(1, calls)
        val tried2 = HashSet<String>()
        var offline = true
        var fills = 0
        val lookup: suspend (String, String) -> MetaDetails? = { _, id -> if (offline) error("offline") else meta(id) }
        DownloadArtworkBackfill.resolve(listOf(item("tt2")), lookup, { _, _ -> fills++ }, tried2)
        assertEquals(0, fills)
        offline = false
        DownloadArtworkBackfill.resolve(listOf(item("tt2")), lookup, { _, _ -> fills++ }, tried2)
        assertEquals(1, fills)
    }
}
