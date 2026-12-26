package com.nuvio.app.features.rclone

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.DOWNLOADED_ADDON_ID
import com.nuvio.app.features.streams.RCLONE_ADDON_ID
import com.nuvio.app.features.streams.StreamAutoPlaySelector
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private class TestMemoryStore : RcloneTextStore {
    val files = HashMap<String, String>()
    override fun read(path: String): String? = files[path]
    override fun write(path: String, text: String) {
        files[path] = text
    }
}

private fun indexHit(name: String, folder: String = "Movies", remote: String = "gd"): IndexHit {
    val parsed = RcloneNameParser.parse(name)
    return IndexHit(
        remote = remote,
        path = if (folder.isEmpty()) name else "$folder/$name",
        name = name,
        size = 4_000_000_000L,
        title = parsed.title,
        year = parsed.year,
        season = parsed.season,
        episode = parsed.episode,
        badges = parsed.badges.joinToString(" "),
    )
}

class RcloneListTimeoutPolicyTest {
    private fun validate(json: String) =
        RcloneRpcPolicy.validate(RcloneRpcPolicy.LIST, Json.parseToJsonElement(json).jsonObject)

    @Test
    fun theListRequestCarriesTimeoutsAndPassesThePolicy() {
        val request = Json.parseToJsonElement(RcloneListing.request("sftp", "A")).jsonObject
        assertEquals(setOf("ConnectTimeout", "Timeout", "LowLevelRetries"), request.getValue("_config").jsonObject.keys)
        RcloneRpcPolicy.validate(RcloneRpcPolicy.LIST, request)
    }

    @Test
    fun timeoutsAreAcceptedAsDurationsAndRetriesAsASmallNumber() {
        validate("""{"fs":"a:","remote":"","_config":{"ConnectTimeout":"15s","Timeout":"30s","LowLevelRetries":1,"MaxDepth":2}}""")
    }

    @Test
    fun otherValuesAndKeysAreRejected() {
        for (config in listOf(
            """{"ConnectTimeout":15}""",
            """{"ConnectTimeout":"0s"}""",
            """{"Timeout":"15 minutes"}""",
            """{"Timeout":"9999s"}""",
            """{"LowLevelRetries":9}""",
            """{"LowLevelRetries":"1"}""",
            """{"Retries":3}""",
            """{}""",
        )) {
            assertFailsWith<RcloneRejectedException>(config) { validate("""{"fs":"a:","remote":"","_config":$config}""") }
        }
    }
}

class RcloneItemRefTest {
    @Test
    fun aCloudFileSurvivesAnIdWithAwkwardCharacters() {
        for (path in listOf("Movies/The Matrix (1999).mkv", "a:b/c%20d.mkv", "x#y?z&w/50%.mp4", "Ünï/日本語.mkv")) {
            val ref = RcloneItemRef("my drop", path)
            val id = ref.encode()
            assertTrue(RcloneItemRef.isRcloneId(id))
            assertTrue(' ' !in id && '#' !in id && '?' !in id)
            assertEquals(ref, RcloneItemRef.parse(id), path)
        }
    }

    @Test
    fun otherIdsAreNotCloudFiles() {
        assertNull(RcloneItemRef.parse("tt0133093"))
        assertNull(RcloneItemRef.parse("rclone:"))
        assertNull(RcloneItemRef.parse("rclone:remote:"))
        assertNull(RcloneItemRef.parse(null))
    }

    @Test
    fun theDisplayNameIsTitleWithYearOrEpisode() {
        assertEquals("Dune (2021)", cloudDisplayName(indexHit("Dune.2021.2160p.mkv")))
        assertEquals("Show Name S02E05", cloudDisplayName(indexHit("Show.Name.S02E05.1080p.mkv")))
        val untitled = IndexHit("gd", "a/b.mkv", "b.mkv", 0, null, null, null, null, "")
        assertEquals("b.mkv", cloudDisplayName(untitled))
    }
}

class RcloneDiscoverPathTest {
    @Test
    fun allActiveStartsWithTheRemoteListAndThenTheRemoteIsTheFirstSegment() {
        assertNull(RcloneDiscover.resolve(null, ""))
        assertEquals("gd" to "", RcloneDiscover.resolve(null, "gd"))
        assertEquals("gd" to "Movies/2021", RcloneDiscover.resolve(null, "gd/Movies/2021"))
    }

    @Test
    fun aSingleRemoteUsesThePathAsIs() {
        assertEquals("gd" to "", RcloneDiscover.resolve("gd", ""))
        assertEquals("gd" to "Movies", RcloneDiscover.resolve("gd", "Movies"))
    }

    @Test
    fun upGoesOneFolderAndStopsAtTheTop() {
        assertEquals("gd/Movies", RcloneDiscover.parentOf("gd/Movies/2021"))
        assertEquals("", RcloneDiscover.parentOf("gd"))
        assertEquals("", RcloneDiscover.parentOf(""))
    }

    @Test
    fun theCatalogKeyNamesTheRemote() {
        assertNull(RcloneDiscover.remoteOf("cloud:all"))
        assertNull(RcloneDiscover.remoteOf(null))
        assertEquals("my drop", RcloneDiscover.remoteOf("cloud:my drop"))
    }
}

class RcloneCappedStoreTest {
    private val base = TestMemoryStore()
    private var clock = 0L

    @Test
    fun theOldestFilesGoFirstWhenTheCapIsPassed() {
        val store = RcloneCappedStore(base, { clock++ }, capBytes = 25)
        store.write("a", "x".repeat(10))
        store.write("b", "y".repeat(10))
        store.read("a")
        store.write("c", "z".repeat(10))
        assertNotNull(store.read("a"))
        assertNull(store.read("b"))
        assertNotNull(store.read("c"))
        assertEquals(20, store.totalBytes())
    }

    @Test
    fun loweringTheCapEvictsAtOnceAndClearEmptiesEverything() {
        val store = RcloneCappedStore(base, { clock++ }, capBytes = 1000)
        repeat(5) { store.write("f$it", "x".repeat(10)) }
        assertEquals(50, store.totalBytes())
        store.setCap(20)
        assertEquals(20, store.totalBytes())
        store.clear()
        assertEquals(0, store.totalBytes())
        assertNull(store.read("f4"))
    }

    @Test
    fun theUsageSurvivesARestart() {
        val first = RcloneCappedStore(base, { clock++ }, capBytes = 1000)
        first.write("a", "x".repeat(30))
        first.save()
        val second = RcloneCappedStore(base, { clock++ }, capBytes = 1000)
        assertEquals(30, second.totalBytes())
    }

    @Test
    fun theDefaultCapIsAbout50Mb() {
        assertEquals(50, RcloneDiskCache.DEFAULT_CAP_MB)
    }
}

/** Search result, title page, index: the cloud file of the same title and year is the first group, under Downloaded. */
class RcloneTitlePageGroupTest {
    private fun group(id: String) = AddonStreamGroup(addonName = id, addonId = id, streams = emptyList())

    @Test
    fun aFileWithTheTitleAndYearOfTheOpenedPageIsMatched() {
        val query = RcloneStreamQuery(title = "Dune", year = 2021, season = null, episode = null, metaId = "tt1160419")
        val inIndex = listOf(indexHit("Dune.2021.2160p.WEB-DL.mkv"), indexHit("Dune.1984.1080p.mkv"), indexHit("Dune.Part.Two.2024.mkv"))
        val matches = RcloneStreamMatcher.rankWithIds(query, emptyList(), inIndex)
        assertEquals(listOf("Dune.2021.2160p.WEB-DL.mkv"), matches.map { it.hit.name })
    }

    @Test
    fun anEpisodeIsMatchedBySeasonAndEpisode() {
        val query = RcloneStreamQuery(title = "Show Name", year = null, season = 2, episode = 5, metaId = null)
        val inIndex = listOf(indexHit("Show.Name.S02E05.1080p.mkv"), indexHit("Show.Name.S02E06.1080p.mkv"), indexHit("Show.Name.S01E05.1080p.mkv"))
        assertEquals(listOf("Show.Name.S02E05.1080p.mkv"), RcloneStreamMatcher.rankWithIds(query, emptyList(), inIndex).map { it.hit.name })
    }

    @Test
    fun aMatchedIdComesBeforeATitleMatch() {
        val query = RcloneStreamQuery(title = "Dune", year = 2021, season = null, episode = null, metaId = "tt1160419")
        val byId = listOf(indexHit("odd-release-name.mkv", folder = "Looked up"))
        val byTitle = listOf(indexHit("Dune.2021.2160p.mkv"))
        val order = RcloneStreamMatcher.rankWithIds(query, byId, byTitle).map { it.hit.name }
        assertEquals(listOf("odd-release-name.mkv", "Dune.2021.2160p.mkv"), order)
    }

    @Test
    fun theCloudGroupIsListedFirstAfterDownloadedAndAboveTheAddons() {
        val groups = listOf(group("torrentio"), group(RCLONE_ADDON_ID), group("other.addon"), group(DOWNLOADED_ADDON_ID))
        val ordered = StreamAutoPlaySelector.orderAddonStreams(groups, installedOrder = listOf("torrentio", "other.addon"))
        assertEquals(listOf(DOWNLOADED_ADDON_ID, RCLONE_ADDON_ID, "torrentio", "other.addon"), ordered.map { it.addonId })
    }

    @Test
    fun withoutADownloadedCopyTheCloudGroupIsFirst() {
        val groups = listOf(group("torrentio"), group(RCLONE_ADDON_ID))
        val ordered = StreamAutoPlaySelector.orderAddonStreams(groups, installedOrder = listOf("torrentio"))
        assertEquals(RCLONE_ADDON_ID, ordered.first().addonId)
    }

    @Test
    fun theRowShowsTheFileNameWithWhereItIsAndWhatItIsUnderIt() {
        val file = indexHit("Dune.2021.2160p.WEB-DL.HDR.HEVC-GRP.mkv", folder = "Movies")
        assertEquals("gd:Movies/Dune.2021.2160p.WEB-DL.HDR.HEVC-GRP.mkv · 2160p WEB-DL HDR HEVC · 3.7 GB", RcloneStreamMatcher.detail(file))
    }
}
