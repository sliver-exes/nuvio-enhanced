package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.NotStreamable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun e(i: Int, path: String, size: Long = 100L, dir: Boolean = false) =
    ArchiveEntry(i, path, dir, size, size, null)

class ArchiveJunkRulesTest {
    @Test
    fun keepsVideosAndSubtitles() {
        assertEquals(ArchiveEntryKind.Video, ArchiveJunkRules.classify("Show/Show.S01E01.1080p.MKV"))
        assertEquals(ArchiveEntryKind.Subtitle, ArchiveJunkRules.classify("Subs/English.srt"))
    }

    @Test
    fun dropsUrlTxtNfoAndAds() {
        for (p in listOf("Visit site.url", "readme.txt", "x.nfo", "Downloaded from SomeSite.com.txt", "www.site.com.mkv.txt", "__MACOSX/._a.mkv", ".DS_Store", "Thumbs.db")) {
            assertEquals(ArchiveEntryKind.Junk, ArchiveJunkRules.classify(p), p)
        }
    }

    @Test
    fun dropsSamples() {
        assertEquals(ArchiveEntryKind.Junk, ArchiveJunkRules.classify("Movie/Sample/movie-sample.mkv"))
        assertEquals(ArchiveEntryKind.Junk, ArchiveJunkRules.classify("Movie.sample.mkv"))
        assertEquals(ArchiveEntryKind.Video, ArchiveJunkRules.classify("Samantha.S01E01.mkv"))
    }

    @Test
    fun moreVideoTypesAndDiscImage() {
        for (x in listOf("a.vob", "a.3gp", "a.m2ts", "a.mts", "a.ts", "a.webm", "a.wmv", "a.flv", "a.ogv")) {
            assertEquals(ArchiveEntryKind.Video, ArchiveJunkRules.classify(x), x)
        }
        assertEquals(ArchiveEntryKind.Disc, ArchiveJunkRules.classify("Movie.ISO"))
        assertFalse(ArchiveJunkRules.isKept(ArchiveEntryKind.Disc))
        assertTrue(ArchivePickerState.from(listOf(e(0, "m.iso", 5))).selectedEntries.isEmpty())
    }

    @Test
    fun unknownFilesAreOther() {
        assertEquals(ArchiveEntryKind.Other, ArchiveJunkRules.classify("data.bin"))
        assertTrue(ArchiveJunkRules.isKept(ArchiveEntryKind.Video))
        assertFalse(ArchiveJunkRules.isKept(ArchiveEntryKind.Other))
    }
}

class ArchiveSeasonMapperTest {
    @Test
    fun mapsSxxExxInEpisodeOrder() {
        val m = ArchiveSeasonMapper.map(listOf(e(0, "Show.S01E02.mkv"), e(1, "Show.S01E01.mkv"), e(2, "Show.S01E10.mkv")))
        assertEquals(listOf(1, 2, 10), m.episodes.map { it.episode })
        assertTrue(m.isSeasonPack)
        assertTrue(m.unmapped.isEmpty())
    }

    @Test
    fun seasonFromFolderWhenNameHasOnlyEpisode() {
        val m = ArchiveSeasonMapper.map(listOf(e(0, "Season 2/E01.mkv"), e(1, "Season 2/E02.mkv")))
        assertEquals(listOf(2 to 1, 2 to 2), m.episodes.map { it.season to it.episode })
        assertEquals(2, ArchiveSeasonMapper.seasonFromFolders("Show/Season 2/x.mkv"))
        assertNull(ArchiveSeasonMapper.seasonFromFolders("x.mkv"))
    }

    @Test
    fun defaultSeasonAndUnmapped() {
        val m = ArchiveSeasonMapper.map(listOf(e(0, "Ep.E05.mkv"), e(1, "extra.mkv")), defaultSeason = 3)
        assertEquals(3, m.episodes.single().season)
        assertEquals(1, m.unmapped.size)
        assertFalse(m.isSeasonPack)
    }

    @Test
    fun duplicateEpisodeKeepsLargerFile() {
        val m = ArchiveSeasonMapper.map(listOf(e(0, "a.S01E01.mkv", 10), e(1, "b.S01E01.mkv", 50)))
        assertEquals(1, m.episodes.single().entry.index)
    }

    @Test
    fun labelPads() = assertEquals("S01E05", ArchiveSeasonMapper.label(1, 5))
}

class ArchivePickerStateTest {
    private val entries = listOf(
        e(0, "Show/", dir = true, size = 0),
        e(1, "Show/Show.S01E02.mkv", 2_000),
        e(2, "Show/Show.S01E01.mkv", 1_000),
        e(3, "Show/Sample/sample.mkv", 50),
        e(4, "Show/Downloaded from x.txt", 1),
        e(5, "Show/Show.S01E01.srt", 10),
        e(6, "Show/cover.bin", 5),
    )

    @Test
    fun preselectsVideosAndSubsNotJunk() {
        val s = ArchivePickerState.from(entries)
        assertEquals(setOf(1, 2, 5), s.selectedEntries.map { it.index }.toSet())
        assertTrue(s.rows.none { it.entry.isDirectory })
        assertEquals(3_010L, s.selectedBytes)
    }

    @Test
    fun packRowsAreInEpisodeOrderWithLabels() {
        val s = ArchivePickerState.from(entries)
        assertTrue(s.isSeasonPack)
        assertEquals(listOf(2, 1), s.rows.take(2).map { it.entry.index })
        assertEquals("S01E01", s.rows.first().episodeLabel)
    }

    @Test
    fun toggleChangesTotalAndConfirm() {
        var s = ArchivePickerState.from(entries).toggle(3)
        assertEquals(3_060L, s.selectedBytes)
        s = s.selectNone()
        assertEquals(0L, s.selectedBytes)
        assertFalse(s.canConfirm)
        assertEquals(3, s.selectAllVideos().selectedCount)
    }

    @Test
    fun unknownSizeAddsNothingButIsFlagged() {
        val s = ArchivePickerState.from(listOf(e(0, "a.mkv", -1), e(1, "b.mkv", 7)))
        assertEquals(7L, s.selectedBytes)
        assertTrue(s.hasUnknownSize)
    }

    @Test
    fun losingDuplicateEpisodeIsUnticked() {
        val s = ArchivePickerState.from(listOf(e(0, "a.S01E01.mkv", 10), e(1, "b.S01E01.mkv", 50), e(2, "a.S01E02.mkv", 5)))
        assertEquals(setOf(1, 2), s.selectedEntries.map { it.index }.toSet())
    }
}

class ArchivePackPlanTest {
    @Test
    fun namesEpisodesAndKeepsLooseFiles() {
        val s = ArchivePickerState.from(listOf(e(0, "x/a.S02E03.mkv", 9), e(1, "x/a.S02E04.mkv", 9), e(2, "x/a.srt", 1)))
        val items = ArchivePackPlan.build(s, "My: Show")
        assertEquals(listOf("My  Show S02E03.mkv", "My  Show S02E04.mkv", "a.srt"), items.map { it.fileName })
        assertEquals(listOf(3, 4, null), items.map { it.episode })
    }

    @Test
    fun singleVideoIsNotRenamed() {
        val items = ArchivePackPlan.build(ArchivePickerState.from(listOf(e(0, "Movie.2020.mkv", 9))), "Movie")
        assertEquals("Movie.2020.mkv", items.single().fileName)
    }
}

class ArchiveSubtitleAndNextTest {
    @Test
    fun matchesSubsByNameWithLanguage() {
        val all = listOf(e(0, "Show.S01E01.mkv"), e(1, "Show.S01E01.en.srt"), e(2, "Show.S01E01.fr.ass"), e(3, "Show.S01E02.mkv"), e(4, "Show.S01E02.en.srt"))
        val m = ArchiveSubtitleMatcher.match(all[0], all)
        assertEquals(listOf(1, 2), m.map { it.entry.index })
        assertEquals(listOf("en", "fr"), m.map { it.language })
    }

    @Test
    fun subsFolderMatchesByEpisode() {
        val all = listOf(e(0, "a/Show.S01E01.mkv"), e(1, "a/Show.S01E02.mkv"), e(2, "a/Subs/Show.S01E02.English.srt"))
        assertEquals(emptyList(), ArchiveSubtitleMatcher.match(all[0], all))
        assertEquals(listOf(2), ArchiveSubtitleMatcher.match(all[1], all).map { it.entry.index })
    }

    @Test
    fun loneVideoGetsLoneSubtitle() {
        val all = listOf(e(0, "Movie.mkv"), e(1, "eng.srt"))
        assertEquals(listOf(1), ArchiveSubtitleMatcher.match(all[0], all).map { it.entry.index })
    }

    @Test
    fun nextEpisodeStaysInArchive() {
        val s = ArchivePickerState.from(listOf(e(0, "S01E02.mkv"), e(1, "S01E01.mkv"), e(2, "S01E03.mkv")))
        assertEquals(0, s.nextEpisodeAfter(1)?.index)
        assertEquals(2, s.nextEpisodeAfter(0)?.index)
        assertNull(s.nextEpisodeAfter(2))
        assertNull(s.nextEpisodeAfter(99))
    }

    @Test
    fun reasons() {
        val c = com.nuvio.app.features.archive.zip.ZipEntryMapping.Compressed(0, 1, 2)
        assertEquals(NotStreamable.Compressed, ArchiveStreamability.reasonFor(c))
        assertEquals(NotStreamable.Encrypted(true), ArchiveStreamability.reasonFor(com.nuvio.app.features.archive.zip.ZipEntryMapping.Plain(0, 1), encrypted = true))
        assertNull(ArchiveStreamability.reasonFor(com.nuvio.app.features.archive.zip.ZipEntryMapping.Plain(0, 1)))
        assertEquals("a.part3.rar", ArchiveStreamability.firstMissing(NotStreamable.MissingParts(listOf("b.part5.rar", "a.part3.rar"))))
    }
}

class ArchiveChooseTest {
    @Test
    fun wantedEpisodeIsChosenElseLargestVideo() {
        val s = ArchivePickerState.from(listOf(e(0, "S01E01.mkv", 10), e(1, "S01E02.mkv", 20), e(2, "S01E03.mkv", 15)))
        assertEquals(listOf(2), chooseArchiveEntries(s, 1, 3).map { it.index })
        assertEquals(listOf(1), chooseArchiveEntries(s, 2, 9).map { it.index })
        assertEquals(listOf(1), chooseArchiveEntries(s, null, null).map { it.index })
    }

    @Test
    fun singleVideoIsChosenAndNoVideoIsEmpty() {
        assertEquals(listOf(0), chooseArchiveEntries(ArchivePickerState.from(listOf(e(0, "a.mkv"), e(1, "a.srt"))), null, null).map { it.index })
        assertTrue(chooseArchiveEntries(ArchivePickerState.from(listOf(e(0, "a.txt"))), null, null).isEmpty())
    }
}
