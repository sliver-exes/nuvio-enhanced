package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LibArchiveExtractorTest {
    private fun header(vararg bytes: Int) = ByteArray(bytes.size) { bytes[it].toByte() }

    @Test
    fun magicTellsFormatsByBytes() {
        assertEquals(ArchiveFormat.Rar5, ArchiveMagic.detect(header(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00, 9)))
        assertEquals(ArchiveFormat.Rar4, ArchiveMagic.detect(header(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00, 0xCF)))
        assertEquals(ArchiveFormat.SevenZip, ArchiveMagic.detect(header(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C, 0, 4)))
        assertEquals(ArchiveFormat.Gzip, ArchiveMagic.detect(header(0x1F, 0x8B, 0x08, 0)))
        assertEquals(ArchiveFormat.Xz, ArchiveMagic.detect(header(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00, 0)))
        assertEquals(ArchiveFormat.Zstd, ArchiveMagic.detect(header(0x28, 0xB5, 0x2F, 0xFD, 0)))
        assertEquals(ArchiveFormat.Bzip2, ArchiveMagic.detect(header(0x42, 0x5A, 0x68, 0x39, 0)))
    }

    @Test
    fun tarIsRecognisedByUstarAtOffset257() {
        val block = ByteArray(512)
        "ustar".encodeToByteArray().copyInto(block, 257)
        assertEquals(ArchiveFormat.Tar, ArchiveMagic.detect(block))
        assertNull(ArchiveMagic.detect(ByteArray(512)))
    }

    @Test
    fun zipAndVideoAreNotOurs() {
        assertNull(ArchiveMagic.detect(header(0x50, 0x4B, 0x03, 0x04)))
        assertNull(ArchiveMagic.detect(header(0x1A, 0x45, 0xDF, 0xA3)))
        assertNull(ArchiveMagic.detect(ByteArray(0)))
    }

    @Test
    fun eachExtractorClaimsOnlyItsOwnFormat() {
        val rar5 = LibArchiveExtractor(ArchiveFormat.Rar5)
        val sevenZip = LibArchiveExtractor(ArchiveFormat.SevenZip)
        val data = header(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C, 0, 4)
        assertTrue(sevenZip.canRead(data))
        assertTrue(!rar5.canRead(data))
    }

    @Test
    fun pathsAreNormalisedAndTraversalIsRejected() {
        assertEquals("a/b/c.mkv", LibArchiveSession.safePath("/a\\b/./c.mkv"))
        assertNull(LibArchiveSession.safePath("../evil.mkv"))
        assertNull(LibArchiveSession.safePath("a/../../evil"))
        assertNull(LibArchiveSession.safePath("///"))
    }

    @Test
    fun linksAreDroppedFromTheListing() {
        val file = NativeEntry("movie.mkv", isDirectory = false, isRegularFile = true, size = 10, modifiedEpochMs = 0, isEncrypted = false)
        val link = NativeEntry("link", isDirectory = false, isRegularFile = false, size = 0, modifiedEpochMs = 0, isEncrypted = false)
        val dir = NativeEntry("d", isDirectory = true, isRegularFile = false, size = 0, modifiedEpochMs = 0, isEncrypted = false)
        assertEquals("movie.mkv", LibArchiveSession.toEntry(3, file)?.path)
        assertEquals(3, LibArchiveSession.toEntry(3, file)?.index)
        assertNull(LibArchiveSession.toEntry(4, link))
        assertTrue(LibArchiveSession.toEntry(5, dir)!!.isDirectory)
    }
}
