package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadRetryPolicyTest {
    @Test
    fun retriesOnlyWhenBytesWereWritten() {
        assertTrue(shouldRetryIosDownload(0, 100L, 250L))
        assertFalse(shouldRetryIosDownload(0, 100L, 100L))
        assertFalse(shouldRetryIosDownload(0, 0L, 0L))
    }

    @Test
    fun stopsAfterTheLimit() {
        assertTrue(shouldRetryIosDownload(IOS_MAX_AUTO_RETRIES - 1, 0L, 1L))
        assertFalse(shouldRetryIosDownload(IOS_MAX_AUTO_RETRIES, 0L, 1L))
    }

    @Test
    fun backoffGrowsAndIsCapped() {
        assertEquals(1_000L, iosRetryDelayMillis(1))
        assertEquals(2_000L, iosRetryDelayMillis(2))
        assertEquals(8_000L, iosRetryDelayMillis(4))
        assertEquals(8_000L, iosRetryDelayMillis(9))
    }
}

class DownloadNetworkRetryTest {
    @Test
    fun networkBackoffIsCappedAtTenSeconds() {
        assertEquals(1_000L, downloadNetworkRetryDelayMillis(1))
        assertEquals(2_000L, downloadNetworkRetryDelayMillis(2))
        assertEquals(8_000L, downloadNetworkRetryDelayMillis(4))
        assertEquals(10_000L, downloadNetworkRetryDelayMillis(5))
        assertEquals(10_000L, downloadNetworkRetryDelayMillis(500))
        assertEquals(1_000L, downloadNetworkRetryDelayMillis(0))
    }

    @Test
    fun onlyConnectionErrorCodesAreRetried() {
        listOf(-1001L, -1003L, -1004L, -1005L, -1006L, -1009L, -1020L).forEach { assertTrue(isRetryableNetworkErrorCode(it), "$it") }
        // Cancelled, bad URL, bad server response, TLS failure: retrying cannot cure these.
        listOf(-999L, -1002L, -1011L, -1200L, 0L).forEach { assertFalse(isRetryableNetworkErrorCode(it), "$it") }
    }

    @Test
    fun waitingSetTracksIds() {
        DownloadNetworkWait.set("a", true)
        DownloadNetworkWait.set("b", true)
        DownloadNetworkWait.set("a", false)
        assertEquals(setOf("b"), DownloadNetworkWait.waiting.value)
        DownloadNetworkWait.set("b", false)
        assertTrue(DownloadNetworkWait.waiting.value.isEmpty())
    }

    @Test
    fun loopbackUrlsAreNeverBoundToANetwork() {
        assertTrue(isLoopbackDownloadUrl("http://127.0.0.1:8080/a.mkv"))
        assertTrue(isLoopbackDownloadUrl("http://localhost:9/a"))
        assertTrue(isLoopbackDownloadUrl("HTTP://LocalHost/a"))
        assertTrue(isLoopbackDownloadUrl("http://[::1]:5572/x?y=1"))
        assertTrue(isLoopbackDownloadUrl("http://user:pw@127.0.0.1:1/a"))
        assertFalse(isLoopbackDownloadUrl("https://example.com/127.0.0.1"))
        assertFalse(isLoopbackDownloadUrl("http://192.168.1.2:8080/a"))
        assertFalse(isLoopbackDownloadUrl("https://localhost.example.com/a"))
    }
}
