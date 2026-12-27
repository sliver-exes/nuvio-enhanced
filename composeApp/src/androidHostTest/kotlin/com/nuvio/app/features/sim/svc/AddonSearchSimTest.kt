package com.nuvio.app.features.sim.svc

import android.app.Application
import com.nuvio.app.features.addons.AddAddonResult
import com.nuvio.app.features.addons.AddonManifestParser
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.AddonStorage
import com.nuvio.app.features.addons.ManagedAddon
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.downloads.DownloadTorrentSource
import com.nuvio.app.features.downloads.DownloadedStreamIndex
import com.nuvio.app.features.downloads.toLocalStream
import com.nuvio.app.features.search.SearchEmptyStateReason
import com.nuvio.app.features.search.SearchRepository
import com.nuvio.app.features.search.SearchUiState
import com.nuvio.app.features.streams.InstalledStreamAddonTarget
import com.nuvio.app.features.streams.StreamSearchTargets
import com.nuvio.app.features.streams.fetchStreamAddonGroup
import com.nuvio.app.features.usenet.BuiltInUsenetOrder
import com.nuvio.app.features.usenet.UsenetRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * Addon manifest, catalog search and stream endpoints against a mock Stremio addon server: AddonRepository.addAddon /
 * replaceAddon (AddonRepository.kt:377, :432), SearchRepository.search (SearchRepository.kt:84) with the real
 * SearchFailures summary (:763) and the stream group fetch behind the stream list (StreamSearchSessions.kt:288) matched
 * against downloads (DownloadedStreamMatch.kt:21).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AddonSearchSimTest {
    private lateinit var server: SimServer

    @Before
    fun setUp() {
        server = SimServer()
        AddonStorage.initialize(RuntimeEnvironment.getApplication())
        AddonRepository.clearLocalState()
        SearchRepository.reset()
    }

    @After
    fun tearDown() {
        SearchRepository.reset()
        AddonRepository.clearLocalState()
        if (::server.isInitialized) server.close()
    }

    private fun manifest(id: String, name: String, search: Boolean = true) = buildString {
        append("""{"id":"$id","version":"1.0.0","name":"$name","resources":["catalog","stream"],"types":["movie"],"idPrefixes":["tt"],"catalogs":[""")
        append("""{"type":"movie","id":"top","name":"Top"""")
        if (search) append(""","extra":[{"name":"search"}]""")
        append("}]}")
    }

    private fun metas(vararg names: String) =
        """{"metas":[${names.mapIndexed { i, n -> """{"id":"tt00001$i","type":"movie","name":"$n"}""" }.joinToString(",")}]}"""

    /** Serves /<dir>/manifest.json and answers its search catalog with [catalog]. */
    private fun addon(dir: String, id: String, name: String, catalog: SimReply): String {
        server.on("GET", "/$dir/manifest.json", SimReply.json(manifest(id, name)))
        server.onPrefix("GET", "/$dir/catalog/", { catalog })
        return "${server.base}/$dir/manifest.json"
    }

    private fun managed(url: String): ManagedAddon {
        val payload = runBlocking { com.nuvio.app.features.addons.httpGetText(url) }
        return ManagedAddon(manifestUrl = url, manifest = AddonManifestParser.parse(url, payload))
    }

    private fun search(query: String, vararg addons: ManagedAddon): SearchUiState = runBlocking {
        SearchRepository.search(query, addons.toList())
        withTimeout(90_000) {
            SearchRepository.uiState.first { !it.isLoading && (it.sections.isNotEmpty() || it.emptyStateReason != null) }
        }
    }

    // Search ---------------------------------------------------------------------------------------------------------

    @Test
    fun a_search_nobody_answers_shows_no_results_not_an_error() {
        val a = managed(addon("a", "sim.a", "Sim A", SimReply.json(metas())))
        val ui = search("nothing here", a)
        assertTrue(ui.sections.isEmpty())
        assertEquals(SearchEmptyStateReason.NoResults, ui.emptyStateReason, "empty answers are 'No results' (SearchFailures.summarize)")
        assertNull(ui.errorMessage)
        assertTrue(server.requests.any { it.path.startsWith("/a/catalog/movie/top/") && it.path.contains("search=") }, "the search catalog was asked: ${server.requests}")
    }

    @Test
    fun results_of_one_addon_show_when_another_addon_fails() {
        val a = managed(addon("a", "sim.a", "Sim A", SimReply.json(metas("Matrix One", "Matrix Two"))))
        val b = managed(addon("b", "sim.b", "Sim B", SimReply.status(500)))
        val ui = search("matrix", a, b)
        assertEquals(1, ui.sections.size, "the working addon's section shows: ${ui.sections.map { it.title }}")
        assertEquals(2, ui.sections.single().items.size)
        assertEquals("Sim A", ui.sections.single().addonName)
        assertNull(ui.emptyStateReason)
        assertNull(ui.errorMessage, "one failing addon must not turn the search into an error")
    }

    @Test
    fun an_empty_addon_next_to_a_failing_one_is_reported_as_a_failed_search() {
        // SearchFailures.summarize (SearchRepository.kt:771): a real failure next to an empty catalog is still reported.
        val a = managed(addon("a", "sim.a", "Sim A", SimReply.json(metas())))
        val b = managed(addon("b", "sim.b", "Sim B", SimReply.status(500)))
        val ui = search("zzz", a, b)
        assertTrue(ui.sections.isEmpty())
        assertEquals(SearchEmptyStateReason.RequestFailed, ui.emptyStateReason)
        assertNotNull(ui.errorMessage)
    }

    @Test
    fun every_addon_failing_is_a_request_failed_state() {
        val a = managed(addon("a", "sim.a", "Sim A", SimReply.status(500)))
        val b = managed(addon("b", "sim.b", "Sim B", SimReply.status(503)))
        val ui = search("anything", a, b)
        assertEquals(SearchEmptyStateReason.RequestFailed, ui.emptyStateReason)
        assertNotNull(ui.errorMessage)
    }

    // Addon install and replace ------------------------------------------------------------------------------------

    @Test
    fun adding_an_addon_fetches_and_parses_its_manifest_and_rejects_a_bad_or_duplicate_url() = runBlocking {
        val good = addon("a", "sim.a", "Sim A", SimReply.json(metas()))
        val added = AddonRepository.addAddon(good)
        assertTrue(added is AddAddonResult.Success, "add failed: $added")
        assertEquals("Sim A", AddonRepository.uiState.value.addons.single().manifest?.name)
        assertTrue(AddonRepository.addAddon(good) is AddAddonResult.Error, "a second add of the same URL is refused")
        val missing = AddonRepository.addAddon("${server.base}/nope/manifest.json")
        assertTrue(missing is AddAddonResult.Error, "a 404 manifest is an error: $missing")
        assertEquals(1, AddonRepository.uiState.value.addons.size)
    }

    @Test
    fun replacing_an_addon_url_keeps_its_place_and_enabled_state_and_adds_no_second_entry() = runBlocking {
        val urls = listOf("a", "b", "c").map { dir -> addon(dir, "sim.$dir", "Sim $dir", SimReply.json(metas())) }
        urls.forEach { assertTrue(AddonRepository.addAddon(it) is AddAddonResult.Success) }
        AddonRepository.setAddonEnabled(urls[1], false)

        server.on("GET", "/b2/manifest.json", SimReply.json(manifest("sim.b", "Sim b")))
        val newUrl = "${server.base}/b2/manifest.json"
        val newManifest = AddonManifestParser.parse(newUrl, manifest("sim.b", "Sim b"))
        assertTrue(AddonRepository.replaceAddon(newManifest) is AddAddonResult.Success)

        val addons = AddonRepository.uiState.value.addons
        assertEquals(listOf(urls[0], newUrl, urls[2]), addons.map { it.manifestUrl }, "same position, new URL")
        assertFalse(addons[1].enabled, "enabled state is kept")

        // Built-in Usenet sits among the addons by URL (BuiltInUsenetOrder.kt: replaceUrl, called from AddonRepository.kt:458):
        // the replaced addon's URL takes over its place. The stored order only exists where the Usenet engine is supported;
        // the pure rule is always checked.
        assertEquals(listOf(urls[0], newUrl), BuiltInUsenetOrder.replaceUrl(listOf(urls[0], urls[1]), urls[1], newUrl))
        val live = runCatching {
            UsenetRepository.isSupported &&
                UsenetRepository.updateSources { it.copy(addonsAbove = listOf(urls[0], urls[1])) }.isSuccess
        }.getOrDefault(false)
        if (live) {
            val again = AddonManifestParser.parse(urls[1], manifest("sim.b", "Sim b"))
            AddonRepository.replaceAddon(again)
            assertEquals(listOf(urls[0], urls[1]), UsenetRepository.sources().addonsAbove)
        } else {
            println("SIM-C note: the Usenet source store is not available in the host test; only the pure position rule ran")
        }
    }

    // Streams list and the Downloaded badge ---------------------------------------------------------------------------

    @Test
    fun streams_from_an_addon_are_matched_to_downloads_by_link_and_by_torrent_file() = runBlocking {
        val direct = "${server.base}/files/Movie.mkv"
        server.on("GET", "/s/manifest.json", SimReply.json(manifest("sim.s", "Sim S")))
        server.onPrefix(
            "GET", "/s/stream/movie/",
            {
                SimReply.json(
                    """{"streams":[""" +
                        """{"name":"Direct","title":"Movie 1080p","url":"${direct.replace("http://", "HTTP://")}#t=0"},""" +
                        """{"name":"Torrent A","title":"Movie torrent","infoHash":"ABCDEF0123456789ABCDEF0123456789ABCDEF01","fileIdx":2},""" +
                        """{"name":"Torrent B","title":"Movie torrent other file","infoHash":"ABCDEF0123456789ABCDEF0123456789ABCDEF01","fileIdx":5},""" +
                        """{"name":"Other","title":"Other","url":"${server.base}/files/Other.mkv"}]}""",
                )
            },
        )
        val url = "${server.base}/s/manifest.json"
        val manifest = AddonManifestParser.parse(url, manifest("sim.s", "Sim S"))
        val target = InstalledStreamAddonTarget(addonName = "Sim S", addonId = "sim.s", manifest = manifest, manifestUrl = url)
        val targets = StreamSearchTargets(
            type = "movie", videoId = "tt0133093", season = null, episode = null,
            streamAddons = listOf(target), serverSources = emptyList(), pluginProviderGroups = emptyList(),
            usenetSource = null, debridConfiguration = "",
        )
        val group = withTimeout(90_000) { fetchStreamAddonGroup(targets, target, forceRefresh = false) }
        assertNull(group.error, "stream fetch failed: ${group.error}")
        assertEquals(4, group.streams.size, "all four streams parse")
        assertTrue(server.requests.any { it.path == "/s/stream/movie/tt0133093.json" }, "the stream path: ${server.requests}")

        fun download(id: String, sourceUrl: String, torrent: DownloadTorrentSource? = null) = DownloadItem(
            id = id, contentType = "movie", parentMetaId = "tt0133093", parentMetaType = "movie", videoId = "tt0133093",
            title = "Movie", streamTitle = "Movie", providerName = "Sim S", sourceUrl = sourceUrl, torrent = torrent,
            fileName = "movie.mkv", status = DownloadStatus.Completed, createdAtEpochMs = 1L, updatedAtEpochMs = 1L,
        )
        fun entry(item: DownloadItem) =
            DownloadedStreamIndex.Entry(item, item.toLocalStream("file:///data/${item.id}.mkv", "movie", "Downloaded"))

        val index = DownloadedStreamIndex(
            listOf(
                entry(download("d1", "$direct/")),
                entry(download("d2", "magnet:?xt=urn:btih:abcdef0123456789abcdef0123456789abcdef01", DownloadTorrentSource("abcdef0123456789abcdef0123456789abcdef01", fileIdx = 2))),
            ),
        )
        val byName = group.streams.associateBy { it.name }
        assertNotNull(index.match(byName.getValue("Direct")), "same link, other case of the scheme and a fragment, matches the download with a trailing slash")
        assertNotNull(index.match(byName.getValue("Torrent A")), "same info hash and file index matches")
        assertNull(index.match(byName.getValue("Torrent B")), "another file of the same torrent is not the downloaded file")
        assertNull(index.match(byName.getValue("Other")), "an unrelated link does not match")
    }
}
