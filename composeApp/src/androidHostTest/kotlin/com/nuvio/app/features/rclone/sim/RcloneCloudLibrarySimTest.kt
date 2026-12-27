package com.nuvio.app.features.rclone.sim

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.rclone.*
import com.nuvio.app.features.watched.watchedItemKeys
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume
import org.junit.Before
import org.junit.Test

/**
 * Part A scenarios 1 to 7 of DESIGN.md section 7: the cards built from the rows the real indexer wrote from a real
 * rclone 1.76.0 (fixtures on sim-mut). Each scenario prints "SCENARIO An ok".
 */
class RcloneCloudLibrarySimTest {
    @Before
    fun needsRcd() {
        Assume.assumeTrue("the rclone simulation is not configured (CI job rclone-sim)", SimEnv.configured)
    }

    private val remote = "sim-mut"
    private val none = RcloneBrowseState()

    private fun cardsOf(hits: List<IndexHit>, folders: List<Pair<String, String>> = emptyList()) =
        RcloneCloudLibrary.build(hits, folders, listOf(remote), none)

    @Test
    fun a1_aShowOfSeasonFoldersIsOneSeriesCardAndItsIdIsStable() {
        MutFixture(
            "cl-a1",
            listOf(
                "Show (2020)/Season 1/Show.S01E01.mkv", "Show (2020)/Season 1/Show.S01E02.mkv", "Show (2020)/Season 1/Show.S01E03.mkv",
                "Show (2020)/Season 2/Show.S02E01.mkv", "Show (2020)/Season 2/Show.S02E02.mkv",
            ),
        ).use { fx ->
            val (_, hits) = indexed(remote)
            val mine = hits.filter { it.path.startsWith("cl-a1/") }
            val card = cardsOf(mine).single()
            assertEquals(CloudCardKind.Series, card.kind)
            assertEquals(5, card.episodeCount)
            assertEquals(2, card.seasonCount)
            assertEquals(RclonePlaylistRefs.folderRef(remote, fx.path("Show (2020)"), null, hinted = true).encode(), card.id)
            val (_, again) = indexed(remote)
            assertEquals(card.id, cardsOf(again.filter { it.path.startsWith("cl-a1/") }).single().id, "the id survives a re-index")
            scenario("A1", "Show (2020) with Season 1 and 2 on real rclone: one series card, 5 episodes, 2 seasons, id stable across re-index")
        }
    }

    @Test
    fun a2_episodeNamesInsideSeasonFoldersAreNumberedByTheHintRule() {
        MutFixture(
            "cl-a2",
            listOf("Show B/Season 1/Episode 01.mkv", "Show B/Season 1/Episode 02.mkv", "Show B/Season 2/Episode 01.mkv"),
        ).use {
            val (_, hits) = indexed(remote)
            val card = cardsOf(hits.filter { it.path.startsWith("cl-a2/") }).single()
            assertEquals(CloudCardKind.Series, card.kind)
            assertEquals(listOf(1 to 1, 1 to 2, 2 to 1), card.episodes.map { it.season to it.episode })
            scenario("A2", "Episode NN.mkv inside Season N: one series card numbered 1x1, 1x2, 2x1 by RcloneHints.adjust")
        }
    }

    @Test
    fun a3_looseFilmsAreMovieCardsAndADocsOnlyFolderIsAFolderCard() {
        MutFixture(
            "cl-a3",
            listOf("Films/Alpha (2001).mkv", "Films/Beta (2002).mkv", "Films/Gamma (2003).mkv", "Docs/readme.txt", "Docs/manual.pdf"),
        ).use { fx ->
            val (_, hits) = indexed(remote)
            val cards = cardsOf(hits.filter { it.path.startsWith("cl-a3/") }, listOf(remote to fx.path("Docs")))
            assertEquals(3, cards.count { it.kind == CloudCardKind.Movie })
            val docs = cards.single { it.kind == CloudCardKind.Folder }
            assertEquals(RcloneCloudIds.folderId(remote, fx.path("Docs")), docs.id)
            scenario("A3", "3 loose films give 3 movie cards; a folder with only docs gives one plain folder card")
        }
    }

    @Test
    fun a4_anUnmatchedTitleNeedsNoNetworkAndSavesUnderItsCloudId() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        RcloneArtOnline.testHooks = ArtOnlineTestHooks(
            get = { calls.incrementAndGet(); error("no network") },
            post = { _, _ -> calls.incrementAndGet(); error("no network") },
            tmdbKey = "k",
            imdbFor = { calls.incrementAndGet(); null },
        )
        try {
            MutFixture("cl-a4", listOf("Zzyzx Qwerty Plonk (2011).mkv")).use {
                val (_, hits) = indexed(remote)
                val card = cardsOf(hits.filter { it.path.startsWith("cl-a4/") }).single()
                assertEquals(2011, card.year)
                assertTrue(card.title.startsWith("Zzyzx"))
                assertEquals(RcloneItemRef(remote, card.path).encode(), card.id)
                RcloneTracking.forget()
                val page = MetaDetails(id = card.id, type = "movie", name = card.title)
                assertSame(page, RcloneTracking.saveTarget(page), "an unmatched file is saved as itself")
                assertEquals(0, calls.get(), "building cards makes no online request")
                scenario("A4", "unmatched title: parsed title and year, cloud id, saveTarget unchanged, 0 online requests")
            }
        } finally {
            RcloneArtOnline.testHooks = null
        }
    }

    @Test
    fun a5_aSeriesMarkIsOneItemPerEpisodeAndEveryOneReadsAsWatched() {
        MutFixture(
            "cl-a5",
            listOf("Show C/Season 1/Show.S01E01.mkv", "Show C/Season 1/Show.S01E02.mkv", "Show C/Season 2/Show.S02E01.mkv"),
        ).use {
            val (_, hits) = indexed(remote)
            val card = cardsOf(hits.filter { it.path.startsWith("cl-a5/") }).single()
            val items = RcloneCloudActions.watchedItems(card)
            assertEquals(3, items.size)
            val keys = items.flatMap { watchedItemKeys(it.type, it.id, it.season, it.episode) }.toSet()
            assertTrue(RcloneCloudActions.isWatched(card, emptyList(), keys))
            assertFalse(RcloneCloudActions.isWatched(card, emptyList(), emptySet()), "unmarking clears the badge")
            // Marks written by playing a file reach the same answer: both file id forms are read.
            val byFile = card.episodes.flatMap { watchedItemKeys("movie", RcloneItemRef(it.remote, it.path).encode()) }.toSet()
            assertTrue(card.episodes.all { RcloneWatch.resolve(it.remote, it.path, emptyList(), byFile).watched })
            // The cap: 1200 episodes give 1000 items and the truncated flag.
            val big = (1..600).flatMap { n ->
                listOf(
                    RcloneLiveLogic.hitFor(remote, "Big/Season 1/Big.S01E${n.toString().padStart(3, '0')}.mkv", 1),
                    RcloneLiveLogic.hitFor(remote, "Big/Season 2/Big.S02E${n.toString().padStart(3, '0')}.mkv", 1),
                )
            }
            val bigCard = cardsOf(big).single()
            assertTrue(bigCard.episodesTruncated)
            assertEquals(1000, RcloneCloudActions.watchedItems(bigCard).size)
            scenario("A5", "series card: 3 watched items for 3 episodes, badge on/off, file-id marks resolve, cap 1000 reports truncated")
        }
    }

    @Test
    fun a6_aSelectionOfTwoFilesIsPlannedAndNothingElse() {
        MutFixture(
            "cl-a6",
            (1..5).map { "Show D/Season 1/Show.S01E0$it.mkv" },
        ).use { fx ->
            val (_, hits) = indexed(remote)
            val five = hits.filter { it.path.startsWith("cl-a6/") }.sortedBy { it.path }
            assertEquals(5, five.size)
            val picked = listOf(five[1], five[3])
            val plan = RcloneSelectedDownloadLogic.select(picked, emptySet())
            assertEquals(2, plan.count)
            assertEquals(picked.sumOf { it.size }, plan.totalBytes)
            val blocked = RcloneSelectedDownloadLogic.select(picked, setOf(RclonePaths.videoId(remote, picked[0].path)))
            assertEquals(listOf(picked[1].path), blocked.files.map { it.path })
            assertEquals(1, blocked.skipped)
            // A remote with no index: the rows come from one live recursive list, the plan is the same.
            val live = runBlocking { SimApp.listForDownload(remote, fx.path(""), includeSubfolders = true) }
                .filter { it.path in picked.map { p -> p.path } }
            val livePlan = RcloneSelectedDownloadLogic.select(live, emptySet())
            assertEquals(plan.files.map { it.path }, livePlan.files.map { it.path })
            scenario("A6", "select 2 of 5: count 2, size of those 2, one already queued is skipped, same plan from a live listing")
        }
    }

    @Test
    fun a7_unicodeAndDeepNamesKeepTheirIdsAndAnAliasDoesNotDuplicateCards() {
        for (name in listOf("sim-unicode", "sim-deep")) {
            val (_, hits) = indexed(name)
            assertTrue(hits.isNotEmpty(), "$name has videos")
            for (hit in hits) {
                val ref = assertNotNull(RcloneItemRef.parse(RcloneItemRef(name, hit.path).encode()), hit.path)
                assertEquals(name to hit.path, ref.remote to ref.path)
            }
            val cards = RcloneCloudLibrary.build(hits, emptyList(), listOf(name), none)
            assertTrue(cards.isNotEmpty())
            for (card in cards) {
                val back = RcloneItemRef.parse(card.id)
                assertNotNull(back, card.id)
            }
        }
        val plain = indexed("sim-plain").second
        val alias = indexed("sim-alias").second
        val both = RcloneCloudLibrary.build(plain + alias, emptyList(), listOf("sim-plain", "sim-alias"), none)
        val onlyPlain = RcloneCloudLibrary.build(plain, emptyList(), listOf("sim-plain"), none)
        assertTrue(both.none { it.remote == "sim-alias" }, "the alias copy of a plain file makes no second card")
        assertEquals(onlyPlain.map { it.id }.toSet(), both.map { it.id }.toSet())
        scenario("A7", "unicode and 10-level names encode and decode; plain plus alias gives the same cards as plain alone")
    }
}
