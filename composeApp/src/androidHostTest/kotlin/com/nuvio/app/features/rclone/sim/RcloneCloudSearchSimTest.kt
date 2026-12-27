package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.rclone.*
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * Cloud-only search, scenarios S1 to S5 of DESIGN.md section 6b, over a real rclone 1.76.0 (fixtures on sim-mut, indexed by
 * the real indexer). S6 (no addon search, only cloud ids) is in RcloneCloudSearchTest. Each scenario prints "SCENARIO Sn ok".
 */
class RcloneCloudSearchSimTest {
    @Before
    fun needsRcd() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job rclone-sim)", SimEnv.configured)
    }

    private val remote = "sim-mut"
    private val files = listOf("Movies/Heat (1995).mkv", "Shows/Heat Wave/S01E01.mkv", "Shows/Other/Heat.S01E01.mkv", "Shows2/Heat Z.mkv")

    private fun search(source: SimSearchSource, folder: String, query: String = "heat") =
        runBlocking { RcloneCloudSearch.run(CloudSearchScope(remote, folder), query, source) }

    @Test
    fun s1_indexedSearchIsScopedToTheFolderAndItsSubfolders() {
        MutFixture("cl-s1", files).use { fx ->
            val (store, _) = indexed(remote)
            val source = SimSearchSource(store, listOf(remote))
            fun at(folder: String) = filesOf(search(source, fx.path(folder)).cards)
            assertEquals(setOf(fx.path("Shows/Heat Wave/S01E01.mkv")), at("Shows/Heat Wave"))
            assertEquals(setOf(fx.path("Shows/Heat Wave/S01E01.mkv"), fx.path("Shows/Other/Heat.S01E01.mkv")), at("Shows"))
            assertEquals(files.map { fx.path(it) }.toSet(), at(""))
            assertEquals(setOf(fx.path("Shows2/Heat Z.mkv")), at("Shows2"))
            assertTrue(source.liveCalls.isEmpty(), "an indexed remote makes no rclone call: ${source.liveCalls}")
            scenario("S1", "heat scoped to Shows/Heat Wave=1, Shows=2, root=4 files; Shows2 not matched by prefix Shows; 0 live calls")
        }
    }

    @Test
    fun s2_anUnindexedRemoteIsReadLiveOnceUnderTheTpsLimit() {
        MutFixture("cl-s2", files).use { fx ->
            val source = SimSearchSource(SimIndexStore(), listOf(remote))
            fun at(folder: String) = search(source, fx.path(folder))
            val shows = at("Shows")
            assertEquals(setOf(fx.path("Shows/Heat Wave/S01E01.mkv"), fx.path("Shows/Other/Heat.S01E01.mkv")), filesOf(shows.cards))
            assertEquals(listOf(remote to fx.path("Shows")), source.liveCalls, "one recursive list for the scope")
            assertEquals(listOf(remote), shows.liveFrom)
            assertFalse(shows.incomplete)
            assertEquals(files.map { fx.path(it) }.toSet(), filesOf(at("").cards))
            assertEquals(12.0, RcloneBridge.DEFAULT_TPS_LIMIT, "every rclone call of the bridge carries --tpslimit 12 (SimEnv.bridge reads it back)")
            scenario("S2", "unindexed remote: scoped and root queries return the same sets as the index, one recursive list per query, tpslimit 12")
        }
    }

    @Test
    fun s3_aFolderTheIndexHasNotListedIsReadLiveAndAFailureFallsBackToTheIndex() {
        MutFixture("cl-s3", files).use { fx ->
            val (store, _) = indexed(remote)
            val shows = fx.path("Shows")
            val source = SimSearchSource(store, listOf(remote), unlisted = setOf(shows))
            assertEquals(2, filesOf(search(source, shows).cards).size)
            assertEquals(listOf(remote to shows), source.liveCalls, "live for the unlisted folder only")
            assertEquals(1, filesOf(search(source, fx.path("Movies")).cards).size)
            assertEquals(1, source.liveCalls.size, "a listed folder makes no live call")
            source.liveFails = true
            val failed = search(source, shows)
            assertTrue(failed.incomplete, "a failed live call says incomplete")
            assertTrue(failed.liveFrom.isEmpty())
            assertEquals(2, filesOf(failed.cards).size, "the index rows stand")
            scenario("S3", "partial index: live for the unlisted folder only; injected failure gives index rows plus the incomplete flag")
        }
    }

    @Test
    fun s4_unicodeDeepPathsAndAliasDuplicates() {
        val deep = (1..10).joinToString("/") { "d$it" }
        MutFixture(
            "cl-s4",
            listOf("Café Ünïcode/Ñandú Heat (2020).mkv", "$deep/Deep Heat.mkv", "$deep/Other.mkv"),
        ).use { fx ->
            val (store, _) = indexed(remote)
            val source = SimSearchSource(store, listOf(remote))
            assertEquals(setOf(fx.path("Café Ünïcode/Ñandú Heat (2020).mkv")), filesOf(search(source, fx.path("Café Ünïcode"), "ñandú").cards))
            assertEquals(setOf(fx.path("$deep/Deep Heat.mkv")), filesOf(search(source, fx.path("d1/d2/d3/d4/d5"), "deep").cards))
            assertEquals(setOf(fx.path("$deep/Deep Heat.mkv")), filesOf(search(source, fx.path(deep), "deep").cards))
        }
        // The alias remote shows the Movies folder of sim-plain a second time: one card per file, on the first remote.
        val movie = SimFixtures.alias().videos.first()
        val title = RcloneNameParser.parse(RclonePaths.name(movie)).title
        val word = RcloneNameParser.normalizeTitle(title).split(' ').firstOrNull { it.length >= 3 } ?: title
        val both = SimIndexStore()
        indexed("sim-plain", both)
        indexed("sim-alias", both)
        val source = SimSearchSource(both, listOf("sim-plain", "sim-alias"))
        val result = runBlocking { RcloneCloudSearch.run(CloudSearchScope(null, ""), word, source) }
        assertTrue(result.cards.any { it.remote == "sim-plain" }, "the plain remote answers")
        assertTrue(result.cards.none { it.remote == "sim-alias" }, "the alias copy of a plain file is not shown twice: ${result.cards.map { it.remote to it.path }}")
        scenario("S4", "unicode and 10-level-deep scopes found; a file under an alias and its upstream shows once")
    }

    @Test
    fun s5_anExcludedFolderNeverAppears() {
        MutFixture("cl-s5", files).use { fx ->
            val (store, _) = indexed(remote)
            val prefs = RcloneBrowseState(exclude = mapOf(remote to listOf(fx.path("Shows/Other"))))
            val indexSource = SimSearchSource(store, listOf(remote), prefs)
            val liveSource = SimSearchSource(SimIndexStore(), listOf(remote), prefs)
            for (source in listOf(indexSource, liveSource)) {
                val found = filesOf(search(source, fx.path("Shows")).cards)
                assertEquals(setOf(fx.path("Shows/Heat Wave/S01E01.mkv")), found)
            }
            scenario("S5", "excluded folder Shows/Other absent from indexed and live scoped results")
        }
    }
}
