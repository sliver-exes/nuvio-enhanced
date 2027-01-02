package com.nuvio.app.features.rclone

import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RcloneSiblingsTest {
    private fun hit(path: String) = RcloneLiveLogic.hitFor("gd", path, 10L)

    private val numbers = listOf(12, 3, 1, 11, 2, 10)

    private fun lectures() = numbers.map { hit("Course/Lecture $it.mp4") }

    private fun base(h: IndexHit) = MetaPreview(id = RcloneItemRef(h.remote, h.path).encode(), type = "movie", name = h.name)

    @Test
    fun siblingsPlayInNaturalNumberOrder() {
        val names = RcloneSiblings.ordered(lectures()).map { it.name }
        assertEquals(listOf(1, 2, 3, 10, 11, 12).map { "Lecture $it.mp4" }, names)
    }

    @Test
    fun barenumberNamesAreNaturalToo() {
        val hits = listOf("12", "1", "10", "3", "2", "11").map { hit("S/$it.mkv") }
        assertEquals(listOf("1", "2", "3", "10", "11", "12").map { "$it.mkv" }, RcloneSiblings.ordered(hits).map { it.name })
    }

    @Test
    fun aTappedFileOpensItsFolderPlaylistOnItself() {
        val all = lectures()
        val tapped = all.first { it.name == "Lecture 3.mp4" }
        val preview = RcloneSiblings.preview(tapped, all, base(tapped))
        assertEquals("series", preview.type)
        assertEquals("Course", preview.name)
        val ref = RclonePlaylistRefs.parse(RcloneItemRef.parse(preview.id)!!) as RclonePlaylistRef.Folder
        assertTrue(ref.flat)
        assertEquals("Course", ref.folder)
        assertEquals(1 to 3, ref.focus)
    }

    @Test
    fun theOpenedPageStartsOnTheFileAndNextIsTheNumberAfterIt() {
        val all = lectures()
        val tapped = all.first { it.name == "Lecture 3.mp4" }
        val refText = RcloneSiblings.preview(tapped, all, base(tapped)).id
        val ref = RcloneItemRef.parse(refText)!!
        val entries = RclonePlaylists.folderEntries(all, null)
        val meta = RclonePlaylist.meta(ref, ResolvedPlaylist("Course", null, entries))
        assertEquals("$refText:1:3", meta.defaultVideoId)
        assertEquals("Lecture 3.mp4", RclonePlaylists.entryFor(entries, 1, 3)!!.hit.name)
        // The player's next-episode rule on the page the tap opened: 3 is followed by 10, then 11, 12, then nothing.
        var at = 3
        val played = ArrayList<String>()
        while (true) {
            val next = PlayerNextEpisodeRules.resolveNextEpisode(meta.videos, 1, at) ?: break
            played += RclonePlaylists.entryFor(entries, next.season!!, next.episode!!)!!.hit.name
            at = next.episode!!
        }
        assertEquals(listOf(10, 11, 12).map { "Lecture $it.mp4" }, played)
    }

    @Test
    fun aFlatRefIsNotTheRecursiveOne() {
        val flat = RclonePlaylistRefs.folderRef("gd", "A", null, focus = 1 to 2, flat = true)
        val deep = RclonePlaylistRefs.folderRef("gd", "A", null, focus = 1 to 2)
        assertTrue((RclonePlaylistRefs.parse(flat) as RclonePlaylistRef.Folder).flat)
        assertFalse((RclonePlaylistRefs.parse(deep) as RclonePlaylistRef.Folder).flat)
        assertEquals("o/A@S1E2", deep.path.removePrefix(RclonePlaylistRefs.FOLDER_PREFIX))
    }

    @Test
    fun aShelfOfFilmsKeepsOpeningEachFileAsItsOwnTitle() {
        val films = listOf("Alpha (2001).mkv", "Beta (2002).mkv", "Gamma (2003).mkv").map { hit("Movies/$it") }
        val tapped = films.first()
        assertFalse(RcloneSiblings.isSet(films))
        assertEquals(base(tapped).id, RcloneSiblings.preview(tapped, films, base(tapped)).id)
    }

    @Test
    fun aLoneFileAndAnEpisodeOfASeriesAreLeftAlone() {
        val one = hit("Docs/Only.mp4")
        assertEquals(base(one).id, RcloneSiblings.preview(one, listOf(one), base(one)).id)
        val episode = MetaPreview(id = "rclone:gd:~series/show@S1E2", type = "series", name = "Show")
        val all = lectures()
        assertEquals(episode.id, RcloneSiblings.preview(all.first(), all, episode).id)
    }

    @Test
    fun aFileMissingFromTheListingIsLeftAlone() {
        val all = lectures()
        val stranger = hit("Other/Lecture 3.mp4")
        assertEquals(base(stranger).id, RcloneSiblings.preview(stranger, all, base(stranger)).id)
        assertNull(RclonePlaylistRefs.parse(RcloneItemRef("gd", "Other/Lecture 3.mp4")))
    }
}
