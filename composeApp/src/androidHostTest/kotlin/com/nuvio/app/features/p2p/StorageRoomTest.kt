package com.nuvio.app.features.p2p

import com.nuvio.app.features.downloads.DownloadStorageFullException
import com.nuvio.app.features.downloads.shouldRetryAndroidDownload
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StorageRoomTest {
    private val gb = 1024L * 1024L * 1024L

    @Test
    fun roomNeedsTheMarginOnTop() {
        assertTrue(hasRoomFor(freeBytes = 3 * gb, needBytes = 2 * gb))
        assertFalse(hasRoomFor(freeBytes = 2 * gb, needBytes = 2 * gb))
        assertFalse(hasRoomFor(freeBytes = 0L, needBytes = 1L))
    }

    @Test
    fun sizesAboveTwoGigabytesDoNotOverflow() {
        assertTrue(hasRoomFor(freeBytes = 40 * gb, needBytes = 15 * gb))
        assertFalse(hasRoomFor(freeBytes = 15 * gb, needBytes = 15 * gb))
    }

    @Test
    fun aRoomyPhoneKeepsTheRequestedCache() {
        assertEquals(P2pCacheSize.GB_10, affordableCacheSize(P2pCacheSize.GB_10, 30 * gb))
    }

    @Test
    fun aTightPhoneGetsTheLargestCacheThatFits() {
        assertEquals(P2pCacheSize.GB_5, affordableCacheSize(P2pCacheSize.GB_10, 6 * gb))
        assertEquals(P2pCacheSize.GB_2, affordableCacheSize(P2pCacheSize.GB_10, 3 * gb))
        assertEquals(P2pCacheSize.GB_2, affordableCacheSize(P2pCacheSize.GB_5, 3 * gb))
    }

    @Test
    fun aCacheIsNeverRaisedAboveTheRequest() {
        assertEquals(P2pCacheSize.GB_2, affordableCacheSize(P2pCacheSize.GB_2, 100 * gb))
    }

    @Test
    fun noRoomEvenForTheSmallestCacheMeansNull() {
        assertNull(affordableCacheSize(P2pCacheSize.GB_5, 2 * gb))
    }

    @Test
    fun memoryOnlyAndNoCacheNeedNoDisk() {
        assertEquals(P2pCacheSize.MEMORY_ONLY, affordableCacheSize(P2pCacheSize.MEMORY_ONLY, 0L))
        assertEquals(P2pCacheSize.NONE, affordableCacheSize(P2pCacheSize.NONE, 0L))
    }

    @Test
    fun aTorrentDownloadAlsoNeedsTheEnginesCache() {
        assertEquals(17 * gb, downloadDiskNeedBytes(remainingBytes = 15 * gb, torrent = true))
        assertEquals(15 * gb, downloadDiskNeedBytes(remainingBytes = 15 * gb, torrent = false))
        assertEquals(3 * gb / 2 + 3 * gb / 2, downloadDiskNeedBytes(remainingBytes = 3 * gb / 2, torrent = true))
        assertEquals(0L, downloadDiskNeedBytes(remainingBytes = -5L, torrent = true))
    }

    @Test
    fun aFullDiskIsNotRetried() {
        assertFalse(shouldRetryAndroidDownload(DownloadStorageFullException(15 * gb, gb), 0))
        assertFalse(shouldRetryAndroidDownload(IOException("write failed: ENOSPC (No space left on device)"), 0))
        assertTrue(shouldRetryAndroidDownload(IOException("connection reset"), 0))
    }

    @Test
    fun theDownloadMessageSaysHowMuchIsNeeded() {
        val message = DownloadStorageFullException(15 * gb, gb / 2).message.orEmpty()
        assertTrue("15.0 GB" in message, message)
        assertTrue("0.5 GB is free" in message, message)
    }

    @Test
    fun theSharedMessageMatchesTheAndroidWording() {
        val shared = downloadStorageFullMessage(15 * gb, gb / 2)
        assertEquals(DownloadStorageFullException(15 * gb, gb / 2).message, shared)
    }
}
