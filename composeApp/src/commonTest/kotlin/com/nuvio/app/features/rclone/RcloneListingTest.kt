package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class RcloneListingTest {
    private fun entry(name: String, dir: Boolean = false, size: Long = 10) =
        """{"Path":"$name","Name":"$name","Size":${if (dir) -1 else size},"IsDir":$dir}"""

    private fun list(vararg entries: String) = """{"list":[${entries.joinToString(",")}]}"""

    @Test
    fun foldersComeFirstThenVideosAndNothingElseIsListed() {
        val folder = RcloneListing.parse(
            list(
                entry("notes.txt"), entry("Movie.mkv", size = 1_500_000_000), entry("Season 2", dir = true),
                entry("poster.jpg"), entry("Clip.MP4"), entry("Extras", dir = true), entry("Movie.en.srt"),
            ),
        )
        assertEquals(listOf("Extras", "Season 2"), folder.folders)
        assertEquals(listOf("Clip.MP4", "Movie.mkv"), folder.videos.map { it.name })
        assertEquals(1_500_000_000L, folder.videos.single { it.name == "Movie.mkv" }.size)
        assertEquals(listOf("Movie.en.srt"), folder.subtitles)
        assertEquals(4, folder.rowCount)
    }

    @Test
    fun everyPlayableExtensionIsRecognisedAndOthersAreNot() {
        val names = listOf("a.mkv", "a.mp4", "a.m4v", "a.avi", "a.mov", "a.webm", "a.ts", "a.m2ts")
        names.forEach { assertTrue(RcloneListing.isVideo(it), it) }
        listOf("a.mp3", "a.iso", "a.srt", "mkv", "a.", "a.mkv.part").forEach {
            assertEquals(false, RcloneListing.isVideo(it), it)
        }
    }

    @Test
    fun namesSortNaturallyIgnoringCase() {
        val folder = RcloneListing.parse(
            list(entry("Ep10.mkv"), entry("ep2.mkv"), entry("Ep1.mkv"), entry("ep02b.mkv")),
        )
        assertEquals(listOf("Ep1.mkv", "ep2.mkv", "ep02b.mkv", "Ep10.mkv"), folder.videos.map { it.name })
    }

    @Test
    fun aRepeatedNameIsListedOnce() {
        val folder = RcloneListing.parse(list(entry("a", dir = true), entry("a", dir = true), entry("v.mkv"), entry("v.mkv")))
        assertEquals(listOf("a"), folder.folders)
        assertEquals(1, folder.videos.size)
    }

    @Test
    fun anEmptyOrUnknownAnswerIsAnEmptyFolder() {
        assertTrue(RcloneListing.parse("""{"list":[]}""").isEmpty)
        assertTrue(RcloneListing.parse("{}").isEmpty)
        assertTrue(RcloneListing.parse("""{"list":[{"Name":"x.mkv","Extra":1,"IsDir":false}],"other":2}""").videos.size == 1)
    }

    @Test
    fun theRequestIsOneNonRecursiveLevelWithTimesButWithoutMimeTypes() {
        val request = Json.parseToJsonElement(RcloneListing.request("my box", "Movies/2024")).jsonObject
        assertEquals("my box:", request.getValue("fs").jsonPrimitive.content)
        assertEquals("Movies/2024", request.getValue("remote").jsonPrimitive.content)
        val opt = request.getValue("opt").jsonObject
        assertEquals(false, opt.getValue("recurse").jsonPrimitive.boolean)
        assertEquals(true, opt.getValue("noMimeType").jsonPrimitive.boolean)
        assertEquals(setOf("recurse", "noMimeType"), opt.keys)
    }

    @Test
    fun everyFileIsKeptWithItsTimeForTheWriteThrough() {
        val folder = RcloneListing.parse(
            """{"list":[
                {"Name":"a.mkv","Size":5,"IsDir":false,"ModTime":"2024-03-09T21:14:05.123456789Z"},
                {"Name":"notes.txt","Size":7,"IsDir":false,"ModTime":"2024-03-09T21:14:05Z"},
                {"Name":"x.bin","Size":9,"IsDir":false},
                {"Name":"Sub","Size":-1,"IsDir":true,"ModTime":"2024-03-09T21:14:05Z"}
            ]}""",
        )
        val files = folder.files!!
        assertEquals(listOf("a.mkv", "notes.txt", "x.bin"), files.map { it.name })
        assertEquals(RcloneIndexListing.parseModTime("2024-03-09T21:14:05.123456789Z"), files[0].modTimeMs)
        assertTrue(files[0].modTimeMs > 0)
        assertEquals(7L, files[1].size)
        assertEquals(0L, files[2].modTimeMs)
        // The folder view still shows only folders and videos.
        assertEquals(listOf("Sub"), folder.folders)
        assertEquals(listOf("a.mkv"), folder.videos.map { it.name })
    }

    @Test
    fun theRequestPassesTheReadOnlyPolicy() {
        val request = Json.parseToJsonElement(RcloneListing.request("box", "a/b")).jsonObject
        RcloneRpcPolicy.validate(RcloneRpcPolicy.LIST, request)
    }

    @Test
    fun aListOfAHundredThousandFilesStaysFast() {
        val entries = (0 until 100_000).map { entry("f$it.${if (it % 10 == 0) "mkv" else "nfo"}") }
        val folder = RcloneListing.parse("""{"list":[${entries.joinToString(",")}]}""")
        assertEquals(10_000, folder.videos.size)
        assertEquals("f0.mkv", folder.videos.first().name)
        assertEquals("f99990.mkv", folder.videos.last().name)
    }

    @Test
    fun sizesAreShownInDecimalUnits() {
        assertEquals("", formatRcloneSize(-1))
        assertEquals("999 B", formatRcloneSize(999))
        assertEquals("1.0 KB", formatRcloneSize(1000))
        assertEquals("1.5 GB", formatRcloneSize(1_500_000_000))
        assertEquals("12.1 GB", formatRcloneSize(12_100_000_000))
    }
}
