package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class StreamsLiveDownloadGroupTest {
    private fun row(url: String, description: String? = null) =
        StreamItem(name = "n", description = description, url = url, addonName = "Downloaded", addonId = DOWNLOADED_ADDON_ID)

    private fun downloaded(vararg rows: StreamItem) =
        AddonStreamGroup(addonName = DOWNLOADED_ADDON_ID, addonId = DOWNLOADED_ADDON_ID, streams = rows.toList())

    private val addon = AddonStreamGroup("A", "a", listOf(StreamItem(name = "x", url = "https://a/x", addonName = "A", addonId = "a")))

    private fun page(vararg groups: AddonStreamGroup, token: String = "t") =
        StreamsUiState(requestToken = token, groups = groups.toList(), activeAddonIds = groups.map { it.addonId }.toSet())

    @Test
    fun progressUpdatesTheRowInPlace() {
        val before = page(downloaded(row("nuvio-download://1", "Downloading 10%")), addon)
        val after = before.withDownloadedGroup("t", downloaded(row("nuvio-download://1", "Downloading 11%")))
        assertEquals("Downloading 11%", after.groups.first().streams.single().description)
        assertEquals(listOf(DOWNLOADED_ADDON_ID, "a"), after.groups.map { it.addonId })
    }

    @Test
    fun finishedFileReplacesTheRunningRow() {
        val before = page(downloaded(row("nuvio-download://1")), addon)
        val after = before.withDownloadedGroup("t", downloaded(row("file:///dl/1.mkv")))
        assertEquals("file:///dl/1.mkv", after.groups.first().streams.single().url)
    }

    @Test
    fun deletedDownloadRemovesTheGroupAndItsChip() {
        val before = page(downloaded(row("file:///dl/1.mkv")), addon).copy(selectedFilter = DOWNLOADED_ADDON_ID)
        val after = before.withDownloadedGroup("t", null)
        assertEquals(listOf("a"), after.groups.map { it.addonId })
        assertEquals(setOf("a"), after.activeAddonIds)
        assertNull(after.selectedFilter)
    }

    @Test
    fun deletingTheOnlySourceShowsTheEmptyState() {
        val after = page(downloaded(row("file:///dl/1.mkv"))).withDownloadedGroup("t", null)
        assertEquals(StreamsEmptyStateReason.NoStreamsFound, after.emptyStateReason)
    }

    @Test
    fun aNewDownloadAppearsFirstAndClearsTheEmptyState() {
        val empty = StreamsUiState(requestToken = "t", emptyStateReason = StreamsEmptyStateReason.NoStreamsFound)
        val after = empty.withDownloadedGroup("t", downloaded(row("nuvio-download://2")))
        assertNull(after.emptyStateReason)
        assertEquals(1, after.groups.size)
    }

    @Test
    fun otherPagesAndUnchangedGroupsAreLeftAlone() {
        val state = page(downloaded(row("a")), addon)
        assertSame(state, state.withDownloadedGroup("other", null))
        assertSame(state, state.withDownloadedGroup("t", downloaded(row("a"))))
    }
}
