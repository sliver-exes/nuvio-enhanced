package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RcloneCardMenuTest {
    private val file = IndexHit("r", "Movies/Heat (1995).mkv", "Heat (1995).mkv", 100L, "Heat", 1995, null, null, "")
    private val movie = CloudCard(RcloneItemRef("r", file.path).encode(), CloudCardKind.Movie, "r", file.path, "Heat", 1995, anchor = file)
    private val movieNoFile = CloudCard(RcloneItemRef("r", "x.mkv").encode(), CloudCardKind.Movie, "r", "x.mkv", "X", null)
    private val titleSeries = CloudCard(RclonePlaylistRefs.seriesRef("r", "dark").encode(), CloudCardKind.Series, "r", "Shows/Dark/S01E01.mkv", "Dark", 2017)
    private val folderSeries = CloudCard(
        RclonePlaylistRefs.folderRef("r", "Shows/Andor", null, hinted = true).encode(), CloudCardKind.Series, "r", "Shows/Andor", "Andor", 2022,
    )
    private val folder = CloudCard(RcloneCloudIds.folderId("r", "Docs"), CloudCardKind.Folder, "r", "Docs", "Docs", null)

    private class FakeHost(
        var inLibrary: Boolean = false,
        var watched: Boolean = false,
        override val select: ((CloudCard) -> Unit)? = null,
    ) : RcloneCardActionsHost {
        val calls = mutableListOf<String>()
        override fun isInLibrary(card: CloudCard) = inLibrary
        override fun isWatched(card: CloudCard) = watched
        override fun addToLibrary(card: CloudCard) { calls += "add:${card.id}" }
        override fun removeFromLibrary(card: CloudCard) { calls += "remove:${card.id}" }
        override fun markWatched(card: CloudCard): CloudMarkResult { calls += "watched:${card.id}"; return CloudMarkResult(1, false) }
        override fun markUnwatched(card: CloudCard): CloudMarkResult { calls += "unwatched:${card.id}"; return CloudMarkResult(1, false) }
        override fun download(card: CloudCard) { calls += "download:${card.id}" }
    }

    private class FakePort(var inLibrary: Boolean = false) : CloudActionsPort {
        val calls = mutableListOf<String>()
        var addedMeta: StoredOfflineMeta? = null
        override fun isInLibrary(card: CloudCard) = inLibrary
        override fun addToLibrary(card: CloudCard, meta: StoredOfflineMeta?) { calls += "add:${card.id}"; addedMeta = meta }
        override fun removeFromLibrary(card: CloudCard) { calls += "remove:${card.id}" }
        override fun markWatched(card: CloudCard): CloudMarkResult { calls += "watched:${card.id}"; return CloudMarkResult(3, true) }
        override fun markUnwatched(card: CloudCard): CloudMarkResult { calls += "unwatched:${card.id}"; return CloudMarkResult(3, false) }
    }

    // Which rows

    @Test
    fun aMovieGetsLibraryWatchedAndDownloadRows() {
        assertEquals(
            listOf(CardMenuAction.AddToLibrary, CardMenuAction.MarkWatched, CardMenuAction.Download),
            RcloneCardMenuLogic.actions(movie, FakeHost()),
        )
    }

    @Test
    fun rowsFlipWithTheCardState() {
        assertEquals(
            listOf(CardMenuAction.RemoveFromLibrary, CardMenuAction.MarkUnwatched, CardMenuAction.Download),
            RcloneCardMenuLogic.actions(movie, FakeHost(inLibrary = true, watched = true)),
        )
    }

    @Test
    fun aFolderCardHasNoWatchedRowButCanBeAddedAndDownloaded() {
        assertEquals(
            listOf(CardMenuAction.AddToLibrary, CardMenuAction.Download),
            RcloneCardMenuLogic.actions(folder, FakeHost()),
        )
    }

    @Test
    fun selectIsOfferedOnlyWhereTheScreenHasASelectionMode() {
        assertTrue(CardMenuAction.Select !in RcloneCardMenuLogic.actions(movie, FakeHost()))
        assertTrue(CardMenuAction.Select in RcloneCardMenuLogic.actions(movie, FakeHost(select = {})))
    }

    @Test
    fun aMovieWithoutItsFileRowHasNoDownloadRow() {
        assertTrue(CardMenuAction.Download !in RcloneCardMenuLogic.actions(movieNoFile, FakeHost()))
    }

    // What a row does

    @Test
    fun everyRowCallsTheHostOnce() {
        val picked = mutableListOf<String>()
        val host = FakeHost(select = { picked += it.id })
        for (action in CardMenuAction.entries) RcloneCardMenuLogic.perform(action, movie, host)
        assertEquals(
            listOf("add:${movie.id}", "remove:${movie.id}", "watched:${movie.id}", "unwatched:${movie.id}", "download:${movie.id}"),
            host.calls,
        )
        assertEquals(listOf(movie.id), picked)
    }

    // The default host forwards to the actions port (RcloneCloudActions in the app)

    private fun newHost(port: CloudActionsPort, downloads: MutableList<CloudDownloadTarget> = mutableListOf(), meta: Map<String, StoredOfflineMeta> = emptyMap()) =
        DefaultRcloneCardActionsHost(
            port = port,
            watchedOf = { it.id == movie.id },
            metaOf = { meta[it] },
            downloader = { downloads += it },
        )

    @Test
    fun defaultHostForwardsLibraryAndWatchedCallsToTheActions() {
        val port = FakePort(inLibrary = true)
        val host = newHost(port)
        assertTrue(host.isInLibrary(movie))
        assertTrue(host.isWatched(movie))
        host.removeFromLibrary(movie)
        val marked = host.markWatched(titleSeries)
        host.markUnwatched(titleSeries)
        assertEquals(listOf("remove:${movie.id}", "watched:${titleSeries.id}", "unwatched:${titleSeries.id}"), port.calls)
        assertEquals(3, marked.count)
        assertTrue(marked.truncated)
    }

    @Test
    fun addToLibraryPassesTheEnrichedMetaWhenThereIsOne() {
        val enriched = StoredOfflineMeta(showId = movie.id, title = "Heat", type = "movie", poster = "p")
        val port = FakePort()
        newHost(port, meta = mapOf(movie.id to enriched)).addToLibrary(movie)
        assertSame(enriched, port.addedMeta)
        val bare = FakePort()
        newHost(bare).addToLibrary(movie)
        assertEquals(null, bare.addedMeta)
        assertEquals(listOf("add:${movie.id}"), bare.calls)
    }

    @Test
    fun defaultHostDownloadGoesToTheCardsTarget() {
        val downloads = mutableListOf<CloudDownloadTarget>()
        val host = newHost(FakePort(), downloads)
        host.download(movie)
        host.download(folder)
        assertEquals(2, downloads.size)
        assertTrue(downloads[0] is CloudDownloadTarget.Files)
        assertTrue(downloads[1] is CloudDownloadTarget.Folder)
    }

    // Download targets

    @Test
    fun downloadTargetsByCardKind() {
        val files = cloudDownloadTarget(movie) as CloudDownloadTarget.Files
        assertEquals("r", files.remote)
        assertSame(file, files.hits.single())

        assertEquals(CloudDownloadTarget.None, cloudDownloadTarget(movieNoFile))

        val dir = cloudDownloadTarget(folder) as CloudDownloadTarget.Folder
        assertEquals("r" to "Docs", dir.remote to dir.folder)

        val seriesFolder = cloudDownloadTarget(folderSeries) as CloudDownloadTarget.Folder
        assertEquals("r" to "Shows/Andor", seriesFolder.remote to seriesFolder.folder)

        val byTitle = cloudDownloadTarget(titleSeries) as CloudDownloadTarget.Series
        assertEquals("Dark", byTitle.request.title)
        assertEquals(null, byTitle.request.season)
    }
}
