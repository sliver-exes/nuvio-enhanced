package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** A source over a list of hits: the index answers by the rule, the live listing is the same list, and every call is counted. */
private class FakeSource(
    private val hits: List<IndexHit>,
    override val remotes: List<String> = listOf("r"),
    private val listed: Boolean = true,
    private val complete: Boolean = true,
    private val liveFails: Boolean = false,
    private val prefs: RcloneBrowseState = RcloneBrowseState(),
) : CloudSearchSource {
    var indexCalls = 0
    val liveCalls = ArrayList<Pair<String, String>>()

    override suspend fun searchUnder(query: String, remotes: List<String>, folder: String, limit: Int): List<IndexHit> {
        indexCalls++
        return hits.filter { it.remote in remotes && RcloneCloudSearch.isUnder(it.path, folder) && RcloneCloudSearch.matches(it, query) }.take(limit)
    }

    override suspend fun folderListed(remote: String, folder: String) = listed
    override suspend fun indexIncomplete(remote: String) = !complete
    override suspend fun listLive(remote: String, folder: String): List<IndexHit>? {
        liveCalls += remote to folder
        return if (liveFails) null else hits.filter { it.remote == remote }
    }

    override fun prefs() = prefs
}

private fun hit(path: String, remote: String = "r") = RcloneLiveLogic.hitFor(remote, path, 10)

private val fixture = listOf(
    hit("Movies/Heat (1995).mkv"), hit("Shows/Heat Wave/S01E01.mkv"), hit("Shows/Other/Heat.S01E01.mkv"), hit("Shows2/Heat Z.mkv"),
)

private fun files(result: CloudSearchResult): Set<String> = result.cards.flatMap { card ->
    when (card.kind) {
        CloudCardKind.Movie -> listOf(card.path)
        CloudCardKind.Series -> card.episodes.map { it.path }
        CloudCardKind.Folder -> emptyList()
    }
}.toSet()

class RcloneCloudSearchTest {
    @Test
    fun aQueryNeedsTwoCharactersAndEveryWordMustBeInTheNameOrItsFolder() {
        assertFalse(RcloneCloudSearch.isRunnable(" h "))
        assertTrue(RcloneCloudSearch.isRunnable("he"))
        val h = hit("Shows/Heat Wave/S01E01.mkv")
        assertTrue(RcloneCloudSearch.matches(h, "heat"))
        assertTrue(RcloneCloudSearch.matches(h, "wave s01e01"))
        assertFalse(RcloneCloudSearch.matches(h, "heat cold"))
        assertFalse(RcloneCloudSearch.matches(h, "   "))
    }

    @Test
    fun theFolderScopeStopsOnAFolderBoundary() {
        assertTrue(RcloneCloudSearch.isUnder("Shows/a.mkv", "Shows"))
        assertFalse(RcloneCloudSearch.isUnder("Shows2/a.mkv", "Shows"))
        assertTrue(RcloneCloudSearch.isUnder("anything/a.mkv", ""))
    }

    @Test
    fun scopedSearchReturnsOnlyFilesInsideTheFolder() = runTest {
        val source = FakeSource(fixture)
        assertEquals(setOf("Shows/Heat Wave/S01E01.mkv"), files(RcloneCloudSearch.run(CloudSearchScope("r", "Shows/Heat Wave"), "heat", source)))
        assertEquals(
            setOf("Shows/Heat Wave/S01E01.mkv", "Shows/Other/Heat.S01E01.mkv"),
            files(RcloneCloudSearch.run(CloudSearchScope("r", "Shows"), "heat", source)),
        )
        assertEquals(4, files(RcloneCloudSearch.run(CloudSearchScope("r", ""), "heat", source)).size)
        assertTrue(source.liveCalls.isEmpty())
    }

    @Test
    fun anUnlistedFolderIsReadLiveOnceAndFilteredWithTheSameRule() = runTest {
        val source = FakeSource(fixture, listed = false)
        val result = RcloneCloudSearch.run(CloudSearchScope("r", "Shows"), "heat", source)
        assertEquals(listOf("r" to "Shows"), source.liveCalls)
        assertEquals(setOf("Shows/Heat Wave/S01E01.mkv", "Shows/Other/Heat.S01E01.mkv"), files(result))
        assertEquals(listOf("r"), result.liveFrom)
        assertFalse(result.incomplete)
        assertEquals(0, source.indexCalls)
    }

    @Test
    fun aFailedLiveCallFallsBackToTheIndexAndSaysIncomplete() = runTest {
        val source = FakeSource(fixture, listed = false, liveFails = true)
        val result = RcloneCloudSearch.run(CloudSearchScope("r", "Shows"), "heat", source)
        assertTrue(result.incomplete)
        assertTrue(result.liveFrom.isEmpty())
        assertEquals(2, files(result).size)
        assertEquals(1, source.indexCalls)
    }

    @Test
    fun anIncompleteIndexAlsoAsksTheRemote() = runTest {
        val source = FakeSource(fixture, complete = false)
        RcloneCloudSearch.run(CloudSearchScope("r", ""), "heat", source)
        assertEquals(1, source.liveCalls.size)
    }

    @Test
    fun excludedFoldersNeverAppear() = runTest {
        val prefs = RcloneBrowseState(exclude = mapOf("r" to listOf("Shows/Other")))
        for (listed in listOf(true, false)) {
            val result = RcloneCloudSearch.run(CloudSearchScope("r", "Shows"), "heat", FakeSource(fixture, listed = listed, prefs = prefs))
            assertEquals(setOf("Shows/Heat Wave/S01E01.mkv"), files(result), "listed=$listed")
        }
    }

    @Test
    fun aFolderWhoseNameMatchesGivesAFolderCard() = runTest {
        val source = FakeSource(listOf(hit("Docs/Heatwave notes/a.mkv"), hit("Docs/Heatwave notes/b.mkv")))
        val result = RcloneCloudSearch.run(CloudSearchScope("r", "Docs"), "heatwave", source)
        assertEquals(listOf(RcloneCloudIds.folderId("r", "Docs/Heatwave notes")), result.cards.filter { it.kind == CloudCardKind.Folder }.map { it.id })
    }

    @Test
    fun aShortQueryOrAnOffRemoteGivesNothing() = runTest {
        val source = FakeSource(fixture)
        assertTrue(RcloneCloudSearch.run(CloudSearchScope("r", ""), "h", source).cards.isEmpty())
        assertTrue(RcloneCloudSearch.run(CloudSearchScope("off", ""), "heat", source).cards.isEmpty())
        assertEquals(0, source.indexCalls)
    }

    /** S6: a cloud search only ever answers with cloud ids, from the cloud source; there is no addon in its signature. */
    @Test
    fun s6_aCloudSearchReturnsOnlyCloudIds() = runTest {
        val result = RcloneCloudSearch.run(CloudSearchScope(null, ""), "heat", FakeSource(fixture))
        assertTrue(result.cards.isNotEmpty())
        assertTrue(result.cards.all { RcloneItemRef.isRcloneId(it.id) })
    }
}
