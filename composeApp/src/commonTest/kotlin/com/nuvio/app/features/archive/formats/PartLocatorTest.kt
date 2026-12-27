package com.nuvio.app.features.archive.formats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private class FolderLister(private val names: List<String>?, private val present: Set<String> = names?.toSet() ?: emptySet()) : PartLister {
    val probed = ArrayList<String>()
    override fun list(): Collection<String>? = names
    override fun exists(name: String): Boolean {
        probed += name
        return name in present
    }
}

class PartLocatorTest {
    @Test
    fun nameAtBuildsEveryScheme() {
        assertEquals("x.part03.rar", PartLocator.nameAt(VolumeNaming.parse("x.part01.rar")!!, 2))
        assertEquals("x.7z.004", PartLocator.nameAt(VolumeNaming.parse("x.7z.001")!!, 3))
        assertEquals("x.rar", PartLocator.nameAt(VolumeNaming.parse("x.r05")!!, 0))
        assertEquals("x.r00", PartLocator.nameAt(VolumeNaming.parse("x.rar")!!, 1))
        assertEquals("x.r99", PartLocator.nameAt(VolumeNaming.parse("x.rar")!!, 100))
        assertEquals("x.s00", PartLocator.nameAt(VolumeNaming.parse("x.rar")!!, 101))
        assertEquals("X.R01", PartLocator.nameAt(VolumeNaming.parse("X.RAR")!!, 2))
        assertEquals("x.z02", PartLocator.nameAt(VolumeNaming.parse("x.z01")!!, 1))
    }

    @Test
    fun folderListingGivesTheSetAndNamesTheGap() {
        val lister = FolderLister(listOf("a.part1.rar", "a.part2.rar", "a.part4.rar", "other.mkv"))
        val set = PartLocator.locate("a.part2.rar", lister)
        assertEquals(listOf("a.part1.rar", "a.part2.rar"), set.names)
        assertEquals(listOf("a.part3.rar"), set.missing)
        assertEquals(emptyList(), lister.probed)
    }

    @Test
    fun completeFolderSet() {
        val set = PartLocator.locate("m.rar", FolderLister(listOf("m.rar", "m.r00", "m.r01", "x.txt")))
        assertEquals(listOf("m.rar", "m.r00", "m.r01"), set.names)
        assertEquals(emptyList(), set.missing)
    }

    @Test
    fun urlProbingStopsAtTheFirstMissingPartAndStartsFromTheFirst() {
        val lister = FolderLister(null, present = setOf("v.part1.rar", "v.part2.rar", "v.part3.rar"))
        val set = PartLocator.locate("v.part2.rar", lister)
        assertEquals(listOf("v.part1.rar", "v.part2.rar", "v.part3.rar"), set.names)
        assertEquals("v.part4.rar", lister.probed.last())
    }

    @Test
    fun aPlainFileIsASetOfOne() {
        val set = PartLocator.locate("film.mkv", FolderLister(null))
        assertEquals(listOf("film.mkv"), set.names)
        assertNull(set.scheme)
    }
}
