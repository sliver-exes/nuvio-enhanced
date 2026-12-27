package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.library.CloudItemCache
import com.nuvio.app.features.library.CloudRowIndex
import com.nuvio.app.features.library.LibrarySortOption
import com.nuvio.app.features.library.LibraryWatchedFilter
import com.nuvio.app.features.library.buildCloudProjection
import com.nuvio.app.features.library.buildCloudSectionsOf
import com.nuvio.app.features.library.cloudCardLine
import com.nuvio.app.features.library.cloudRelevantMeta
import com.nuvio.app.features.library.cloudRowKey
import com.nuvio.app.features.library.cloudVisibleCardIds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.TimeSource

private fun fileHit(path: String, size: Long = 2_100_000_000L): IndexHit =
    RcloneLiveLogic.hitFor("Nuvio", path, size)

class RcloneR2FixTest {
    @Test
    fun anArchiveIsACardThatOpensLikeAVideoAndShowsAnArchiveGlyph() {
        val zip = fileHit("Pack/Movie.Pack.2020.zip")
        val rar = fileHit("Pack/Show.S01E01.part1.rar")
        val view = CloudFolderView(folders = emptyList(), videos = listOf(zip, rar))
        val built = DiscoverGridCards.build("Nuvio", "Pack", view, emptyMap())
        // A folder holding only archives is not blank: one card per archive, each a file (tap = onVideo path).
        assertEquals(2, built.cards.size)
        assertEquals(setOf(zip, rar), built.files.values.toSet())
        for (card in built.cards) {
            assertEquals(CloudCardKind.Movie, card.kind, "an archive is never turned into a series card")
            val ref = assertNotNull(RcloneItemRef.parse(card.id))
            assertTrue(RcloneArchiveRows.isArchive(RclonePaths.name(ref.path)), "the glyph is chosen from this name")
        }
        // The long-press menu of a file card has its select key (Folder view) and the file for Download.
        assertEquals(CloudSelect.fileKey(zip), built.selectKey(built.cards[0]))
    }

    @Test
    fun anEmptyFolderBuildsNoCardsSoTheViewShowsItsEmptyCard() {
        val built = DiscoverGridCards.build("Nuvio", "Empty", CloudFolderView(emptyList(), emptyList()), emptyMap())
        assertTrue(built.cards.isEmpty())
        val projection = buildCloudProjection(
            buildCloudSectionsOf(built.cards) { it.toLibraryItemForTest() },
            null, LibrarySortOption.DEFAULT, null, null, LibraryWatchedFilter.ALL, { false },
        )
        assertTrue(projection.entries.isEmpty(), "cloudPosterGrid adds the empty-state card for exactly this")
    }

    @Test
    fun aFileCardKeepsTheRowInfoYearElseQualityAndSize() {
        val h = IndexHit("Nuvio", "M/Film.1080p.mkv", "Film.1080p.mkv", 2_100_000_000L, "Film", null, null, null, "1080p")
        val info = assertNotNull(hitSubtitle(h))
        assertEquals("1080p · 2.1 GB", info)
        assertEquals("1080p · 2.1 GB", cloudCardLine(null, null, "1 video", fileInfo = info))
        assertEquals("2019", cloudCardLine("2019", null, "1 video", fileInfo = info))
        assertEquals("1 video", cloudCardLine(null, null, "1 video", fileInfo = null))
    }

    private fun manyFiles(n: Int): List<IndexHit> =
        List(n) { fileHit("Big/Film Number $it (${1950 + it % 70}).1080p.mkv", 1_000_000L + it) }

    @Test
    fun aFolderOf5000ItemsBuildsAndScrollsWithinABudget() {
        val clock = TimeSource.Monotonic
        val start = clock.markNow()
        val view = CloudFolderView(folders = emptyList(), videos = manyFiles(5000))
        val built = DiscoverGridCards.build("Nuvio", "Big", view, emptyMap())
        assertEquals(5000, built.cards.size)
        val cache = CloudItemCache()
        val meta = emptyMap<String, StoredOfflineMeta>()
        val projection = buildCloudProjection(
            buildCloudSectionsOf(built.cards) { cache.item(it, meta[it.id]) },
            null, LibrarySortOption.DEFAULT, null, null, LibraryWatchedFilter.ALL, { false },
        )
        assertEquals(5000, projection.entries.size)
        val buildMs = start.elapsedNow().inWholeMilliseconds
        assertTrue(buildMs < 4000, "building 5,000 cards took $buildMs ms (budget 4000)")

        // 600 scroll frames over the whole list: a few lookups each, never a re-chunk of 5,000 entries.
        val entries = projection.entries.map { it.item.type to it.item.id }
        val columns = 3
        val index = CloudRowIndex(entries, columns)
        val rows = entries.chunked(columns)
        val scrollStart = clock.markNow()
        var seen = 0
        for (frame in 0 until 600) {
            val first = 1 + (frame * 2) % (rows.size - 10)
            val keys = (first until first + 6).map { rows[it].first().let { (t, id) -> cloudRowKey(t, id) } }
            seen += index.visibleCardIds(keys).size
        }
        val scrollMs = scrollStart.elapsedNow().inWholeMilliseconds
        assertTrue(scrollMs < 500, "600 scroll frames took $scrollMs ms (budget 500)")
        assertEquals(600 * 8 * columns, seen, "6 visible rows plus one row of lookahead each side")
    }

    @Test
    fun theRowIndexAnswersLikeTheOldFunction() {
        val entries = (0 until 23).map { "movie" to "id$it" }
        for (columns in 1..4) {
            val rows = entries.chunked(columns)
            for (first in rows.indices) for (len in 1..3) {
                val keys = (first until minOf(rows.size, first + len)).map { cloudRowKey("movie", rows[it].first().second) }
                assertEquals(
                    CloudRowIndex(entries, columns).visibleCardIds(keys),
                    cloudVisibleCardIds(entries, columns, keys),
                )
            }
        }
        assertEquals(emptyList(), CloudRowIndex(entries, 3).visibleCardIds(listOf("other", null)))
        assertEquals(emptyList(), CloudRowIndex(emptyList(), 3).visibleCardIds(listOf("x")))
    }

    @Test
    fun aPosterArrivingRebuildsOnlyItsCardAndOtherFoldersMetadataChangesNothing() {
        val view = CloudFolderView(folders = emptyList(), videos = manyFiles(5000))
        val built = DiscoverGridCards.build("Nuvio", "Big", view, emptyMap())
        val cache = CloudItemCache()
        fun run(meta: Map<String, StoredOfflineMeta>) = buildCloudSectionsOf(built.cards) { cache.item(it, meta[it.id]) }
        run(emptyMap())
        assertEquals(5000, cache.built)

        val target = built.cards[17]
        val arrived = mapOf(target.id to StoredOfflineMeta(showId = target.id, title = "Film 17", type = "movie", poster = "p17"))
        val sections = run(arrived)
        assertEquals(5001, cache.built, "only the card whose metadata arrived was rebuilt")
        assertEquals("p17", sections.flatMap { it.items }.first { it.id == target.id }.poster)

        run(arrived)
        assertEquals(5001, cache.built, "nothing changed: nothing rebuilt")

        val foreign = arrived + ("rclone:elsewhere:x" to StoredOfflineMeta(showId = "x", title = "X"))
        assertEquals(cloudRelevantMeta(built.cards, arrived), cloudRelevantMeta(built.cards, foreign))
    }
}

private fun CloudCard.toLibraryItemForTest() = toLibraryItem(null)
