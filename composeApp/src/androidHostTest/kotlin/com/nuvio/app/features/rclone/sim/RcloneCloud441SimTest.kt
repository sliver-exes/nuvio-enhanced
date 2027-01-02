package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.downloads.DownloadArtworkBackfill
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.details.MetaDetailsParser
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.rclone.*
import com.sun.net.httpserver.HttpServer
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * 4.4.1 cloud fixes over a real rclone 1.76.0 (fixtures on sim-mut, listed by the real rcd with --tpslimit 12):
 * the folder playlist of a file opened from a folder (natural order, auto-next), a folder saved in the Library opening
 * and listing, and the poster a download lacked resolved afterwards through a real HTTP details server.
 */
class RcloneCloud441SimTest {
    @Before
    fun needsRcd() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job sim)", SimEnv.configured)
    }

    private val remote = "sim-mut"
    private val lectures = listOf(1, 2, 3, 10, 11, 12)

    private fun fixture(folder: String) =
        MutFixture(folder, lectures.reversed().map { "Lecture $it.mp4" } + listOf("Lecture notes.txt", "extras/Bonus 1.mp4"))

    @Test
    fun d1_siblingsOfARealFolderPlayInNaturalNumberOrder() = runBlocking {
        fixture("c441-d1").use { fx ->
            val store = SimIndexStore()
            val children = SimApp.folderChildren(store, remote, fx.path(""))
            val names = RcloneSiblings.ordered(children.videos).map { it.name }
            assertEquals(lectures.map { "Lecture $it.mp4" }, names)
            assertEquals(listOf("extras"), children.folders)
            scenario("D1", "real rclone listing of 6 lecture files written in reverse: siblings order 1, 2, 3, 10, 11, 12 (not 1, 10, 11, 12, 2, 3)")
        }
    }

    @Test
    fun d2_autoNextAdvancesToTheNextSiblingAndStopsAtTheEnd() = runBlocking {
        fixture("c441-d2").use { fx ->
            val store = SimIndexStore()
            val folder = fx.path("")
            val listing = SimApp.folderChildren(store, remote, folder)
            val tapped = listing.videos.first { it.name == "Lecture 3.mp4" }
            // What the grid does on the tap (RcloneDiscoverGrid, fork:cloud:siblings), then what the title page loads (RclonePlaylist.loadFolder, flat).
            val preview = RcloneSiblings.preview(tapped, listing.videos, tapped.toMetaPreview(RcloneBrowseState()))
            assertEquals("series", preview.type)
            val ref = RcloneItemRef.parse(preview.id)!!
            val parsed = RclonePlaylistRefs.parse(ref) as RclonePlaylistRef.Folder
            assertTrue(parsed.flat)
            assertEquals(folder, parsed.folder)
            val hits = RcloneSiblings.direct(parsed.folder, 1000) { SimApp.folderChildren(store, remote, it) }
            val entries = RclonePlaylists.folderEntries(hits, parsed.seed)
            val meta = RclonePlaylist.meta(ref, ResolvedPlaylist(RclonePaths.name(folder), null, entries))
            assertEquals("${ref.encode()}:1:3", meta.defaultVideoId)
            // The player: play the focused episode, let it end, take the next one, until there is none.
            var at = 3
            val played = arrayListOf(RclonePlaylists.entryFor(entries, 1, at)!!.hit.name)
            while (true) {
                val next = PlayerNextEpisodeRules.resolveNextEpisode(meta.videos, 1, at) ?: break
                played += RclonePlaylists.entryFor(entries, next.season!!, next.episode!!)!!.hit.name
                at = next.episode!!
            }
            assertEquals(listOf(3, 10, 11, 12).map { "Lecture $it.mp4" }, played)
            assertTrue(hits.none { it.path.contains("extras/") }, "the subfolder's video is not a sibling")
            scenario("D2", "file 3 of 12-style folder opened from the listing: auto-next plays 3, 10, 11, 12 on real rclone; the subfolder video is not a sibling")
        }
    }

    @Test
    fun d3_aFolderSavedInTheLibraryOpensAndListsItsFiles() = runBlocking {
        fixture("c441-d3").use { fx ->
            val store = SimIndexStore()
            val folder = fx.path("")
            // "Add to library" on the folder card, then the tap in the Library.
            val saved = CloudCards.plainFolder(remote, folder).toLibraryItem()
            assertEquals("folder", saved.type)
            val target = assertNotNull(RcloneLibraryFolders.target(saved.id, listOf(remote)))
            assertEquals("cloud:$remote", target.catalogKey)
            val (openRemote, openFolder) = assertNotNull(RcloneDiscover.resolve(target.scope, target.path))
            assertEquals(remote to folder, openRemote to openFolder)
            val view = SimApp.folderView(store, openRemote, openFolder)
            assertEquals(lectures.map { "Lecture $it.mp4" }.toSet(), view.videos.map { it.name }.toSet())
            assertEquals(listOf("extras"), view.folders)
            // Under "All active" the path starts with the remote and lists the same folder.
            val all = assertNotNull(RcloneLibraryFolders.target(saved.id, emptyList()))
            assertEquals(remote to folder, RcloneDiscover.resolve(all.scope, all.path))
            scenario("D3", "folder saved to the Library: its id opens Discover > Cloud at sim-mut/c441-d3 and the real listing shows its 6 videos and the subfolder")
        }
    }

    @Test
    fun d4_aPosterMissingAtQueueTimeIsResolvedLaterFromARealDetailsServer() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        server.createContext("/meta/") { exchange ->
            asked += exchange.requestURI.path
            val id = exchange.requestURI.path.substringAfterLast('/').removeSuffix(".json")
            val body = """{"meta":{"id":"$id","type":"movie","name":"Film $id","poster":"https://img.example/$id.jpg","background":"https://img.example/$id-bg.jpg"}}"""
                .toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            fun queued(id: String) = DownloadItem(
                id = "dl-$id", contentType = "movie", parentMetaId = id, parentMetaType = "movie", videoId = id, title = "Film $id",
                streamTitle = "", providerName = "", sourceUrl = "$base/f.mkv", fileName = "$id.mkv", status = DownloadStatus.Completed,
                createdAtEpochMs = 0L, updatedAtEpochMs = 0L,
            )
            val before = listOf(queued("tt0001"), queued("tt0002"))
            assertTrue(before.all { it.poster == null })
            val resolved = HashMap<String, com.nuvio.app.features.downloads.ResolvedArtwork>()
            DownloadArtworkBackfill.resolve(
                items = before,
                lookup = { type, id ->
                    val connection = URL("$base/meta/$type/$id.json").openConnection() as HttpURLConnection
                    try {
                        MetaDetailsParser.parse(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
                    } finally {
                        connection.disconnect()
                    }
                },
                apply = { id, art -> resolved[id] = art },
            )
            val after = before.map { item -> resolved[item.id]?.let { DownloadArtworkBackfill.merge(item, it) } ?: item }
            assertEquals(listOf("https://img.example/tt0001.jpg", "https://img.example/tt0002.jpg"), after.map { it.poster })
            assertEquals("https://img.example/tt0001-bg.jpg", after.first().background)
            assertEquals(2, asked.size)
            scenario("D5", "downloads queued with no poster: the later lookup against a real HTTP details server fills poster and background, one request per title")
        } finally {
            server.stop(0)
        }
    }
}
