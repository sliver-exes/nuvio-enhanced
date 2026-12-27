package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipEntryMapping

/**
 * A virtual file: a video that is described, not stored. The loopback proxy serves it with Range support by
 * reading each requested byte from the segment that holds it. A zip entry, a stored rar spread over several
 * part files and a 7z copy stream are all just different segment lists, so new formats need a mapper, not a
 * new proxy.
 */
internal class VirtualFile(
    val name: String,
    val mime: String,
    val segments: List<VirtualSegment>,
) {
    /** Start of each segment inside the virtual file; [starts].last() + last length = [size]. */
    private val starts: LongArray = LongArray(segments.size).also { out ->
        var at = 0L
        segments.forEachIndexed { i, s -> out[i] = at; at += s.length }
    }

    val size: Long = segments.sumOf { it.length }

    /** Index of the segment that holds virtual byte [position], or -1 when out of range. */
    fun segmentIndexAt(position: Long): Int {
        if (position < 0L || position >= size) return -1
        var lo = 0
        var hi = segments.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= position) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun segmentStart(index: Int): Long = starts[index]
}

/**
 * [length] virtual bytes read from [source] starting at [offset]. With a [layout] the source bytes are a
 * repeating header + payload pattern (deflate stored blocks) and [offset] is the first block header.
 * [transform] post-processes bytes after they are read (decrypt); null for plain data.
 */
internal data class VirtualSegment(
    val source: SegmentSource,
    val offset: Long,
    val length: Long,
    val layout: BlockLayout? = null,
    val transform: SegmentTransform? = null,
)

/** Source bytes are `[header][payload]` repeated; virtual bytes are the payloads in order (RFC 1951 3.2.4 for zip). */
internal data class BlockLayout(val payload: Int, val header: Int)

/** Where the bytes of a segment live. */
internal sealed interface SegmentSource {
    /** An http(s) URL read with Range requests, with the headers/cookies of the original stream. */
    data class Remote(val url: String, val headers: Map<String, String> = emptyMap()) : SegmentSource

    /** A local file path or file:// uri. */
    data class LocalFile(val path: String) : SegmentSource

    /** A Storage Access Framework document uri (content://). */
    data class Saf(val uri: String) : SegmentSource

    /** A file still being written (play while extracting / downloading). Reads past the end wait. */
    data class Growing(val file: GrowingFile) : SegmentSource

    /** Another virtual file (a stored zip inside a stored rar). */
    data class Virtual(val file: VirtualFile) : SegmentSource
}

/**
 * Per-segment byte transform, for seekable ciphers (AES-CTR, AES-CBC). Interface only in 4.1.0: no
 * implementation ships, segments carry null.
 */
internal interface SegmentTransform {
    /**
     * Transforms [count] bytes of [buffer] in place. [segmentPosition] is the position, inside the segment's
     * source bytes, of the first byte of the buffer range.
     */
    fun apply(segmentPosition: Long, buffer: ByteArray, offset: Int, count: Int)
}

/** A file that is written while it is read. */
internal interface GrowingFile {
    /** Bytes available now. */
    val written: Long

    /** True once nothing more will be written (finished, failed or cancelled). */
    val done: Boolean

    /** Final size when known (the video size), for the Content-Length of a not-yet-complete file. */
    val expectedLength: Long

    /**
     * Reads at [offset]; blocks until at least one byte is there or the file is [done]. Returns -1 at the end
     * of a finished file, or when it ended before [offset].
     */
    fun readAtWaiting(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int
}

/** Opens the bytes behind a [SegmentSource]. */
internal fun interface SegmentOpener {
    fun open(source: SegmentSource): ArchiveByteSource?
}

/** The opener the app uses: remote via HTTP Range, local and SAF via the platform, growing and virtual in common code. */
internal object PlatformSegmentOpener : SegmentOpener {
    override fun open(source: SegmentSource): ArchiveByteSource? = when (source) {
        is SegmentSource.Remote -> ArchivePlatform.openRemoteSource(source.url, source.headers)
        is SegmentSource.LocalFile -> ArchivePlatform.openLocalSource(source.path)
        is SegmentSource.Saf -> ArchivePlatform.openLocalSource(source.uri)
        is SegmentSource.Growing -> GrowingFileSource(source.file)
        is SegmentSource.Virtual -> VirtualFileSource(source.file, this)
    }
}

/** Reads a [GrowingFile] as a byte source; reads past the written end wait for the writer. */
internal class GrowingFileSource(private val file: GrowingFile) : ArchiveByteSource {
    override val length: Long get() = file.expectedLength
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int =
        file.readAtWaiting(offset, buffer, bufferOffset, count)

    override fun close() = Unit
}

/**
 * Random-access reader of a [VirtualFile]. Sources behind segments are opened on first use and kept until
 * [close]; one reader per HTTP connection, so concurrent player reads do not share a cursor.
 */
internal class VirtualFileSource(
    private val file: VirtualFile,
    private val opener: SegmentOpener,
) : ArchiveByteSource {
    private val open = HashMap<SegmentSource, ArchiveByteSource>()

    override val length: Long get() = file.size

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (count <= 0) return 0
        val index = file.segmentIndexAt(offset)
        if (index < 0) return -1
        val segment = file.segments[index]
        val within = offset - file.segmentStart(index)
        val layout = segment.layout
        val sourceOffset: Long
        val available: Long
        if (layout == null) {
            sourceOffset = segment.offset + within
            available = segment.length - within
        } else {
            val block = within / layout.payload
            val inBlock = within % layout.payload
            sourceOffset = segment.offset + block * (layout.payload + layout.header).toLong() + layout.header + inBlock
            available = minOf(layout.payload - inBlock, segment.length - within)
        }
        val want = minOf(count.toLong(), available).toInt()
        val source = open.getOrPut(segment.source) { opener.open(segment.source) ?: return -1 }
        val read = source.readAt(sourceOffset, buffer, bufferOffset, want)
        if (read > 0) segment.transform?.apply(sourceOffset - segment.offset, buffer, bufferOffset, read)
        return read
    }

    override fun close() {
        open.values.forEach { runCatching { it.close() } }
        open.clear()
    }
}

/** Why a mapper cannot give a seekable virtual file. The UI words each one. */
internal sealed interface NotStreamable {
    /** Entry is compressed: only play-while-extracting works. */
    data object Compressed : NotStreamable

    /** Solid archive: entries depend on each other. */
    data object Solid : NotStreamable

    data class Encrypted(val needsPassword: Boolean) : NotStreamable

    /** Parts that were not found, by name. */
    data class MissingParts(val names: List<String>) : NotStreamable

    data class Corrupt(val detail: String) : NotStreamable
}

/** Answer of a mapper. */
internal sealed interface StreamMapResult {
    data class Mapped(val file: VirtualFile) : StreamMapResult
    data class Refused(val reason: NotStreamable) : StreamMapResult
}

/**
 * What a mapper is given: the archive's first bytes, its source, where it came from (for sibling parts), and
 * the entry wanted ([entryIndex] null = the single video).
 */
internal class StreamProbe(
    val source: ArchiveByteSource,
    val location: SegmentSource,
    val displayName: String,
    val entryIndex: Int? = null,
    val password: ArchivePasswordProvider? = null,
    val parts: PartLocator? = null,
)

/** Turns an archive into a [VirtualFile], without decoding when the layout allows it. */
internal interface StreamMapper {
    val format: ArchiveFormat
    fun canMap(header: ByteArray): Boolean
    fun map(probe: StreamProbe): StreamMapResult
}

/** One sibling part of a multi-part archive. */
internal data class ArchivePart(val index: Int, val name: String, val source: SegmentSource, val length: Long)

/** What [PartLocator.locate] found. */
internal class PartSet(val parts: List<ArchivePart>, val missing: List<String>) {
    val complete: Boolean get() = missing.isEmpty() && parts.isNotEmpty()
}

/**
 * Finds the sibling parts of a split archive (.partN.rar, .rNN, .001, .z01, .7z.001) next to the part that was
 * given: in a URL pattern, an rclone folder or a local folder. Reports missing parts by name.
 */
internal interface PartLocator {
    fun locate(first: SegmentSource, name: String): PartSet
}

/** Registry of mappers; first whose [StreamMapper.canMap] accepts the header wins. Part B registers more. */
internal object StreamMappers {
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val mappers = ArrayList<StreamMapper>().apply {
        add(ZipStreamMapper)
        addAll(com.nuvio.app.features.archive.formats.libArchiveStreamMappers())
    }

    fun register(mapper: StreamMapper) {
        kotlinx.atomicfu.locks.synchronized(lock) {
            mappers.removeAll { it.format == mapper.format }
            mappers.add(mapper)
        }
    }

    fun forHeader(header: ByteArray): StreamMapper? = kotlinx.atomicfu.locks.synchronized(lock) {
        mappers.firstOrNull { it.canMap(header) }
    }

    /** Sniffs the probe's source by bytes and maps it; null when no mapper knows the format. */
    fun map(probe: StreamProbe): StreamMapResult? {
        val header = ByteArray(minOf(SNIFF_BYTES.toLong(), probe.source.length).toInt())
        var read = 0
        while (read < header.size) {
            val n = probe.source.readAt(read.toLong(), header, read, header.size - read)
            if (n <= 0) break
            read += n
        }
        return forHeader(header.copyOf(read))?.map(probe)
    }
}

/** Builds the virtual file of a zip entry: one segment, with a block layout for stored-block deflate. */
internal fun ZipEntryMapping.toVirtualFile(base: SegmentSource, name: String): VirtualFile? {
    val segment = when (this) {
        is ZipEntryMapping.Plain -> VirtualSegment(base, dataOffset, size)
        is ZipEntryMapping.StoredBlocks ->
            VirtualSegment(base, dataOffset, size, BlockLayout(blockLength, STORED_HEADER_BYTES))
        is ZipEntryMapping.Compressed -> return null
    }
    return VirtualFile(name, videoMimeType(name), listOf(segment))
}

private const val STORED_HEADER_BYTES = 5

/** Zip: one single-video entry, or the chosen one, when stored or stored-block deflate. */
internal object ZipStreamMapper : StreamMapper {
    override val format: ArchiveFormat = ArchiveFormat.Zip

    override fun canMap(header: ByteArray): Boolean = sniffContent(header) == ArchiveFormat.Zip

    override fun map(probe: StreamProbe): StreamMapResult {
        val peek = try {
            peekZip(probe.source)
        } catch (error: ArchiveFormatException) {
            return StreamMapResult.Refused(NotStreamable.Corrupt(error.message ?: "Corrupt zip"))
        }
        val record = if (probe.entryIndex != null) {
            peek.directory.entries.getOrNull(probe.entryIndex) ?: return StreamMapResult.Refused(NotStreamable.Corrupt("No such entry"))
        } else {
            val plan = peek.video ?: run {
                // singleVideoEntry (ContentSniffer.kt) drops an encrypted video, so a password zip has no plan: say
                // Encrypted so the password prompt opens, not "No single video".
                val only = peek.entries.filter { !it.isDirectory && isVideoFileName(it.name) }.singleOrNull()
                if (only != null && only.isEncrypted) return StreamMapResult.Refused(NotStreamable.Encrypted(needsPassword = true))
                return StreamMapResult.Refused(NotStreamable.Corrupt("No single video"))
            }
            peek.directory.entries[plan.entryIndex]
        }
        if (record.isEncrypted) return StreamMapResult.Refused(NotStreamable.Encrypted(needsPassword = true))
        val mapping = com.nuvio.app.features.archive.zip.detectEntryMapping(probe.source, record)
        val name = record.name.substringAfterLast('/')
        val file = mapping.toVirtualFile(probe.location, name)
            ?: return StreamMapResult.Refused(NotStreamable.Compressed)
        return StreamMapResult.Mapped(file)
    }
}
