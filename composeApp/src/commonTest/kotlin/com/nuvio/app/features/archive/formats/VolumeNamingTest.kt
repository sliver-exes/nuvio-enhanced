package com.nuvio.app.features.archive.formats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VolumeNamingTest {
    @Test
    fun partNumberedRarKeepsWidthAndOrder() {
        val one = VolumeNaming.parse("Show.S01E01.part01.rar")!!
        assertEquals(VolumeScheme.RarPartN, one.scheme)
        assertEquals(0, one.order)
        assertEquals("Show.S01E01.part02.rar", VolumeNaming.successor(one))
        val ten = VolumeNaming.parse("x.part9.rar")!!
        assertEquals("x.part10.rar", VolumeNaming.successor(ten))
        assertEquals("x.part100.rar", VolumeNaming.successor(VolumeNaming.parse("x.part99.rar")!!))
    }

    @Test
    fun oldStyleRarGoesRarR00ToR99ThenS00() {
        val rar = VolumeNaming.parse("movie.rar")!!
        assertEquals(0, rar.order)
        assertEquals("movie.r00", VolumeNaming.successor(rar))
        val r00 = VolumeNaming.parse("movie.r00")!!
        assertEquals(1, r00.order)
        assertEquals("movie.r01", VolumeNaming.successor(r00))
        val r99 = VolumeNaming.parse("movie.r99")!!
        assertEquals(100, r99.order)
        assertEquals("movie.s00", VolumeNaming.successor(r99))
        val s00 = VolumeNaming.parse("movie.s00")!!
        assertEquals(101, s00.order)
        assertEquals("movie.s01", VolumeNaming.successor(s00))
    }

    @Test
    fun rawSplitNumbersStartAtOne() {
        val first = VolumeNaming.parse("Film.7z.001")!!
        assertEquals(VolumeScheme.RawSplit, first.scheme)
        assertEquals(0, first.order)
        assertEquals("Film.7z.002", VolumeNaming.successor(first))
        assertNull(VolumeNaming.parse("Film.7z.000"))
    }

    @Test
    fun zipSplitEndsWithTheZipItself() {
        val z01 = VolumeNaming.parse("a.z01")!!
        assertEquals(VolumeScheme.ZipSplit, z01.scheme)
        assertEquals("a.z02", VolumeNaming.successor(z01))
        val groups = VolumeNaming.group(listOf("a.zip", "a.z02", "a.z01"))
        assertEquals(1, groups.size)
        assertEquals(listOf("a.z01", "a.z02", "a.zip"), groups[0].fileNames)
        assertTrue(groups[0].complete)
    }

    @Test
    fun plainFilesAreNotParts() {
        assertNull(VolumeNaming.parse("movie.mkv"))
        assertNull(VolumeNaming.parse("notes.txt"))
        assertFalse(VolumeNaming.isNumberedPart("movie.rar"))
        assertTrue(VolumeNaming.isNumberedPart("movie.r00"))
        assertTrue(VolumeNaming.isNumberedPart("movie.part2.rar"))
    }

    @Test
    fun groupOrdersPartsAndReportsGaps() {
        val groups = VolumeNaming.group(listOf("b.part3.rar", "b.part1.rar", "b.part2.rar", "other.mkv", "c.part1.rar", "c.part3.rar"))
        val b = groups.first { it.setKey == "b" }
        assertEquals(listOf("b.part1.rar", "b.part2.rar", "b.part3.rar"), b.fileNames)
        assertTrue(b.complete)
        val c = groups.first { it.setKey == "c" }
        assertEquals(listOf(1), c.missing)
        assertFalse(c.complete)
    }

    @Test
    fun oldStyleGroupHasNoGapAcrossR99ToS00() {
        val names = listOf("m.rar") + (0..99).map { "m.r" + it.toString().padStart(2, '0') } + listOf("m.s00")
        val group = VolumeNaming.group(names.shuffled()).single()
        assertTrue(group.complete)
        assertEquals("m.rar", group.first.fileName)
        assertEquals("m.s00", group.parts.last().fileName)
    }

    @Test
    fun missingFirstPartIsNotComplete() {
        val group = VolumeNaming.group(listOf("d.part2.rar", "d.part3.rar")).single()
        assertFalse(group.complete)
        assertEquals(listOf(0), group.missing)
    }

    @Test
    fun caseIsIgnoredButKept() {
        val part = VolumeNaming.parse("MOVIE.PART1.RAR")!!
        assertEquals(0, part.order)
        assertEquals("MOVIE.PART2.RAR", VolumeNaming.successor(part))
        assertEquals("MOVIE.R00", VolumeNaming.successor(VolumeNaming.parse("MOVIE.RAR")!!))
    }

    @Test
    fun pathPrefixIsDropped() {
        assertEquals("x.part1.rar", VolumeNaming.parse("/storage/dl/x.part1.rar")!!.fileName)
    }
}
