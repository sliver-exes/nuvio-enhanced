package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.StreamMappers
import com.nuvio.app.features.archive.MemoryArchiveOutput
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ArchiveWiringTest {
    private fun header(vararg values: Int): ByteArray = ByteArray(512).also { values.forEachIndexed { i, v -> it[i] = v.toByte() } }

    @Test
    fun theRegistryKnowsTheLibArchiveFormatsFromTheStart() {
        assertEquals(ArchiveFormat.Rar5, ArchiveExtractors.forHeader(header(0x52, 0x61, 0x72, 0x21, 0x1A, 7, 1, 0))?.format)
        assertEquals(ArchiveFormat.SevenZip, ArchiveExtractors.forHeader(header(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C))?.format)
        assertEquals(ArchiveFormat.Zip, ArchiveExtractors.forHeader(header(0x50, 0x4B, 3, 4))?.format)
        assertNull(ArchiveExtractors.forHeader(header(0x1A, 0x45, 0xDF, 0xA3)))
    }

    @Test
    fun theDirectPlayMappersAreRegisteredWithTheCoreProxy() {
        assertNotNull(StreamMappers.forHeader(header(0x52, 0x61, 0x72, 0x21, 0x1A, 7, 0)))
        assertNotNull(StreamMappers.forHeader(header(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)))
        assertNotNull(StreamMappers.forHeader(header(0x50, 0x4B, 3, 4)))
        assertNull(StreamMappers.forHeader(header(0x1A, 0x45, 0xDF, 0xA3)))
    }

    @Test
    fun oneSnifferTellsBothModulesTheSame() {
        // ArchiveMagic only narrows sniffContent: zip is the zip reader's, video containers are not archives.
        assertNull(ArchiveMagic.detect(header(0x50, 0x4B, 3, 4)))
        assertEquals(ArchiveFormat.Gzip, ArchiveMagic.detect(header(0x1F, 0x8B, 8, 0)))
    }

    @Test
    fun aScratchFileReadsBackWhatWasWrittenAndGoesAway() {
        val output = MemoryArchiveOutput()
        val scratch = OutputScratchFile(output)
        val bytes = ByteArray(1000) { it.toByte() }
        scratch.output.write(bytes, 0, bytes.size)
        val source = scratch.openSource()
        assertEquals(1000L, source.length)
        val back = ByteArray(10)
        assertEquals(10, source.readAt(5, back, 0, 10))
        assertEquals(5, back[0].toInt())
        assertTrue(back.indices.all { back[it].toInt() == it + 5 })
        scratch.delete()
    }
}
