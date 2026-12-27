package com.nuvio.app.features.sim.dl

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntryFetch
import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.ArchivePart
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveServers
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.NotStreamable
import com.nuvio.app.features.archive.PartLocator
import com.nuvio.app.features.archive.PartSet
import com.nuvio.app.features.archive.SegmentSource
import com.nuvio.app.features.archive.StreamMapResult
import com.nuvio.app.features.archive.StreamMappers
import com.nuvio.app.features.archive.StreamProbe
import com.nuvio.app.features.archive.formats.ArchiveMapping
import com.nuvio.app.features.archive.formats.MapPart
import com.nuvio.app.features.archive.formats.StreamMapResult as FormatResult
import com.nuvio.app.features.archive.formats.StreamMappers as FormatMappers
import com.nuvio.app.features.archive.formats.VirtualFileMap
import com.nuvio.app.features.archive.peekZip
import com.nuvio.app.features.archive.pick.ArchiveEntryKind
import com.nuvio.app.features.archive.pick.ArchivePackPlan
import com.nuvio.app.features.archive.pick.ArchivePickerState
import com.nuvio.app.features.archive.pick.ArchiveSubtitleMatcher
import com.nuvio.app.features.archive.pick.decodeSubtitleBytes
import com.nuvio.app.features.archive.readSourceHead
import com.nuvio.app.features.archive.sniffContent
import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.downloads.ArchiveCrcException
import com.nuvio.app.features.downloads.FileDownloadSink
import com.nuvio.app.features.downloads.downloadHttpClient
import com.nuvio.app.features.downloads.downloadItem
import com.nuvio.app.features.downloads.peekArchiveVideo
import com.nuvio.app.features.downloads.transferArchiveEntry
import java.io.File
import java.util.zip.CRC32
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Archives against generated fixtures (SIM-ALL-SPEC part B): the real content sniffer, zip peek, entry mappers, loopback
 * range proxy, entry-only transfer, extraction copy and the pick/season/subtitle logic. The libarchive-backed readers
 * (rar, 7z, tar listing and extraction) cannot load their native library on the host and are device-only; the pure
 * Kotlin mappers of those formats are driven here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DlSimArchiveTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var server: SimServer
    private val served = ArrayList<String>()

    @Before
    fun setUp() {
        Assume.assumeTrue("the downloads simulation is not configured (CI job dl-sim)", DlEnv.configured)
        server = SimServer()
    }

    @After
    fun tearDown() {
        served.forEach(ArchiveServers::release)
        if (::server.isInitialized) server.close()
    }

    private fun uri(name: String): String = DlEnv.fx(name).toURI().toString()

    private fun local(name: String): ArchiveByteSource = assertNotNull(ArchivePlatform.openLocalSource(uri(name)), "open $name")

    private fun crcOf(bytes: ByteArray): Long = CRC32().also { it.update(bytes) }.value

    private val video: ByteArray by lazy { DlEnv.fx("video.mkv").readBytes() }

    private fun readMap(file: VirtualFileMap, parts: List<ArchiveByteSource>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (segment in file.segments) {
            var done = 0L
            val buffer = ByteArray(64 * 1024)
            while (done < segment.length) {
                val n = parts[segment.partIndex].readAt(segment.offset + done, buffer, 0, minOf(buffer.size.toLong(), segment.length - done).toInt())
                assertTrue(n > 0, "segment ended early at $done of ${segment.length}")
                out.write(buffer, 0, n)
                done += n
            }
        }
        return out.toByteArray()
    }

    private fun serveAndCompare(label: String, file: com.nuvio.app.features.archive.VirtualFile, expected: ByteArray) {
        val url = assertNotNull(ArchiveServers.serve(file), "$label: the proxy started")
        served += url
        val whole = httpGet(url)
        assertEquals(200, whole.status, "$label whole")
        assertBytesEqual("$label whole body", expected, whole.body)
        val size = expected.size
        for ((from, to) in listOf(0 to 99, size / 2 to size / 2 + 70_000, size - 1000 to size - 1, 32_760 to 32_780)) {
            val part = httpGet(url, "bytes=$from-$to")
            assertEquals(206, part.status, "$label range $from-$to")
            assertBytesEqual("$label range $from-$to", expected.copyOfRange(from, to + 1), part.body)
        }
        val tail = httpGet(url, "bytes=${size - 500}-")
        assertEquals(206, tail.status, "$label open-ended range")
        assertBytesEqual("$label open-ended range", expected.copyOfRange(size - 500, size), tail.body)
    }

    // ---- A01 content is told by its bytes ---------------------------------------------------------------------------

    @Test
    fun a01_sniffTellsFormatsByBytesNotByName() {
        val expected = mapOf(
            "video.mkv" to ArchiveFormat.Matroska,
            "stored.zip" to ArchiveFormat.Zip,
            "deflate.zip" to ArchiveFormat.Zip,
            "blocks.zip" to ArchiveFormat.Zip,
            "zip64.zip" to ArchiveFormat.Zip,
            "password.zip" to ArchiveFormat.Zip,
            "video.tar" to ArchiveFormat.Tar,
            "video.tar.gz" to ArchiveFormat.Gzip,
            "video-copy.7z" to ArchiveFormat.SevenZip,
            "video-lzma.7z" to ArchiveFormat.SevenZip,
            "split/video.7z.001" to ArchiveFormat.SevenZip,
            "split/raw.mkv.001" to ArchiveFormat.Matroska,
            "rar/stored5.rar" to ArchiveFormat.Rar5,
            "rar/multi.part01.rar" to ArchiveFormat.Rar4,
        )
        for ((name, format) in expected) {
            val source = local(name)
            try {
                assertEquals(format, sniffContent(readSourceHead(source)), name)
            } finally {
                source.close()
            }
        }
        // A zip served under a video name is still a zip.
        val copy = File(temporary.newFolder(), "movie.mkv")
        DlEnv.fx("stored.zip").copyTo(copy)
        val source = assertNotNull(ArchivePlatform.openLocalSource(copy.toURI().toString()))
        try {
            assertEquals(ArchiveFormat.Zip, sniffContent(readSourceHead(source)), "mislabeled zip")
        } finally {
            source.close()
        }
    }

    // ---- A02 peek of the zip directory, local and remote -------------------------------------------------------------

    @Test
    fun a02_peekFindsTheVideoAndItsLayoutLocalAndOverHttp() {
        val crc = crcOf(video)
        val layouts = mapOf(
            "stored.zip" to ZipEntryMapping.Plain::class,
            "zip64.zip" to ZipEntryMapping.Plain::class,
            "blocks.zip" to ZipEntryMapping.StoredBlocks::class,
            "deflate.zip" to ZipEntryMapping.Compressed::class,
        )
        for ((name, layout) in layouts) {
            val route = server.route("/$name", FileContent(DlEnv.fx(name)))
            val sources = listOf(
                "local" to local(name),
                "http" to assertNotNull(ArchivePlatform.openRemoteSource(server.url("/$name"), emptyMap()), "$name remote"),
            )
            for ((where, source) in sources) {
                try {
                    val plan = assertNotNull(peekZip(source).video, "$name ($where) has one video")
                    assertEquals(video.size.toLong(), plan.videoSize, "$name ($where) video size")
                    assertEquals(crc, plan.crc32, "$name ($where) crc")
                    assertEquals(layout, plan.mapping::class, "$name ($where) layout")
                } finally {
                    source.close()
                }
            }
            val fetched = route.log.sumOf { r ->
                val range = r.range ?: return@sumOf route.content.length
                val (a, b) = range.removePrefix("bytes=").split('-')
                (b.toLongOrNull() ?: (route.content.length - 1)) - a.toLong() + 1
            }
            assertTrue(fetched < route.content.length, "$name: the peek read $fetched of ${route.content.length} bytes, not the archive")
        }
    }

    @Test
    fun a02b_passwordZipIsListedAsEncrypted() {
        val source = local("password.zip")
        try {
            val peek = peekZip(source)
            assertTrue(peek.entries.any { it.isEncrypted }, "the entry is marked encrypted")
        } finally {
            source.close()
        }
    }

    // ---- A03 the loopback proxy plays the inner video byte-exact -----------------------------------------------------

    @Test
    fun a03_zipEntriesAreServedByteExactWithRanges() {
        for (name in listOf("stored.zip", "blocks.zip", "zip64.zip")) {
            val source = local(name)
            val result = try {
                StreamMappers.map(StreamProbe(source, SegmentSource.LocalFile(uri(name)), name))
            } finally {
                source.close()
            }
            val mapped = assertIs<StreamMapResult.Mapped>(result, "$name maps in place")
            serveAndCompare(name, mapped.file, video)
        }
    }

    @Test
    fun a03b_aRemoteZipIsServedThroughTheProxyToo() {
        server.route("/blocks.zip", FileContent(DlEnv.fx("blocks.zip")))
        val url = server.url("/blocks.zip")
        val source = assertNotNull(ArchivePlatform.openRemoteSource(url, emptyMap()))
        val result = try {
            StreamMappers.map(StreamProbe(source, SegmentSource.Remote(url), "blocks.zip"))
        } finally {
            source.close()
        }
        serveAndCompare("remote blocks.zip", assertIs<StreamMapResult.Mapped>(result).file, video)
    }

    @Test
    fun a03c_compressedAndEncryptedZipsAreRefusedNotServedWrong() {
        val deflate = local("deflate.zip")
        val compressed = try {
            StreamMappers.map(StreamProbe(deflate, SegmentSource.LocalFile(uri("deflate.zip")), "deflate.zip"))
        } finally {
            deflate.close()
        }
        val refused = assertIs<StreamMapResult.Refused>(compressed)
        assertEquals(NotStreamable.Compressed, refused.reason)
        val locked = local("password.zip")
        val encrypted = try {
            StreamMappers.map(StreamProbe(locked, SegmentSource.LocalFile(uri("password.zip")), "password.zip"))
        } finally {
            locked.close()
        }
        val lockedResult = assertIs<StreamMapResult.Refused>(encrypted)
        DlKnownBug.expect(
            "A-ENC-ZIP",
            "a password zip is refused as Corrupt(\"No single video\") not Encrypted: singleVideoEntry drops encrypted entries " +
                "(ContentSniffer.kt:76), so peek.video is null and ZipStreamMapper.map returns at VirtualFile.kt:289 before the " +
                "isEncrypted check at :294 that only runs for an explicit entryIndex",
        ) { assertIs<NotStreamable.Encrypted>(lockedResult.reason) }
    }

    @Test
    fun a03d_sevenZipCopyAndTarAreServedByteExact() {
        for (name in listOf("video-copy.7z", "video.tar")) {
            val source = local(name)
            val result = try {
                StreamMappers.map(StreamProbe(source, SegmentSource.LocalFile(uri(name)), name))
            } finally {
                source.close()
            }
            val mapped = assertIs<StreamMapResult.Mapped>(result, "$name maps in place")
            serveAndCompare(name, mapped.file, video)
        }
    }

    @Test
    fun a03e_lzmaSevenZipAndGzipAreNotServedInPlace() {
        val seven = local("video-lzma.7z")
        val result = try {
            StreamMappers.map(StreamProbe(seven, SegmentSource.LocalFile(uri("video-lzma.7z")), "video-lzma.7z"))
        } finally {
            seven.close()
        }
        assertTrue(result is StreamMapResult.Refused, "compressed 7z must be refused, was $result")
        val gz = local("video.tar.gz")
        try {
            val whole = FormatMappers.map(listOf(MapPart("video.tar.gz", gz)))
            val unreadable = assertIs<ArchiveMapping.Unreadable>(whole)
            assertIs<FormatResult.NotStreamable>(unreadable.result)
        } finally {
            gz.close()
        }
    }

    @Test
    fun a03f_aSplitSevenZipPlaysAcrossItsVolumes() {
        val dir = DlEnv.fx("split")
        val names = dir.listFiles().orEmpty().map { it.name }.filter { it.startsWith("video.7z.") }.sorted()
        assertTrue(names.size >= 3, "the fixture has several volumes: $names")
        val locator = object : PartLocator {
            override fun locate(first: SegmentSource, name: String): PartSet = PartSet(
                parts = names.mapIndexed { i, n ->
                    val f = File(dir, n)
                    ArchivePart(i, n, SegmentSource.LocalFile(f.toURI().toString()), f.length())
                },
                missing = emptyList(),
            )
        }
        val first = local("split/${names.first()}")
        val result = try {
            StreamMappers.map(StreamProbe(first, SegmentSource.LocalFile(uri("split/${names.first()}")), names.first(), parts = locator))
        } finally {
            first.close()
        }
        serveAndCompare("split 7z", assertIs<StreamMapResult.Mapped>(result).file, video)
    }

    @Test
    fun a03g_aSplitSevenZipWithAMissingVolumeNamesIt() {
        val dir = DlEnv.fx("split")
        val names = dir.listFiles().orEmpty().map { it.name }.filter { it.startsWith("video.7z.") }.sorted()
        val locator = object : PartLocator {
            override fun locate(first: SegmentSource, name: String): PartSet = PartSet(
                parts = names.dropLast(1).mapIndexed { i, n ->
                    val f = File(dir, n)
                    ArchivePart(i, n, SegmentSource.LocalFile(f.toURI().toString()), f.length())
                },
                missing = listOf(names.last()),
            )
        }
        val first = local("split/${names.first()}")
        val result = try {
            StreamMappers.map(StreamProbe(first, SegmentSource.LocalFile(uri("split/${names.first()}")), names.first(), parts = locator))
        } finally {
            first.close()
        }
        val refused = assertIs<StreamMapResult.Refused>(result, "an incomplete set is not served")
        assertTrue(refused.reason is NotStreamable.MissingParts || refused.reason is NotStreamable.Corrupt, "reason: ${refused.reason}")
    }

    @Test
    fun a03h_aRawSplitVideoIsTheSlicesLaidEndToEnd() {
        val dir = DlEnv.fx("split")
        val names = dir.listFiles().orEmpty().map { it.name }.filter { it.startsWith("raw.mkv.") }.sorted()
        assertTrue(names.size >= 3, "slices: $names")
        val sources = names.map { local("split/$it") }
        try {
            val result = FormatMappers.resolveVideo(names.mapIndexed { i, n -> MapPart(n, sources[i]) })
            val mapped = assertIs<FormatResult.Mapped>(result)
            assertEquals("raw.mkv", mapped.file.name)
            assertBytesEqual("raw split", video, readMap(mapped.file, sources))
        } finally {
            sources.forEach { it.close() }
        }
    }

    @Test
    fun a03i_storedRarFilesMapAndMatchTheirChecksum() {
        val single = local("rar/stored5.rar")
        try {
            val mapping = assertIs<ArchiveMapping.Entries>(FormatMappers.map(listOf(MapPart("stored5.rar", single))))
            val hello = assertNotNull(mapping.entries.firstOrNull { it.entry.name == "helloworld.txt" }, "helloworld.txt is listed")
            val mapped = assertIs<FormatResult.Mapped>(hello.result)
            val bytes = readMap(mapped.file, listOf(single))
            assertEquals("hello libarchive test suite!\n", String(bytes, Charsets.UTF_8))
            hello.entry.crc32?.let { assertEquals(it, crcOf(bytes), "rar5 stored crc") }
        } finally {
            single.close()
        }
        val sources = (1..10).map { local("rar/multi.part%02d.rar".format(it)) }
        try {
            val parts = sources.mapIndexed { i, s -> MapPart("multi.part%02d.rar".format(i + 1), s) }
            val mapping = assertIs<ArchiveMapping.Entries>(FormatMappers.map(parts))
            assertTrue(mapping.entries.isNotEmpty(), "the multi-volume set lists files")
            val read = ArrayList<Pair<com.nuvio.app.features.archive.ArchiveEntry, ByteArray>>()
            for (entry in mapping.entries) {
                val result = entry.result
                if (result is FormatResult.Mapped) {
                    val bytes = readMap(result.file, sources)
                    assertEquals(entry.entry.uncompressedSize, bytes.size.toLong(), "${entry.entry.path} size")
                    if (result.file.segments.map { it.partIndex }.distinct().size == 1) {
                        entry.entry.crc32?.let { assertEquals(it, crcOf(bytes), "${entry.entry.path} crc") }
                    } else {
                        read += entry.entry to bytes
                    }
                }
            }
            assertTrue(read.isNotEmpty(), "the set has a file that spans volumes")
            DlKnownBug.expect(
                "A-RAR-SPLIT-CRC",
                "the crc32 listed for a rar4 file that spans volumes (RarStreamMapper.kt:90) is not the crc of the bytes the mapper " +
                    "assembles (observed 3268696310 vs 1577428579 for testdir/LibarchiveAddingTest2.html, run 52109438793); the mapped " +
                    "file itself drops the crc for several fragments (:111)",
            ) {
                for ((entry, bytes) in read) {
                    entry.crc32?.let { assertEquals(it, crcOf(bytes), "${entry.path} crc across volumes") }
                }
            }
        } finally {
            sources.forEach { it.close() }
        }
    }

    // ---- A04 entry-only transfer: resume and corrupt data ------------------------------------------------------------

    private fun entryItem(url: String, name: String) = downloadItem(url, "entry-$name").copy(fileName = name)

    @Test
    fun a04_entryTransferResumesFromAPartialFileByteExact() {
        for (name in listOf("blocks.zip", "stored.zip", "deflate.zip")) {
            server.route("/$name", FileContent(DlEnv.fx(name)))
            val item = entryItem(server.url("/$name"), name)
            val plan = assertNotNull(peekArchiveVideo(item, downloadHttpClient), "$name peeks")
            val part = File(temporary.newFolder(), "$name.mkv.part")
            fun run() = runBlocking {
                withTimeout(90_000) {
                    transferArchiveEntry(
                        item = item, plan = plan, sink = FileDownloadSink(part), client = downloadHttpClient,
                        validator = null, safeOffset = null, onSafeOffset = { }, onHeaders = { _, _ -> }, onProgress = { _, _ -> },
                    )
                }
            }
            run()
            assertFilesEqual("$name first pass", DlEnv.fx("video.mkv"), part)
            // A half-written file from an interrupted pass, cut at an arbitrary byte.
            java.io.RandomAccessFile(part, "rw").use { it.setLength(1_500_037L) }
            run()
            assertFilesEqual("$name resumed from 1500037 bytes", DlEnv.fx("video.mkv"), part)
        }
    }

    @Test
    fun a04b_aCorruptEntryFailsTheChecksumAndLeavesNothing() {
        val corrupt = File(temporary.newFolder(), "corrupt.zip")
        DlEnv.fx("stored.zip").copyTo(corrupt)
        java.io.RandomAccessFile(corrupt, "rw").use { f ->
            f.seek(3L * 1024 * 1024)
            val b = f.read()
            f.seek(3L * 1024 * 1024)
            f.write(b xor 0x55)
        }
        server.route("/corrupt.zip", FileContent(corrupt))
        val item = entryItem(server.url("/corrupt.zip"), "corrupt.zip")
        val plan = assertNotNull(peekArchiveVideo(item, downloadHttpClient))
        val part = File(temporary.newFolder(), "corrupt.mkv.part")
        assertFailsWith<ArchiveCrcException> {
            runBlocking {
                withTimeout(90_000) {
                    transferArchiveEntry(
                        item = item, plan = plan, sink = FileDownloadSink(part), client = downloadHttpClient,
                        validator = null, safeOffset = null, onSafeOffset = { }, onHeaders = { _, _ -> }, onProgress = { _, _ -> },
                    )
                }
            }
        }
        assertEquals(0L, part.length(), "a wrong video is not kept")
    }

    // ---- A06 extract to a file next to the archive --------------------------------------------------------------------

    @Test
    fun a06_extractCopiesTheVideoChecksItAndKeepsTheArchive() {
        for (name in listOf("stored.zip", "blocks.zip", "zip64.zip")) {
            val folder = temporary.newFolder()
            val archive = File(folder, name)
            DlEnv.fx(name).copyTo(archive)
            val archiveUri = archive.toURI().toString()
            val source = assertNotNull(ArchivePlatform.openLocalSource(archiveUri))
            try {
                val plan = assertNotNull(peekZip(source).video)
                val output = assertNotNull(ArchivePlatform.createOutput(archiveUri, "extracted.mkv"))
                val outcome = ArchiveEntryFetch.run(
                    source = source, location = SegmentSource.LocalFile(archiveUri), displayName = name, plan = plan,
                    output = output, cancel = ArchiveCancel.Never, onProgress = { },
                )
                val success = assertIs<ExtractResult.Success>(outcome.result, "$name extract")
                assertTrue(success.crcChecked, "$name crc was checked")
                output.commit()
                assertFilesEqual("$name extracted", DlEnv.fx("video.mkv"), File(folder, "extracted.mkv"))
                assertTrue(archive.exists(), "$name stays until the caller deletes it")
                assertFalse(File(folder, "extracted.mkv.part").exists(), "no partial file is left")
            } finally {
                source.close()
            }
        }
    }

    @Test
    fun a06b_aChecksumMismatchAbortsTheOutputAndKeepsTheArchive() {
        val folder = temporary.newFolder()
        val archive = File(folder, "bad.zip")
        DlEnv.fx("stored.zip").copyTo(archive)
        java.io.RandomAccessFile(archive, "rw").use { f ->
            f.seek(2L * 1024 * 1024)
            val b = f.read()
            f.seek(2L * 1024 * 1024)
            f.write(b xor 0x7F)
        }
        val archiveUri = archive.toURI().toString()
        val source = assertNotNull(ArchivePlatform.openLocalSource(archiveUri))
        try {
            val plan = assertNotNull(peekZip(source).video)
            val output = assertNotNull(ArchivePlatform.createOutput(archiveUri, "bad.mkv"))
            val outcome = ArchiveEntryFetch.run(
                source = source, location = SegmentSource.LocalFile(archiveUri), displayName = "bad.zip", plan = plan,
                output = output, cancel = ArchiveCancel.Never, onProgress = { },
            )
            assertIs<ExtractResult.CrcMismatch>(outcome.result)
            output.abort()
            assertFalse(File(folder, "bad.mkv").exists(), "no video under the final name")
            assertFalse(File(folder, "bad.mkv.part").exists(), "no partial file")
            assertTrue(archive.exists(), "the archive is kept")
        } finally {
            source.close()
        }
    }

    // ---- A08 season pack: what is ticked, how it is named, subtitles --------------------------------------------------

    @Test
    fun a08_seasonPackSelectsEpisodesAndSubtitlesAndSkipsJunk() {
        val source = local("pack.zip")
        val entries = try {
            peekZip(source).entries
        } finally {
            source.close()
        }
        val state = ArchivePickerState.from(entries)
        assertTrue(state.isSeasonPack, "three episodes make a pack")
        val selected = state.selectedEntries.map { it.path }
        val episodes = selected.filter { it.endsWith(".mkv") }
        assertEquals(3, episodes.size, "three episodes ticked: $selected")
        assertEquals(3, selected.count { it.endsWith(".srt") }, "three subtitles ticked: $selected")
        for (junk in listOf("sample", "nfo", "txt", "jpg", "__MACOSX")) {
            assertTrue(selected.none { junk in it }, "$junk is not ticked: $selected")
        }
        val plan = ArchivePackPlan.build(state, "Show")
        val names = plan.filter { it.episode != null }.map { it.fileName }.sorted()
        assertEquals(listOf("Show S01E01.mkv", "Show S01E02.mkv", "Show S01E03.mkv"), names)
        val first = state.selectedEntries.first { it.path.endsWith("S01E01.720p.mkv") && !it.path.contains("Sample") }
        val matches = ArchiveSubtitleMatcher.match(first, entries)
        assertTrue(matches.any { it.entry.path.endsWith("S01E01.720p.srt") }, "the episode's own subtitle is found")
        assertTrue(matches.none { it.entry.path.endsWith("S01E02.720p.srt") }, "another episode's subtitle is not")
        assertTrue(state.rows.filter { it.kind == ArchiveEntryKind.Junk }.none { it.selected }, "junk rows are unticked")
    }

    @Test
    fun a08b_subtitlesInThreeEncodingsDecodeToTheSameText() {
        val utf8 = decodeSubtitleBytes(DlEnv.fx("pack/Show.S01E01.720p.srt").readBytes())
        val utf16 = decodeSubtitleBytes(DlEnv.fx("pack/Show.S01E02.720p.srt").readBytes())
        val latin = decodeSubtitleBytes(DlEnv.fx("pack/Show.S01E03.720p.srt").readBytes(), languageHint = "fr")
        assertTrue(utf8 != null && "Café crème" in utf8, "utf-8: $utf8")
        assertTrue(utf16 != null && "Café crème" in utf16, "utf-16: $utf16")
        assertTrue(latin != null && "crème" in latin, "cp1252: $latin")
        assertNull(decodeSubtitleBytes(DlEnv.fx("pack/poster.jpg").readBytes()), "binary data is not text")
    }
}
