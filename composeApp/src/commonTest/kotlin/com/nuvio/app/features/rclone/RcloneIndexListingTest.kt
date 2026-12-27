package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RcloneIndexListingTest {
    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    @Test
    fun levelRequestListsOneLevelWithModTimes() {
        val request = obj(RcloneIndexListing.levelRequest("dropbox", "Movies"))
        assertEquals("dropbox:", request.getValue("fs").jsonPrimitive.content)
        assertEquals("Movies", request.getValue("remote").jsonPrimitive.content)
        val opt = request.getValue("opt").jsonObject
        assertFalse(opt.getValue("recurse").jsonPrimitive.boolean)
        assertFalse("noModTime" in opt)
    }

    @Test
    fun sliceRequestIsRecursiveWithAPerCallDepthLimit() {
        val request = obj(RcloneIndexListing.sliceRequest("dropbox", "Movies", 2))
        val opt = request.getValue("opt").jsonObject
        assertTrue(opt.getValue("recurse").jsonPrimitive.boolean)
        assertFalse("filesOnly" in opt)
        assertEquals(setOf("MaxDepth", "ConnectTimeout", "Timeout", "LowLevelRetries"), request.getValue("_config").jsonObject.keys)
        assertEquals(2, request.getValue("_config").jsonObject.getValue("MaxDepth").jsonPrimitive.int)
    }

    @Test
    fun bothRequestsCarryTheSameBackendLimitsAsALiveListing() {
        val live = obj(RcloneListing.request("dropbox", "A")).getValue("_config").jsonObject
        for (request in listOf(RcloneIndexListing.levelRequest("dropbox", "A"), RcloneIndexListing.sliceRequest("dropbox", "A", 2))) {
            val config = obj(request).getValue("_config").jsonObject
            for (key in listOf("ConnectTimeout", "Timeout", "LowLevelRetries")) assertEquals(live.getValue(key), config.getValue(key), key)
        }
    }

    @Test
    fun bothRequestsPassTheReadOnlyPolicy() {
        RcloneRpcPolicy.validate(RcloneRpcPolicy.LIST, obj(RcloneIndexListing.levelRequest("my drive", "A/B")))
        RcloneRpcPolicy.validate(RcloneRpcPolicy.LIST, obj(RcloneIndexListing.sliceRequest("my drive", "", RcloneIndexListing.SLICE_DEPTH)))
    }

    @Test
    fun aSliceKeepsOnlyTheFoldersAtItsCut() {
        val output = """{"list":[
            {"Path":"S1","Name":"S1","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"S1/Extras","Name":"Extras","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"S1/e1.mkv","Name":"e1.mkv","Size":5,"ModTime":"2024-01-01T00:00:00Z","IsDir":false},
            {"Path":"top.mkv","Name":"top.mkv","Size":5,"ModTime":"2024-01-01T00:00:00Z","IsDir":false}
        ]}"""
        val page = RcloneIndexListing.parse(output, "Show", depth = 2)
        // S1 is one level down: its content is already in the answer. S1/Extras is the cut: it is visited next.
        assertEquals(listOf("Show/S1/Extras"), page.folders)
        assertEquals(listOf("Show/S1/e1.mkv", "Show/top.mkv"), page.entries.map { it.path })
        assertEquals(4, page.rawCount)
    }

    @Test
    fun treeListingKeepsEveryFileWithFullPaths() {
        val output = """{"list":[
            {"Path":"2019/Film.2019.1080p.mkv","Name":"Film.2019.1080p.mkv","Size":4000000000,"ModTime":"2024-03-09T21:14:05.123456789Z","IsDir":false},
            {"Path":"2019/Film.2019.1080p.en.srt","Name":"Film.2019.1080p.en.srt","Size":50000,"ModTime":"2024-03-09T21:14:05Z","IsDir":false},
            {"Path":"2019/poster.jpg","Name":"poster.jpg","Size":10,"ModTime":"2024-03-09T21:14:05Z","IsDir":false},
            {"Path":"readme.txt","Name":"readme.txt","Size":1,"ModTime":"2024-03-09T21:14:05Z","IsDir":false}
        ]}"""
        val page = RcloneIndexListing.parse(output, "Movies")
        assertEquals(emptyList(), page.folders)
        assertEquals(
            listOf("Movies/2019/Film.2019.1080p.mkv", "Movies/2019/Film.2019.1080p.en.srt", "Movies/2019/poster.jpg", "Movies/readme.txt"),
            page.entries.map { it.path },
        )
        assertEquals(INDEX_KIND_OTHER, page.entries[3].kind)
        val video = page.entries[0]
        assertEquals(INDEX_KIND_VIDEO, video.kind)
        assertEquals("Film", video.title)
        assertEquals(2019, video.year)
        assertEquals("1080p", video.badges)
        assertEquals(4_000_000_000L, video.size)
        assertEquals(INDEX_KIND_SUBTITLE, page.entries[1].kind)
    }

    @Test
    fun levelListingReturnsFoldersAsFullPaths() {
        val output = """{"list":[
            {"Path":"Show A","Name":"Show A","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"Show A","Name":"Show A","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"a.mkv","Name":"a.mkv","Size":5,"ModTime":"2024-01-01T00:00:00Z","IsDir":false}
        ]}"""
        val root = RcloneIndexListing.parse(output, "")
        assertEquals(listOf("Show A"), root.folders)
        assertEquals(listOf("a.mkv"), root.entries.map { it.path })
        val nested = RcloneIndexListing.parse(output, "TV")
        assertEquals(listOf("TV/Show A"), nested.folders)
        assertEquals(listOf("TV/a.mkv"), nested.entries.map { it.path })
    }

    @Test
    fun modificationTimes() {
        assertEquals(0L, RcloneIndexListing.parseModTime("1970-01-01T00:00:00Z"))
        assertEquals(1_000L, RcloneIndexListing.parseModTime("1970-01-01T00:00:01Z"))
        assertEquals(1_709_928_845_123L, RcloneIndexListing.parseModTime("2024-03-08T20:14:05.123456789Z"))
        // 05:30 ahead of UTC is 05:30 earlier.
        assertEquals(
            RcloneIndexListing.parseModTime("2024-03-08T20:14:05Z") - 19_800_000L,
            RcloneIndexListing.parseModTime("2024-03-08T20:14:05+05:30"),
        )
        assertEquals(951_782_400_000L, RcloneIndexListing.parseModTime("2000-02-29T00:00:00Z"))
        assertEquals(0L, RcloneIndexListing.parseModTime(""))
        assertEquals(0L, RcloneIndexListing.parseModTime("yesterday at noon"))
    }

    @Test
    fun everyFileIsKeptAndOtherFilesAreOtherKind() {
        val output = """{"list":[
            {"Path":"a.mkv","Name":"a.mkv","Size":5,"ModTime":"2024-01-01T00:00:00Z","IsDir":false},
            {"Path":"a.en.srt","Name":"a.en.srt","Size":2,"ModTime":"2024-01-01T00:00:00Z","IsDir":false},
            {"Path":"poster.jpg","Name":"poster.jpg","Size":9,"ModTime":"2024-01-01T00:00:00Z","IsDir":false},
            {"Path":"readme","Name":"readme","Size":1,"ModTime":"2024-01-01T00:00:00Z","IsDir":false}
        ]}"""
        val page = RcloneIndexListing.parse(output, "Show")
        assertEquals(listOf(INDEX_KIND_VIDEO, INDEX_KIND_SUBTITLE, INDEX_KIND_OTHER, INDEX_KIND_OTHER), page.entries.map { it.kind })
        assertEquals(listOf("Show/a.mkv", "Show/a.en.srt", "Show/poster.jpg", "Show/readme"), page.entries.map { it.path })
        assertEquals(9L, page.entries[2].size)
    }

    @Test
    fun aSliceListsTheFoldersAboveItsCutAndCutsAtTheDepth() {
        val output = """{"list":[
            {"Path":"S1","Name":"S1","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"S1/Extras","Name":"Extras","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true}
        ]}"""
        val page = RcloneIndexListing.parse(output, "Show", depth = 2)
        assertEquals(listOf("Show/S1"), page.listed)
        assertEquals(listOf("Show/S1/Extras"), page.folders)
    }

    @Test
    fun aWholeSubtreeHasNoCutAndEveryFolderInItIsListed() {
        val output = """{"list":[
            {"Path":"A","Name":"A","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"A/B","Name":"B","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"A/B/C","Name":"C","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"A/B/C/x.mkv","Name":"x.mkv","Size":1,"ModTime":"2024-01-01T00:00:00Z","IsDir":false}
        ]}"""
        val page = RcloneIndexListing.parse(output, "Top", RcloneIndexListing.SUBTREE_DEPTH)
        assertEquals(listOf("Top/A", "Top/A/B", "Top/A/B/C"), page.listed)
        assertTrue(page.folders.isEmpty())
        assertEquals(listOf("Top/A/B/C/x.mkv"), page.entries.map { it.path })
    }

    @Test
    fun theSubtreeRequestIsRecursiveWithoutADepthLimitAndPassesThePolicy() {
        val request = obj(RcloneIndexListing.subtreeRequest("drive", "Movies"))
        assertTrue(request.getValue("opt").jsonObject.getValue("recurse").jsonPrimitive.boolean)
        assertFalse("MaxDepth" in request.getValue("_config").jsonObject)
        RcloneRpcPolicy.validate(RcloneRpcPolicy.LIST, request)
    }

    // Real answers of rclone v1.76.0 for fs "Nuvio:" (combine), remote "pb-drop": Path starts at the fs root.
    @Test
    fun pathsFromTheFsRootAreCutToTheListedFolder() {
        val level = """{"list":[
            {"Path":"pb-drop/Movies","Name":"Movies","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"pb-drop/a.mkv","Name":"a.mkv","Size":5,"ModTime":"2024-01-01T00:00:00Z","IsDir":false}
        ]}"""
        val page = RcloneIndexListing.parse(level, "pb-drop")
        assertEquals(listOf("pb-drop/Movies"), page.folders)
        assertEquals(listOf("pb-drop/a.mkv"), page.entries.map { it.path })
        val slice = """{"list":[
            {"Path":"pb-drop/Movies","Name":"Movies","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"pb-drop/Movies/G1","Name":"G1","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true},
            {"Path":"pb-drop/Movies/f.mkv","Name":"f.mkv","Size":5,"ModTime":"2024-01-01T00:00:00Z","IsDir":false}
        ]}"""
        val cut = RcloneIndexListing.parse(slice, "pb-drop", depth = 2)
        assertEquals(listOf("pb-drop/Movies/G1"), cut.folders)
        assertEquals(listOf("pb-drop/Movies"), cut.listed)
        assertEquals(listOf("pb-drop/Movies/f.mkv"), cut.entries.map { it.path })
        // A child named like its parent is not mistaken for the prefix.
        val same = """{"list":[{"Path":"pb-drop/pb-drop","Name":"pb-drop","Size":-1,"ModTime":"2024-01-01T00:00:00Z","IsDir":true}]}"""
        assertEquals(listOf("pb-drop/pb-drop"), RcloneIndexListing.parse(same, "pb-drop").folders)
    }
}
