package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArchiveSubtitleFixes411Test {
    private var next = 0
    private fun entry(path: String) = ArchiveEntry(next++, path, false, 1_000L, 500L, null)

    private fun utf16(text: String, littleEndian: Boolean): ByteArray = ByteArray(text.length * 2) { i ->
        val code = text[i / 2].code
        val low = (code and 0xFF).toByte()
        val high = (code shr 8).toByte()
        if ((i % 2 == 0) == littleEndian) low else high
    }

    @Test
    fun legacyCodepageIsDecodedNotReplacedWithQuestionMarks() {
        // "café" in windows-1252: the lone 0xE9 is not valid UTF-8, which used to become U+FFFD.
        val bytes = byteArrayOf('c'.code.toByte(), 'a'.code.toByte(), 'f'.code.toByte(), 0xE9.toByte())
        assertEquals("café", decodeSubtitleBytes(bytes))
    }

    @Test
    fun utf16WithAndWithoutBomIsDecoded() {
        val line = "1\n00:00:01,000 --> 00:00:02,000\nHello there, general\n"
        val withBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf16(line, littleEndian = true)
        assertEquals(line, decodeSubtitleBytes(withBom))
        assertEquals(line, decodeSubtitleBytes(utf16(line, littleEndian = true)))
        assertEquals(line, decodeSubtitleBytes(utf16(line, littleEndian = false)))
    }

    @Test
    fun plainUtf8StaysAndBinaryIsRefused() {
        assertEquals("Zażółć", decodeSubtitleBytes("Zażółć".encodeToByteArray()))
        val pgs = byteArrayOf('P'.code.toByte(), 'G'.code.toByte(), 0, 0, 0x12, 0x34, 0, 0, 0x80.toByte(), 0, 0, 1)
        assertNull(decodeSubtitleBytes(pgs))
    }

    @Test
    fun bitmapSubtitlesAreNotMatched() {
        val video = entry("Movie/Movie.mkv")
        val all = listOf(
            video, entry("Movie/Movie.English.srt"), entry("Movie/Movie.French.sup"),
            entry("Movie/Movie.German.idx"), entry("Movie/Movie.German.sub"),
        )
        val names = ArchiveSubtitleMatcher.match(video, all).map { it.entry.name }
        assertEquals(listOf("Movie.English.srt"), names)
        // A .sub without an .idx is the text format and stays.
        val alone = ArchiveSubtitleMatcher.match(video, listOf(video, entry("Movie/Movie.Spanish.sub"))).map { it.entry.name }
        assertEquals(listOf("Movie.Spanish.sub"), alone)
    }

    @Test
    fun subsFolderPerEpisodeMatchesItsEpisodeOnly() {
        val e1 = entry("Show.S01.1080p/Show.S01E01.1080p.WEB-GRP.mkv")
        val e2 = entry("Show.S01.1080p/Show.S01E02.1080p.WEB-GRP.mkv")
        val s1 = entry("Show.S01.1080p/Subs/Show.S01E01.1080p.WEB/2_English.srt")
        val s2 = entry("Show.S01.1080p/Subs/Show.S01E02.1080p.WEB/2_English.srt")
        val s2b = entry("Show.S01.1080p/Subs/Show.S01E02.1080p.WEB/3_French.srt")
        val all = listOf(e1, e2, s1, s2, s2b)
        val forTwo = ArchiveSubtitleMatcher.match(e2, all)
        assertEquals(listOf(s2.path, s2b.path), forTwo.map { it.entry.path })
        assertNotNull(forTwo.first().language)
        assertTrue(ArchiveSubtitleMatcher.match(e1, all).map { it.entry.path } == listOf(s1.path))
    }
}
