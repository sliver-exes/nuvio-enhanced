package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The art side writes a matched id ("tmdb:movie:603|imdb:tt0133093"); the stream side asks with the id the title page
 * carries ("tt0133093", "tmdb:603", "kitsu:1"). The index keeps one row per title-page id, so both meet on an equality.
 */
class RcloneMatchLookupTest {
    private fun candidate(id: String, media: ArtMedia) = ArtCandidate("tmdb", id, media, "x", emptyList(), 1999, "x")

    private fun hit(path: String) = IndexHit("gd", path, path.substringAfterLast('/'), 1L, "The Matrix", 1999, null, null, "1080p")

    /** The contract of RcloneIndexDb.setMatch/candidates, in memory: rows keyed by title-page id. */
    private val rows = HashMap<String, MutableSet<IndexHit>>()

    private fun store(file: IndexHit, matchId: String) =
        RcloneMatchId.titlePageIds(matchId).forEach { rows.getOrPut(it) { LinkedHashSet() } += file }

    private fun find(id: String): List<IndexHit> = rows[id]?.toList().orEmpty()

    @Test
    fun aMatchedFileIsFoundByEveryIdAPageUses() {
        val file = hit("Movies/The Matrix (1999)/matrix.mkv")
        store(file, RcloneMatchId.encode(candidate("603", ArtMedia.Movie), "tt0133093"))
        assertEquals(listOf(file), find("tt0133093"))
        assertEquals(listOf(file), find("tmdb:603"))
        assertTrue(find("tmdb:movie:603").isEmpty())
        assertTrue(find("kitsu:1").isEmpty())

        val query = RcloneStreamQuery("The Matrix", 1999, null, null, "tt0133093")
        val ranked = RcloneStreamMatcher.rankWithIds(query, find(query.metaId!!), emptyList())
        assertEquals(1, ranked.size)
        assertTrue(ranked[0].byId)
    }

    @Test
    fun aMatchWithoutImdbStillAnswersToItsTmdbId() {
        assertEquals(listOf("tmdb:1396"), RcloneMatchId.titlePageIds(RcloneMatchId.encode(candidate("1396", ArtMedia.Tv), null)))
        assertEquals(listOf("tt0133093"), RcloneMatchId.titlePageIds("imdb:tt0133093"))
        assertTrue(RcloneMatchId.titlePageIds("imdb:nope").isEmpty())
    }
}
