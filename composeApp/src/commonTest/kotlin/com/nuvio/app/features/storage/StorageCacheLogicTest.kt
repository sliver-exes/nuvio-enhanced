package com.nuvio.app.features.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageCacheLogicTest {
    @Test
    fun metadataDefaultsToFiftyMbAndArtToTheSystemDefault() {
        val caps = StorageCaps()
        assertEquals(50, caps.capMb(CacheKind.Metadata))
        // No art limit until the user sets one: the app's image cache keeps the image loader's own size.
        assertNull(caps.capMb(CacheKind.Art))
        assertEquals(120, caps.withCap(CacheKind.Art, 120).capMb(CacheKind.Art))
        assertNull(caps.capMb(CacheKind.Index))
        assertNull(caps.capMb(CacheKind.Downloads))
    }

    @Test
    fun aCapStaysInRange() {
        assertEquals(StorageCaps.MIN_MB, StorageCaps().withCap(CacheKind.Art, 1).artMb)
        assertEquals(StorageCaps.MAX_MB, StorageCaps().withCap(CacheKind.Metadata, 9_999).metadataMb)
        assertEquals(StorageCaps(), StorageCaps().withCap(CacheKind.Downloads, 10))
        assertEquals(StorageCaps(metadataMb = 5, artMb = 500, listingsMb = 25), StorageCaps(metadataMb = 0, artMb = 9_000).sane())
    }

    @Test
    fun typedCapsAreChecked() {
        assertEquals(80, StorageCachePlan.parseCapMb(" 80 "))
        assertNull(StorageCachePlan.parseCapMb("4"))
        assertNull(StorageCachePlan.parseCapMb("501"))
        assertNull(StorageCachePlan.parseCapMb("abc"))
        assertNull(StorageCachePlan.parseCapMb(""))
    }

    @Test
    fun clearAllSkipsTheIndexAndDownloadsUnlessTicked() {
        assertEquals(
            listOf(CacheKind.Metadata, CacheKind.Art, CacheKind.Listings),
            StorageCachePlan.kindsToClear(includeIndex = false, includeDownloads = false),
        )
        assertTrue(CacheKind.Index in StorageCachePlan.kindsToClear(true, false))
        assertTrue(CacheKind.Downloads !in StorageCachePlan.kindsToClear(true, false))
        assertTrue(CacheKind.Downloads in StorageCachePlan.kindsToClear(false, true))
    }

    @Test
    fun theIndexIsSplitByFileCount() {
        assertEquals(750L, StorageCachePlan.indexShare(1_000, 3, 4))
        assertEquals(0L, StorageCachePlan.indexShare(1_000, 0, 4))
        assertEquals(0L, StorageCachePlan.indexShare(0, 3, 4))
        assertEquals(1_000L, StorageCachePlan.indexShare(1_000, 5, 4))
    }

    @Test
    fun fillIsAFractionOfTheCap() {
        assertNull(StorageCachePlan.fill(10, null))
        assertEquals(0.5f, StorageCachePlan.fill(25L * 1024 * 1024, 50))
        assertEquals(1f, StorageCachePlan.fill(900L * 1024 * 1024, 50))
    }
}
