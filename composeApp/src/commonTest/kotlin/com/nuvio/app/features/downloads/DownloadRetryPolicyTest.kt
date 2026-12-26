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
