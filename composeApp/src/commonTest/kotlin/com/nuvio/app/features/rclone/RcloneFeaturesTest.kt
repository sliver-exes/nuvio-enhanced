package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

class RcloneFeaturesTest {
    private fun opt(request: String) = Json.parseToJsonElement(request).jsonObject.getValue("opt").jsonObject

    @Test
    fun fsinfoFeaturesAreRead() {
        val s3 = RcloneFeatures.parse("""{"Features":{"ListR":true,"SlowModTime":true,"Copy":true}}""")
        assertTrue(s3.listR)
        assertTrue(s3.slowModTime)
        val drive = RcloneFeatures.parse("""{"Features":{"ListR":false}}""")
        assertFalse(drive.listR)
        assertFalse(drive.slowModTime)
        assertFalse(RcloneFeatures.parse("{}").slowModTime)
    }

    @Test
    fun timesAreLeftOutOnlyWhereTheyCostACallOrAreUnknown() {
        assertTrue(RcloneFeatures.skipModTime(RemoteFeatures(listR = false, slowModTime = true)))
        assertFalse(RcloneFeatures.skipModTime(RemoteFeatures(listR = true, slowModTime = false)))
        assertTrue(RcloneFeatures.skipModTime(null))
    }

    @Test
    fun everyListRequestFollowsTheFlag() {
        for (skip in listOf(false, true)) {
            val requests = listOf(
                RcloneListing.request("r", "a", skip),
                RcloneIndexListing.levelRequest("r", "a", skip),
                RcloneIndexListing.sliceRequest("r", "a", 2, skip),
                RcloneIndexListing.subtreeRequest("r", "a", skip),
            )
            for (request in requests) {
                assertEquals(skip, "noModTime" in opt(request), request)
                RcloneRpcPolicy.validate(RcloneRpcPolicy.LIST, Json.parseToJsonElement(request).jsonObject)
            }
        }
    }

    @Test
    fun anUnreadTimeIsNotAChange() {
        val old = IndexEntry("a.mkv", "a.mkv", 5, 1_000L, INDEX_KIND_VIDEO)
        assertEquals(IndexChange.Unchanged, RcloneIndexDiff.classify(old, IndexEntry("a.mkv", "a.mkv", 5, 0L, INDEX_KIND_VIDEO)))
        assertEquals(IndexChange.Changed, RcloneIndexDiff.classify(old, IndexEntry("a.mkv", "a.mkv", 5, 2_000L, INDEX_KIND_VIDEO)))
        assertEquals(IndexChange.Changed, RcloneIndexDiff.classify(old, IndexEntry("a.mkv", "a.mkv", 6, 0L, INDEX_KIND_VIDEO)))
    }

    @Test
    fun theCacheAsksOncePerRemoteAndDoesNotKeepAFailure() = runTest {
        var calls = 0
        var fail = true
        val cache = RemoteFeatureCache { remote ->
            calls++
            if (remote == "bad" && fail) error("down") else """{"Features":{"SlowModTime":${remote == "s3"}}}"""
        }
        assertTrue(cache.of("s3")!!.slowModTime)
        assertTrue(cache.of("s3")!!.slowModTime)
        assertEquals(1, calls)
        assertNull(cache.of("bad"))
        fail = false
        assertFalse(cache.of("bad")!!.slowModTime)
        assertEquals(3, calls)
    }

    @Test
    fun clearingTheCacheMakesAReImportedRemoteBeReadAgain() = runTest {
        var slow = true
        val cache = RemoteFeatureCache { """{"Features":{"SlowModTime":$slow,"ListR":${!slow}}}""" }
        assertTrue(cache.of("gdrive")!!.slowModTime)
        slow = false
        // Still the old answer until the config is replaced.
        assertTrue(cache.of("gdrive")!!.slowModTime)
        cache.clear()
        val fresh = cache.of("gdrive")!!
        assertFalse(fresh.slowModTime)
        assertTrue(fresh.listR)
    }
}
