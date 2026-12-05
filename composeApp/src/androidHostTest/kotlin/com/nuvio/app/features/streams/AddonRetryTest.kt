package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddonRetryTest {
    private fun group(streams: List<StreamItem> = emptyList(), loading: Boolean = false, error: String? = null) =
        AddonStreamGroup("A", "a", streams, isLoading = loading, error = error)

    @Test
    fun failedOrEmptyGroupsOfferRetry() {
        assertTrue(group(error = "timeout").needsRetry)
        assertTrue(group().needsRetry)
    }

    @Test
    fun loadingGroupsDoNotOfferRetry() {
        assertFalse(group(loading = true).needsRetry)
        assertFalse(group(loading = true, error = "x").needsRetry)
    }
}
