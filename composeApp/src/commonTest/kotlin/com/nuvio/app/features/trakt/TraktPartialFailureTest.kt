package com.nuvio.app.features.trakt

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TraktPartialFailureTest {
    private fun item(id: String) = LibraryItem(id = id, type = "movie", name = id, savedAtEpochMs = 1L)

    private fun entry(id: String) = WatchProgressEntry(
        contentType = "movie", parentMetaId = id, parentMetaType = "movie", videoId = id, title = id,
        lastPositionMs = 0L, durationMs = 1L, lastUpdatedEpochMs = 1L,
    )

    @Test
    fun `a failing list keeps its previous entries and reports the failure`() = runBlocking {
        val ok = fetchListKeepingPrevious(null) { listOf(item("a")) }
        assertEquals(listOf("a"), ok.items.map { it.id })
        assertNull(ok.failure)

        val failed = fetchListKeepingPrevious(listOf(item("old"))) { error("HTTP 404") }
        assertEquals(listOf("old"), failed.items.map { it.id })
        assertNotNull(failed.failure)
        assertTrue(fetchListKeepingPrevious(null) { error("x") }.items.isEmpty())
    }

    @Test
    fun `a cancelled list fetch is not swallowed`() {
        assertFailsWith<kotlinx.coroutines.CancellationException> {
            runBlocking { fetchListKeepingPrevious(null) { throw kotlinx.coroutines.CancellationException("c") } }
        }
    }

    @Test
    fun `history parts load independently`() {
        val boom = Result.failure<List<WatchProgressEntry>>(IllegalStateException("x"))
        val good = Result.success(listOf(entry("m")))

        val onlySeeds = mergeTraktHistoryParts(boom, good)
        assertEquals(listOf("m"), onlySeeds.entries?.map { it.videoId })
        assertTrue(onlySeeds.partFailed)

        val both = mergeTraktHistoryParts(good, good)
        assertEquals(2, both.entries?.size)
        assertTrue(!both.partFailed)

        assertNull(mergeTraktHistoryParts(boom, boom).entries)
    }
}
