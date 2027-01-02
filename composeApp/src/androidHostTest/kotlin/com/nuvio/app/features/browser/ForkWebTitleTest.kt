package com.nuvio.app.features.browser

import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.ResolvedArtwork
import com.nuvio.app.features.downloads.UrlDownloadArtwork
import com.nuvio.app.features.downloads.buildUrlDownloadItem
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.rclone.ArtOnlineTestHooks
import com.nuvio.app.features.rclone.RcloneArt
import com.nuvio.app.features.rclone.RcloneArtOnline
import com.nuvio.app.features.rclone.RcloneNameParser
import com.nuvio.app.features.rclone.RcloneTextStore
import com.nuvio.app.features.streams.StreamLaunch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Issue 450 item 21: the title a web link was opened from reaches the download record; a bare file name finds its poster. */
class ForkWebTitleTest {
    private class MemStore : RcloneTextStore {
        val files = ConcurrentHashMap<String, String>()
        override fun read(path: String): String? = files[path]
        override fun write(path: String, text: String) { files[path] = text }
    }

    private val defaultNameLookup = BrowserDownloadArtwork.nameLookup

    @After
    fun tearDown() {
        ForkWebTitle.offer(null)
        BrowserDownloadArtwork.nameLookup = defaultNameLookup
        RcloneArtOnline.testHooks = null
        RcloneArt.testStore = null
    }

    private val launch = StreamLaunch(
        profileId = 1, type = "series", videoId = "tt1:2:3", parentMetaId = "tt1", parentMetaType = "series",
        title = "Some Show", logo = "logo.png", poster = "poster.jpg", background = "bg.jpg",
        seasonNumber = 2, episodeNumber = 3, episodeThumbnail = "ep.jpg",
    )

    @Test
    fun w1_the_stream_screens_title_survives_the_router_to_the_browser() {
        ForkWebTitle.offer(launch.webTitle("tt1:2:3", null))
        // MainAppContent.openExternalStreamUrl: take once, hand to the finder.
        val title = ForkWebTitle.take()
        val opened = CopyOnWriteArrayList<Pair<String, WebTitleContext?>>()
        assertTrue(openStreamWebLink("https://files.example/page", WebLinkTarget.NuvioBrowser, { opened += it to title }, { false }))
        val got = assertNotNull(opened.single().second)
        assertEquals("tt1", got.metaId)
        assertEquals("series", got.metaType)
        assertEquals("Some Show", got.title)
        assertEquals("poster.jpg", got.poster)
        assertEquals("logo.png", got.logo)
        assertEquals(2, got.season)
        assertEquals(3, got.episode)
        assertNull(ForkWebTitle.take(), "one-shot: the next link has no title")
    }

    @Test
    fun w2_the_player_launch_gives_the_same_context() {
        val player = PlayerLaunch(
            profileId = 1, title = "Film", sourceUrl = "http://x/y", streamTitle = "s", providerName = "p", poster = "p.jpg", contentType = "movie",
            parentMetaId = "tt9", parentMetaType = "movie",
        )
        val title = assertNotNull(player.webTitle())
        assertEquals("tt9", title.metaId)
        assertEquals("p.jpg", title.poster)
    }

    @Test
    fun w3_the_record_is_queued_with_the_poster_and_keeps_its_browser_id() {
        val title = assertNotNull(launch.webTitle("tt1:2:3", null))
        val item = buildUrlDownloadItem("d1", "http://h/a.zip", emptyMap(), "Pack.zip", 1L, title.artwork())
        assertEquals("poster.jpg", item.poster)
        assertEquals("bg.jpg", item.background)
        assertEquals("logo.png", item.logo)
        assertTrue(item.parentMetaId.startsWith("browser:"), "list, library and matching treat it as a browser download as before")
        val bare = buildUrlDownloadItem("d2", "http://h/a.zip", emptyMap(), "Pack.zip", 1L)
        assertNull(bare.poster)
    }

    @Test
    fun w4_filename_parses_to_title_and_year() {
        val parsed = RcloneNameParser.parse("Kill.Boksoon.2023.2160p.NF.WEB-DL.DDP5.1.Atmos.HDR.HEVC-GROUP.zip")
        assertEquals("Kill Boksoon", parsed.title)
        assertEquals(2023, parsed.year)
    }

    @Test
    fun w5_a_release_name_resolves_the_poster_through_the_cloud_lookup() {
        val asked = CopyOnWriteArrayList<String>()
        RcloneArt.testStore = MemStore()
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { url ->
                asked += url
                """{"results":[{"id":1,"media_type":"movie","title":"Kill Boksoon","release_date":"2023-03-31","poster_path":"/kb.jpg"}]}"""
            },
            post = { _, _ -> error("no AniList here") },
            tmdbKey = "k",
            imdbFor = { "tt0000001" },
        )
        BrowserDownloadArtwork.nameLookup = { name -> RcloneArt.lookup("", name, name)?.posterUrl }
        val art = runBlocking { BrowserDownloadArtwork.resolve("Kill.Boksoon.2023.2160p.NF.WEB-DL.DDP5.1.HEVC-GROUP.zip", null) }
        assertTrue(assertNotNull(art).poster!!.endsWith("/kb.jpg"), "poster: ${art.poster}")
        val query = java.net.URLDecoder.decode(asked.first(), "UTF-8")
        assertTrue(query.contains("query=Kill Boksoon"), "searched by the parsed title: ${asked.first()}")
    }

    private fun fakeRepo() = object {
        val queued = CopyOnWriteArrayList<UrlDownloadArtwork?>()
        val applied = CopyOnWriteArrayList<Pair<String, ResolvedArtwork>>()
        var stored: DownloadItem? = null
        fun enqueue(url: String, headers: Map<String, String>, name: String?, art: UrlDownloadArtwork?): DownloadEnqueueResult {
            queued += art
            stored = buildUrlDownloadItem("d1", url, headers, name, 1L, art)
            return DownloadEnqueueResult.Started
        }
    }

    @Test
    fun w6_a_context_with_a_poster_queues_it_at_once_and_looks_nothing_up() {
        val repo = fakeRepo()
        var lookups = 0
        BrowserDownloadArtwork.nameLookup = { lookups++; "never" }
        val title = assertNotNull(launch.webTitle("tt1:2:3", null))
        BrowserDownloadArtwork.start("http://h/a.zip", emptyMap(), "Pack.zip", title, repo::enqueue, { repo.stored }, { id, a -> repo.applied += id to a })
        assertEquals("poster.jpg", repo.queued.single()?.poster)
        assertEquals(0, lookups)
        assertTrue(repo.applied.isEmpty())
    }

    @Test
    fun w7_a_standalone_download_gets_its_poster_from_the_file_name_after_queuing() {
        val repo = fakeRepo()
        BrowserDownloadArtwork.nameLookup = { name -> if (name.startsWith("Kill.Boksoon.2023")) "https://img/kb.jpg" else null }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        BrowserDownloadArtwork.start(
            "http://h/get.php", emptyMap(), "Kill.Boksoon.2023.2160p.zip", null,
            repo::enqueue, { repo.stored }, { id, a -> repo.applied += id to a }, scope,
        )
        assertNull(repo.queued.single(), "no context: queued bare")
        val (id, art) = repo.applied.single()
        assertEquals("d1", id)
        assertEquals("https://img/kb.jpg", art.poster)
    }
}
