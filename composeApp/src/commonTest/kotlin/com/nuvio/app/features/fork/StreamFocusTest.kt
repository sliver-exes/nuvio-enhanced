package com.nuvio.app.features.fork

import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadStatus
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.streamCardRenderKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamFocusTest {
    private fun stream(addon: String, url: String?, name: String = "S", infoHash: String? = null, fileIdx: Int? = null) =
        StreamItem(name = name, url = url, infoHash = infoHash, fileIdx = fileIdx, addonName = addon, addonId = addon)

    private fun group(addon: String, vararg streams: StreamItem, loading: Boolean = false) =
        AddonStreamGroup(addonName = addon, addonId = addon, streams = streams.toList(), isLoading = loading)

    private val a1 = stream("A", "https://a/1")
    private val a2 = stream("A", "https://a/2")
    private val b1 = stream("B", "https://b/1")
    private val b2 = stream("B", "https://b/2")
    private val groups = listOf(group("A", a1, a2), group("B", b1, b2))

    @Test
    fun keysUseUrlThenHashThenName() {
        assertEquals("url:https://a/1", ForkStreamKeys.of(a1))
        assertEquals("hash:ABCDEF0123456789ABCDEF0123456789ABCDEF01#3", ForkStreamKeys.of(stream("T", null, infoHash = "ABCDEF0123456789ABCDEF0123456789ABCDEF01", fileIdx = 3)))
        assertEquals("name:Release", ForkStreamKeys.of(stream("T", null, name = "Release")))
    }

    @Test
    fun backFromThePlayerKeepsTheSameAddonTabAndFindsTheStream() {
        // The screen was rebuilt: filter reset to All, the list reloaded. The request names tab B and stream b2.
        val request = StreamFocusRequest("v", ForkStreamKeys.of(b2), "B", tabFilter = "B")
        val plan = planFocus(request, groups, selectedFilter = null, anyLoading = false)
        assertTrue(plan.selectTab)
        assertEquals("B", plan.tab)
        assertEquals(b2, plan.target)
        assertTrue(plan.finished)
    }

    @Test
    fun noTabChangeWhenAlreadyOnIt() {
        val request = StreamFocusRequest("v", ForkStreamKeys.of(b2), "B", tabFilter = "B")
        assertFalse(planFocus(request, groups, selectedFilter = "B", anyLoading = false).selectTab)
    }

    @Test
    fun waitsWhileTheAddonOrStreamIsStillLoading() {
        val request = StreamFocusRequest("v", ForkStreamKeys.of(b2), "B", tabFilter = "B")
        val early = planFocus(request, listOf(group("A", a1)), selectedFilter = null, anyLoading = true)
        assertTrue(early.waiting)
        val tabOnly = planFocus(request, listOf(group("B", b1, loading = true)), selectedFilter = null, anyLoading = true)
        assertTrue(tabOnly.waiting)
        assertTrue(tabOnly.selectTab)
        assertNull(tabOnly.target)
    }

    @Test
    fun aStreamThatIsNoLongerListedFallsBackSilently() {
        val request = StreamFocusRequest("v", "url:https://gone", "B", tabFilter = "B")
        val plan = planFocus(request, groups, selectedFilter = null, anyLoading = false)
        assertNull(plan.target)
        assertTrue(plan.finished)
        assertFalse(plan.waiting)
        assertEquals("B", plan.tab)
    }

    @Test
    fun anAddonThatIsGoneFallsBackToAllTabs() {
        val request = StreamFocusRequest("v", ForkStreamKeys.of(b1), "Z", tabFilter = "Z")
        val plan = planFocus(request, groups, selectedFilter = "A", anyLoading = false)
        assertNull(plan.tab)
        assertTrue(plan.selectTab)
        // The stream is still found by its key in any addon.
        assertEquals(b1, plan.target)
    }

    @Test
    fun theRowOfTheStreamIsFoundFromTheListKeys() {
        val index = ForkKeyIndex()
        index.add("list_header")
        index.add("header_0:A")
        index.add(streamCardRenderKey("0:A", 0, 0, a1))
        index.add(streamCardRenderKey("0:A", 0, 1, a2))
        index.add("header_1:B")
        index.add(streamCardRenderKey("1:B", 0, 0, b1))
        index.add(streamCardRenderKey("1:B", 0, 1, b2))
        assertEquals(3, index.indexFor(ForkStreamKeys.renderTail(a2), "A"))
        assertEquals(6, index.indexFor(ForkStreamKeys.renderTail(b2), "B"))
        assertEquals(-1, index.indexFor("https://nowhere", "B"))
        index.reset()
        assertEquals(-1, index.indexFor(ForkStreamKeys.renderTail(a1), "A"))
    }

    @Test
    fun theSameUrlInTwoAddonsResolvesToTheRequestedAddon() {
        val shared = "https://same/1"
        val index = ForkKeyIndex()
        index.add(streamCardRenderKey("0:A", 0, 0, stream("A", shared)))
        index.add(streamCardRenderKey("1:B", 0, 0, stream("B", shared)))
        assertEquals(1, index.indexFor(shared, "B"))
        assertEquals(0, index.indexFor(shared, "A"))
    }

    private fun download(id: String, key: String?, status: DownloadStatus, videoId: String = "v") = DownloadItem(
        id = id, contentType = "movie", parentMetaId = "m", parentMetaType = "movie", videoId = videoId,
        title = "T", sourceStreamKey = key, streamTitle = "", providerName = "", providerAddonId = "A",
        sourceUrl = "https://x", fileName = "f.mp4", status = status, createdAtEpochMs = 0, updatedAtEpochMs = 0,
    )

    @Test
    fun downloadBadgesMarkRunningAndFinishedSourcesOfThisVideoOnly() {
        val badges = downloadBadges(
            listOf(
                download("1", "url:https://a/1", DownloadStatus.Downloading),
                download("2", "url:https://a/2", DownloadStatus.Completed),
                download("3", "url:https://a/3", DownloadStatus.Failed),
                download("4", "url:https://a/4", DownloadStatus.Downloading, videoId = "other"),
                download("5", null, DownloadStatus.Completed),
            ),
            "v",
        )
        assertEquals(mapOf("url:https://a/1" to false, "url:https://a/2" to true), badges)
    }

    @Test
    fun aFinishedCopyBeatsARunningOneOfTheSameStream() {
        val badges = downloadBadges(
            listOf(
                download("1", "k", DownloadStatus.Completed),
                download("2", "k", DownloadStatus.Downloading),
            ),
            "v",
        )
        assertEquals(true, badges["k"])
    }

    @Test
    fun theFocusRequestIsHeldUntilTheScreenIsGone() {
        ForkStreamFocus.clear()
        ForkStreamFocus.request(StreamFocusRequest("v", "k", "A", "A", armed = false))
        assertFalse(ForkStreamFocus.pending.value!!.armed)
        assertTrue(ForkStreamFocus.has("v"))
        ForkStreamFocus.arm()
        assertTrue(ForkStreamFocus.pending.value!!.armed)
        ForkStreamFocus.clear()
        assertNull(ForkStreamFocus.pending.value)
    }
}
