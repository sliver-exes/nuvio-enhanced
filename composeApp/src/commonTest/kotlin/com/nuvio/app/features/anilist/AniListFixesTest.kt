package com.nuvio.app.features.anilist

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AniListFixesTest {
    @Test
    fun `scoring an unlisted series creates a planning entry, a movie stays completed`() {
        assertEquals(AniListListStatus.PLANNING, scoreOnlyEntryStatus(AniListMedia(id = 1L, format = "TV", episodes = 12)))
        assertEquals(AniListListStatus.COMPLETED, scoreOnlyEntryStatus(AniListMedia(id = 2L, format = "MOVIE", episodes = 1)))
    }

    @Test
    fun `collection chunks accumulate and report whether another chunk follows`() {
        fun chunk(mediaId: Int, next: Boolean): JsonObject = Json.parseToJsonElement(
            """{"MediaListCollection":{"hasNextChunk":$next,"lists":[{"status":"CURRENT","isCustomList":false,
            "entries":[{"id":$mediaId,"mediaId":$mediaId,"status":"CURRENT","progress":1,"media":{"id":$mediaId}}]}]}}""",
        ).jsonObject

        val into = linkedMapOf<Long, AniListEntry>()
        assertTrue(parseCollectionChunk(chunk(1, true), into))
        assertFalse(parseCollectionChunk(chunk(2, false), into))
        assertEquals(setOf(1L, 2L), into.keys)
    }

    @Test
    fun `a failed simkl lookup leaves the season unresolved so the next pass retries`() = runTest {
        val resolver = AniListIdResolver(
            api = AniListApiClient(AniListAuthStore(NoPersistence)),
            now = { 1_000L },
            simklIds = { error("offline") },
        )
        val existing = AniListMapping(anilist = 5L, imdb = "tt1234567", resolvedAtEpochMs = 1_000L)
        val result = resolver.mapping(AniListMedia(id = 5L, format = "TV"), existing, wantSeason = true)
        assertNull(result)
    }

    private object NoPersistence : AniListAuthPersistence {
        override fun read(profileId: Int): String? = null
        override fun write(profileId: Int, value: String?) = Unit
        override fun clear() = Unit
    }
}
