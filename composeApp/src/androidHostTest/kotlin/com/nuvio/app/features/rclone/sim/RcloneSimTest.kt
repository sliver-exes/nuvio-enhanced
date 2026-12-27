package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.rclone.*
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * The simulation scenarios (SIM-SPEC.md, 2026-12-27). Each one drives the app's real rclone code against a real
 * rclone 1.76.0 and asserts what the user sees, with the fixtures on disk as the oracle. A scenario that fails on the
 * current code is wrapped in [KnownBug.expect] with the id and the cause; see ~/claude-tmp/nuvio-rclone/SIM.md.
 */
class RcloneSimTest {
    @Before
    fun needsRcd() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job rclone-sim)", SimEnv.configured)
    }

    private companion object {
        /** RcloneLibrary.listForDownload lists at most MAX_LIST_DEPTH levels and keeps only page.entries. */
        const val DEPTH_8 = "listForDownload lists MAX_LIST_DEPTH = 8 levels (RcloneRpcPolicy.kt:39, RcloneLibrary.kt:431) and keeps only page.entries (RcloneLibrary.kt:436): files deeper are dropped"

        val SERIES_FILES = setOf(
            "Gamma.S01E01.1080p.mkv", "Gamma.S01E02.1080p.mkv", "Gamma.S02E01.1080p.mkv", "05 Pilot.mkv", "06 Second.mkv",
        )
        val SERIES_PATHS = setOf(
            "Series/Gamma/Season 1/Gamma.S01E01.1080p.mkv", "Series/Gamma/Season 1/Gamma.S01E02.1080p.mkv",
            "Series/Gamma/Season 2/Gamma.S02E01.1080p.mkv", "Series/Hinted/Season 2/05 Pilot.mkv", "Series/Hinted/Season 2/06 Second.mkv",
        )
    }

    // ---- 0. the harness itself ------------------------------------------------------------------------------------

    @Test
    fun s0_theBridgeReachesTheRealRcloneAndSeesTheFixtureRemotes() {
        runBlocking {
            val version = SimEnv.bridge.rpc(RcloneRpcPolicy.VERSION)
            assertTrue("v1.76.0" in version, version)
            val names = SimEnv.bridge.remoteNames().toSet()
            val wanted = setOf("sim-plain", "sim-combine", "sim-crypt", "sim-alias", "sim-up1", "sim-up2", "sim-up3")
            assertTrue(names.containsAll(wanted), "remotes: $names")
        }
    }

    @Test
    fun s0b_aBase64ConfImportsAndRcdListsItsRemotes() {
        val conf = File(SimEnv.configPath).readText()
        val encoded = kotlin.io.encoding.Base64.Default.encode(conf.toByteArray(Charsets.UTF_8))
        // A paste box wraps long lines; the wrapped text must read the same.
        val wrapped = encoded.chunked(76).joinToString("\n")
        val expected = RcloneRemotes.parse(conf).map { it.name }.toSet()
        assertTrue(expected.isNotEmpty(), "the sim conf has remotes")
        for ((label, input) in listOf("base64" to encoded, "wrapped base64" to wrapped)) {
            val resolved = RcloneConfigText.resolve(input)
            assertNotNull(resolved, "$label decodes to a conf")
            assertEquals(conf, resolved, "$label decodes to the same conf text")
            assertEquals(expected, RcloneRemotes.parse(resolved).map { it.name }.toSet(), "$label remotes")
        }
        // What rcd reads from the conf on disk is the same set the app takes from the decoded text.
        runBlocking {
            assertEquals(expected, SimEnv.bridge.remoteNames().toSet(), "remotes rcd lists for the config")
        }
    }

    // ---- 1. every remote type indexes every file and folder -------------------------------------------------------

    private fun checkIndex(remote: String, oracle: SimFixtures.Oracle) {
        val out = SimIndex.run(remote)
        val store = out.store
        val entries = store.entries(remote)
        val videos = entries.count { it.kind == INDEX_KIND_VIDEO }
        assertEquals(oracle.videos.size, videos, "video files in the index of $remote (${out.result.summary()})")
        assertEquals(oracle.subtitles.size, entries.count { it.kind == INDEX_KIND_SUBTITLE }, "subtitle files in the index of $remote")
        assertEquals(oracle.others.size, entries.count { it.kind == INDEX_KIND_OTHER }, "other files in the index of $remote")
        assertEquals(oracle.videos.size.toLong(), store.status(remote).files, "the status line count of $remote")
        assertEquals(oracle.dirs.size, (store.listedFolders(remote) - "").size, "folders listed for $remote")
        assertSameSet("files of $remote", oracle.files, store.paths(remote))
        assertSameSet("folders of $remote", oracle.dirs, store.listedFolders(remote) - "")
        assertTrue(out.result.complete, "the run of $remote is complete")
    }

    @Test
    fun s1_plainRemoteIndexesEveryFileAndFolder() {
        run { checkIndex("sim-plain", SimFixtures.named("plain")) }
    }

    @Test
    fun s1_combineIndexHoldsEveryFile_upstreamsAreHiddenAndOff() {
        // sim-up1..3 are never selected in this test: the indexer takes a remote name, nothing about the app's hide/OFF state.
        run {
            checkIndex("sim-combine", SimFixtures.combine())
        }
    }

    @Test
    fun s1_cryptRemoteIndexesEveryFileAndFolder() {
        run { checkIndex("sim-crypt", SimFixtures.crypt()) }
    }

    @Test
    fun s1_aliasRemoteIndexesEveryFileAndFolder() {
        run { checkIndex("sim-alias", SimFixtures.alias()) }
    }

    @Test
    fun s1_tenLevelsOfNestingAreIndexed() {
        run { checkIndex("sim-deep", SimFixtures.named("deep")) }
    }

    @Test
    fun s1_fiveThousandSmallFilesAreIndexedUnderTheirRealPaths() {
        run { checkIndex("sim-many", SimFixtures.named("many")) }
    }

    @Test
    fun s1_unicodeAndSpaceNamesAreIndexedUnderTheirRealPaths() {
        run { checkIndex("sim-unicode", SimFixtures.named("unicode")) }
    }

    @Test
    fun s1_aFolderWithOnlyArchivesIndexesThemAsOtherFiles() {
        checkIndex("sim-archives", SimFixtures.named("archives"))
    }

    @Test
    fun s1_anEmptyRemoteIndexesNothingAndSaysSo() {
        val out = SimIndex.run("sim-empty")
        assertTrue(out.result.rootEmpty, "the root listing came back empty")
        assertEquals(0, out.store.paths("sim-empty").size)
        assertTrue(out.result.complete)
    }

    @Test
    fun s1_theWireShapeOfASubfolderListingIsRelativeToTheListedFolder() {
        // The smallest repro of RC-PATH-PREFIX: one one-level listing of Movies through the real BridgeIndexSource.
        run {
            val page = runBlocking { BridgeIndexSource(SimEnv.bridge).list("sim-plain", "Movies", recursive = false) }
            assertSameSet("folders of Movies", setOf("Movies/Alpha (2001)", "Movies/Beta (2002)"), page.folders.toSet())
        }
    }

    // ---- 2. unindexed or empty-index folder: live browse ------------------------------------------------------------

    @Test
    fun s2_anUnindexedFolderIsBrowsedLiveAndWrittenThrough() {
        runBlocking {
            val store = SimIndexStore()
            val root = SimApp.folderView(store, "sim-plain", "")
            assertEquals("sim-plain", root.liveFrom)
            assertEquals(listOf("Movies", "Series", "with space"), root.folders)
            assertEquals(listOf("root.mkv"), root.videos.map { it.name })
            val movies = SimApp.folderView(store, "sim-plain", "Movies")
            assertEquals("sim-plain", movies.liveFrom)
            assertEquals(listOf("Alpha (2001)", "Beta (2002)"), movies.folders)
            assertTrue(movies.videos.isEmpty())
            // Write-through: the next visit reads the index, with the same rows.
            assertTrue(store.folderListed("sim-plain", "Movies"))
            val again = SimApp.folderView(store, "sim-plain", "Movies")
            assertNull(again.liveFrom)
            assertEquals(movies.folders, again.folders)
        }
    }

    @Test
    fun s2_anIndexedButEmptyFolderIsCheckedLiveBeforeSayingNoVideos() {
        SimFixtures.resetMut()
        try {
            val out = SimIndex.run("sim-mut")
            assertTrue(out.store.folderListed("sim-mut", "later"), "later/ was listed (empty) by the index run")
            SimFixtures.writeMut("later/new.mkv", "x")
            val view = runBlocking { SimApp.folderView(out.store, "sim-mut", "later") }
            assertEquals(listOf("new.mkv"), view.videos.map { it.name })
            assertEquals("sim-mut", view.liveFrom)
        } finally {
            SimFixtures.resetMut()
        }
    }

    @Test
    fun s2_aCombineFolderHoldingOnlyItsOwnNameOpensTheInnerFolder() {
        runBlocking {
            val view = SimApp.folderView(SimIndexStore(), "sim-combine", "pb-drop")
            assertEquals(listOf("pb-drop"), view.folders)
            assertEquals("pb-drop", RcloneLoneChild.of("sim-combine/pb-drop", view))
        }
    }

    // ---- 3. search and Titles ------------------------------------------------------------------------------------------

    @Test
    fun s3_searchReturnsVideosOnlyDedupedByNameAndSize() {
        run {
            val store = SimIndexStore()
            SimIndex.run("sim-plain", store)
            SimIndex.run("sim-alias", store)
            val order = listOf("sim-plain", "sim-alias")
            val raw = store.search("Alpha", order, 50)
            assertTrue(raw.all { RcloneListing.isVideo(it.name) }, "videos only: ${raw.map { it.name }}")
            val deduped = RcloneIndexDedupe.byNameAndSize(raw, order)
            assertTrue(raw.size > deduped.size, "the fixtures hold the same file more than once (${raw.size} rows)")
            assertEquals(listOf("Alpha.2001.1080p.mkv"), deduped.map { it.name })
            assertEquals("sim-plain", deduped.single().remote, "the first active remote keeps the file")
            assertTrue(store.search("srt", order, 50).isEmpty(), "a subtitle is never a search hit")
        }
    }

    @Test
    fun s3_titlesGroupTheSeriesFromSearchHits() {
        run {
            val store = SimIndexStore()
            SimIndex.run("sim-plain", store)
            val hits = RcloneIndexDedupe.byNameAndSize(store.search("Gamma", listOf("sim-plain"), 50), listOf("sim-plain"))
            val titles = RcloneTitles.group(hits)
            assertEquals(1, titles.series.size, "series groups")
            assertEquals(3, titles.series.single().episodeCount, "episodes of Gamma")
            assertEquals(listOf(1, 2), titles.series.single().seasons.map { it.first }, "seasons of Gamma")
        }
    }

    // ---- 4. the folder-download plan ---------------------------------------------------------------------------------

    @Test
    fun s4_theDownloadPlanIncludesUnindexedSubfolders() {
        runBlocking {
            val all = RcloneFolderDownloadLogic.select(SimApp.listForDownload("sim-plain", "Series", true), "Series", true, emptySet())
            assertEquals(SERIES_FILES, all.files.map { it.name }.toSet())
            assertEquals(5, all.count)
            val flat = RcloneFolderDownloadLogic.select(SimApp.listForDownload("sim-plain", "Series", false), "Series", false, emptySet())
            assertEquals(0, flat.count, "no video sits right in Series")
        }
    }

    @Test
    fun s4_aWalkOfAFolderTheIndexNeverListedReadsEverySubfolderLive() {
        runBlocking {
            val store = SimIndexStore()
            val found = RclonePlaylists.collectCapped("Series", 1000) { SimApp.folderChildren(store, "sim-plain", it) }
            assertFalse(found.truncated)
            assertSameSet("videos under Series", SERIES_PATHS, found.hits.map { it.path }.toSet())
        }
    }

    @Test
    fun s4_theSeriesTypeHintIsHonouredForLiveListedFiles() {
        runBlocking {
            val store = SimIndexStore()
            val hits = RclonePlaylists.collectCapped("Series", 1000) { SimApp.folderChildren(store, "sim-plain", it) }.hits
            assertSeriesHint(hits)
        }
    }

    private fun assertSeriesHint(hits: List<IndexHit>) {
        val hints = mapOf("Series/Hinted" to FolderHint.Series)
        val adjusted = hits.map { RcloneHints.adjustFor(it, hints) }.associateBy { it.name }
        val pilot = assertNotNull(adjusted["05 Pilot.mkv"], "05 Pilot.mkv is in the plan")
        assertEquals(2 to 5, pilot.season to pilot.episode, "05 Pilot.mkv read as S02E05 under a Series hint")
        val second = assertNotNull(adjusted["06 Second.mkv"], "06 Second.mkv is in the plan")
        assertEquals(2 to 6, second.season to second.episode)
        val gamma = assertNotNull(adjusted["Gamma.S01E02.1080p.mkv"])
        assertEquals(1 to 2, gamma.season to gamma.episode, "a name that already parses keeps its episode")
    }

    @Test
    fun s4_theDownloadListingOfAnUnindexedFolderCarriesTheRealPaths() {
        run {
            val plan = runBlocking { RcloneFolderDownloadLogic.select(SimApp.listForDownload("sim-plain", "Series", true), "Series", true, emptySet()) }
            assertSameSet("paths of the plan", SERIES_PATHS, plan.files.map { it.path }.toSet())
        }
    }

    @Test
    fun s4_theSeriesHintIsHonouredForTheDownloadListing() {
        run {
            assertSeriesHint(runBlocking { SimApp.listForDownload("sim-plain", "Series", true) })
        }
    }

    @Test
    fun s4_aTenLevelFolderIsDownloadedToTheBottom() {
        KnownBug.expect("RC-DEPTH-8", DEPTH_8) {
            val names = runBlocking { SimApp.listForDownload("sim-deep", "", true) }.map { it.name }
            assertEquals(listOf("deep.mkv"), names, "videos of the 10-level folder")
        }
    }

    // ---- 5. queue rules ---------------------------------------------------------------------------------------------------

    @Test
    fun s5_aHiddenRemoteIsOffAndNeverIndexed() {
        val remotes = RcloneRemotes.parse(File(SimEnv.configPath).readText())
        val combine = remotes.single { it.name == "sim-combine" }
        assertTrue(combine.supported)
        assertEquals(listOf("sim-up1", "sim-up2", "sim-up3"), combine.members)
        val hide = applyHide(emptySet(), setOf("sim-combine", "sim-up1"), "sim-up1", hide = true)
        assertEquals(setOf("sim-combine"), hide.selected)
        assertEquals(setOf("sim-up1"), hide.hidden)
        // A hidden remote stays off even when the saved choice lists it; the combine is on without its upstreams.
        assertEquals(setOf("sim-combine"), resolveRcloneSelection(listOf("sim-combine", "sim-up1"), remotes, hidden = setOf("sim-up1")))
        assertEquals(listOf("sim-combine"), RcloneRemotes.alsoIn("sim-up2", remotes, setOf("sim-combine")))
        val (on, off) = selectionChange(setOf("sim-combine"), setOf("sim-combine", "sim-plain"))
        assertEquals(listOf("sim-plain"), on)
        assertTrue(off.isEmpty())
    }

    @Test
    fun s5_switchingARunningRemoteOffEndsItsRunAndKeepsTheRest() {
        var queue = IndexQueue().enqueue("sim-combine", IndexMode.Full).enqueue("sim-plain", IndexMode.Due)
        val (first, afterTake) = queue.takeNext()
        queue = afterTake
        assertEquals("sim-combine", first?.remote)
        assertEquals("sim-combine", queue.running?.remote)
        queue = queue.remove("sim-combine")
        assertNull(queue.running)
        assertEquals(listOf("sim-plain"), queue.waiting.map { it.remote })
    }

    @Test
    fun s5_stopClearsTheLine() {
        val queue = IndexQueue().enqueue("sim-combine", IndexMode.Full).enqueue("sim-plain", IndexMode.Full).takeNext().second
        assertFalse(queue.isEmpty)
        assertTrue(queue.clear().isEmpty)
    }

    @Test
    fun s5_indexNowPreemptsTheRunningRemoteAndRequeuesItBehind() {
        val running = IndexQueue().enqueue("sim-combine", IndexMode.Full).enqueue("sim-plain", IndexMode.Due).takeNext().second
        val preempt = running.prioritize("sim-alias")
        assertTrue(preempt.cancelRunning)
        assertNull(preempt.queue.running)
        assertEquals(listOf("sim-alias", "sim-combine", "sim-plain"), preempt.queue.waiting.map { it.remote })
        assertFalse(running.prioritize("sim-combine").cancelRunning, "the remote already running is left alone")
    }

    @Test
    fun s5_aStoppedRunKeepsItsCheckpointAndTheResumeFinishesTheSameIndex() {
        val remote = "sim-many"
        val reference = SimIndex.run(remote).store.paths(remote)
        val store = SimIndexStore()
        val indexer = SimIndex.indexer(store)
        runBlocking {
            var stopped = false
            var job: Job? = null
            job = launch {
                try {
                    indexer.run(remote, true) { _ ->
                        if (!stopped) {
                            stopped = true
                            job?.cancel()
                        }
                    }
                } catch (e: CancellationException) {
                    // Stop: the checkpoint stays in the store.
                }
            }
            job?.join()
            assertTrue(stopped, "the run reported progress before it was stopped")
            assertEquals(IndexRunState.Running, store.status(remote).state, "a stopped run stays resumable")
            val resumed = indexer.run(remote, true)
            assertTrue(resumed.complete, resumed.summary())
        }
        assertEquals(IndexRunState.Idle, store.status(remote).state)
        assertSameSet("files after stop and resume", reference, store.paths(remote))
    }

    // ---- 6. archive rows in browse --------------------------------------------------------------------------------------------

    @Test
    fun s6_archivesAreRowsInTheLiveBrowseAndTheIndexedBrowse() {
        val rows = setOf("pack.zip", "pack.rar", "pack.7z", "pack.7z.001")
        val store = SimIndex.run("sim-archives").store
        runBlocking {
            val live = SimApp.folderView(SimIndexStore(), "sim-archives", "")
            assertEquals("sim-archives", live.liveFrom)
            assertEquals(rows, live.videos.map { it.name }.toSet(), "live rows (a later part like pack.part2.rar is not a row)")
            assertTrue(live.folders.isEmpty())
            val indexed = SimApp.folderView(store, "sim-archives", "")
            assertNull(indexed.liveFrom, "the folder is read from the index")
            assertEquals(rows, indexed.videos.map { it.name }.toSet(), "indexed rows")
        }
        // Search stays video-only: the archives are not hits.
        assertTrue(store.search("pack", listOf("sim-archives"), 50).isEmpty())
    }

    // ---- 7. a recheck detects add, change and remove --------------------------------------------------------------------------

    private fun changeMut() {
        SimFixtures.writeMut("a.mkv", "xx")
        SimFixtures.writeMut("dir/new.mkv", "x")
        SimFixtures.deleteMut("dir/c.mkv")
    }

    @Test
    fun s7_aRecheckCountsOneAddedOneChangedOneRemoved() {
        SimFixtures.resetMut()
        try {
            val store = SimIndexStore()
            val first = SimIndex.run("sim-mut", store)
            assertEquals(3, first.result.videoFiles, first.result.summary())
            changeMut()
            val second = SimIndex.run("sim-mut", store, full = false)
            assertEquals(1, second.result.added, "added")
            assertEquals(1, second.result.changed, "changed")
            assertEquals(1, second.result.removed, "removed")
            assertEquals(3L, store.status("sim-mut").files)
        } finally {
            SimFixtures.resetMut()
        }
    }

    @Test
    fun s7_afterARecheckTheIndexHoldsTheRealPathsOfTheChangedFolder() {
        SimFixtures.resetMut()
        try {
            run {
                val store = SimIndexStore()
                SimIndex.run("sim-mut", store)
                changeMut()
                SimIndex.run("sim-mut", store, full = false)
                assertSameSet("files of sim-mut after the recheck", SimFixtures.of(SimFixtures.mutDir).files, store.paths("sim-mut"))
            }
        } finally {
            SimFixtures.resetMut()
        }
    }

    // ---- 8. tpslimit --------------------------------------------------------------------------------------------------------------

    @Test
    fun s8_theTpsLimitReadBackIs12() {
        runBlocking {
            assertEquals(12.0, RcloneBridge.DEFAULT_TPS_LIMIT)
            val reply = SimEnv.bridge.rpc(RcloneRpcPolicy.OPTIONS_GET)
            val limit = Json.parseToJsonElement(reply).jsonObject["main"]?.jsonObject?.get("TPSLimit")?.jsonPrimitive?.doubleOrNull
            assertEquals(12.0, limit, "options/get main.TPSLimit of the running rclone")
        }
    }

    @Test
    fun s8_aBridgeThatExpectsAnotherLimitRefusesToStart() {
        runBlocking {
            val other = RcloneBridge(SimEngine(SimEnv.url), 5.0)
            val failure = assertFailsWith<IllegalStateException> { other.initialize(SimEnv.configPath) }
            assertTrue("tpslimit" in failure.message.orEmpty(), failure.message)
        }
    }
}
