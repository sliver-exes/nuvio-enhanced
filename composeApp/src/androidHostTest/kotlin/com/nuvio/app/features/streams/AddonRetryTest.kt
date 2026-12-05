package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun emptyAndFailedAddonsKeepTheirTabWhenAsked() {
        val ok = group(streams = listOf(StreamItem(url = "https://x/v.mp4", addonName = "A", addonId = "a")))
        val empty = AddonStreamGroup("E", "e", emptyList())
        val failed = AddonStreamGroup("F", "f", emptyList(), error = "timeout")
        val downloaded = AddonStreamGroup("d", DOWNLOADED_ADDON_ID, emptyList())
        val all = listOf(ok, empty, failed, downloaded)
        assertEquals(listOf("a"), all.providerTabs(false).map { it.addonId })
        assertEquals(listOf("a", "e", "f"), all.providerTabs(true).map { it.addonId })
    }
}
