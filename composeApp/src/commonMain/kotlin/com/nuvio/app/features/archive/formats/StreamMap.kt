package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveEntry

/**
 * Hook for per-segment decoding (AES-CTR and AES-CBC are seekable). Part B ships no implementation: a mapper
 * that meets encrypted data answers [NotStreamableReason.Encrypted] instead. The proxy applies [transform] to the
 * bytes of a segment when one is set.
 */
internal interface SegmentTransform {
    val id: String

    /** Decodes [data] that sat at [positionInSegment] of the segment's stored bytes, in place. */
    fun transform(data: ByteArray, offset: Int, count: Int, positionInSegment: Long)
}

/** [length] bytes starting at [offset] of part [partIndex] (an index into the part list the map was built from). */
internal data class StreamSegment(
    val partIndex: Int,
    val offset: Long,
    val length: Long,
    val transform: SegmentTransform? = null,
)

/** One playable video as an ordered list of byte spans of the parts. The proxy serves Range requests from it. */
internal data class VirtualFileMap(
    val name: String,
    val size: Long,
    val segments: List<StreamSegment>,
    /** CRC-32 of the whole file when the archive states one (RAR and 7z do for unsplit data), for a check after download. */
    val crc32: Long? = null,
) {
    init {
        require(segments.sumOf { it.length } == size) { "Segments cover ${segments.sumOf { it.length }} bytes, not $size" }
    }

    /** The part of this file at [offset, offset+length) as segments, in terms of the same parts. */
    fun slice(offset: Long, length: Long): List<StreamSegment> {
        require(offset >= 0 && length >= 0 && offset + length <= size) { "Slice $offset+$length is outside $size" }
        val out = ArrayList<StreamSegment>()
        var skip = offset
        var left = length
        for (segment in segments) {
            if (left == 0L) break
            if (skip >= segment.length) {
                skip -= segment.length
                continue
            }
            val take = minOf(segment.length - skip, left)
            out += segment.copy(offset = segment.offset + skip, length = take)
            left -= take
            skip = 0
        }
        return out
    }
}

internal enum class NotStreamableReason {
    /** The data is compressed (rar m1-m5, 7z LZMA, a compressed tar): play while extracting instead. */
    Compressed,

    /** Solid compression: an entry cannot be decoded without the ones before it. */
    Solid,

    /** Encrypted. Header-encrypted archives hide even their names; see [NotStreamable.headersEncrypted]. */
    Encrypted,

    /** A part the video needs is not there; [NotStreamable.missingParts] names them. */
    MissingParts,

    Corrupt,

    /** A format or variant this mapper does not read. */
    Unsupported,
}

internal sealed interface StreamMapResult {
    class Mapped(val file: VirtualFileMap) : StreamMapResult

    class NotStreamable(
        val reason: NotStreamableReason,
        val detail: String? = null,
        val missingParts: List<String> = emptyList(),
        val headersEncrypted: Boolean = false,
    ) : StreamMapResult
}

/** One file of an archive and whether it can be played where it lies. */
internal class MappedEntry(val entry: ArchiveEntry, val result: StreamMapResult)

/** What a mapper found: every file with its mapping. [archiveLevel] is [NotStreamable] when not even the names could be read. */
internal sealed interface ArchiveMapping {
    class Entries(val entries: List<MappedEntry>) : ArchiveMapping {
        /** The video [NestedArchives.bestVideo] would pick, with its mapping. */
        fun bestVideo(): MappedEntry? {
            val best = NestedArchives.bestVideo(entries.map { it.entry }) ?: return null
            return entries.first { it.entry.index == best.index }
        }
    }

    class Unreadable(val result: StreamMapResult.NotStreamable) : ArchiveMapping
}

/** A part of a set: its name and a source that reads it (HTTP Range, local file, SAF). */
internal class MapPart(val name: String, val source: ArchiveByteSource) {
    val size: Long get() = source.length
}

/** Reads headers only (a few Range reads per part) and builds maps. Pure Kotlin on [ArchiveByteSource]. */
internal interface StreamMapper {
    fun map(parts: List<MapPart>): ArchiveMapping
}

/** Turns a position of the parts laid end to end into segments of the parts. */
internal fun segmentsOfConcatenation(partSizes: List<Long>, offset: Long, length: Long): List<StreamSegment> {
    val out = ArrayList<StreamSegment>()
    var start = 0L
    var left = length
    var at = offset
    for ((index, size) in partSizes.withIndex()) {
        if (left == 0L) break
        val end = start + size
        if (at < end) {
            val local = at - start
            val take = minOf(size - local, left)
            out += StreamSegment(index, local, take)
            at += take
            left -= take
        }
        start = end
    }
    require(left == 0L) { "Range $offset+$length runs past the parts" }
    return out
}

/**
 * A mapped file read as one source (for nesting: a stored archive inside a stored archive). [partSources] are
 * the sources the map's part indexes refer to. Transforms are not applied: a nested archive behind a transform
 * is not offered a Virtual source.
 */
internal class VirtualByteSource(
    private val map: VirtualFileMap,
    private val partSources: List<ArchiveByteSource>,
) : ArchiveByteSource {
    private val starts = LongArray(map.segments.size).also { out ->
        var total = 0L
        map.segments.forEachIndexed { i, s -> out[i] = total; total += s.length }
    }

    override val length: Long get() = map.size

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (count == 0) return 0
        if (offset < 0 || offset >= map.size) return -1
        val index = starts.indexOfLast { it <= offset }
        val segment = map.segments[index]
        val local = offset - starts[index]
        val room = minOf(count.toLong(), segment.length - local).toInt()
        return partSources[segment.partIndex].readAt(segment.offset + local, buffer, bufferOffset, room)
    }

    override fun close() = Unit
}

/** Lets a mapper turn a parse failure into [NotStreamableReason.Corrupt] without sprinkling try blocks. */
internal class MapFailure(val result: StreamMapResult.NotStreamable) : Exception(result.detail)

internal fun fail(reason: NotStreamableReason, detail: String, missing: List<String> = emptyList(), headersEncrypted: Boolean = false): Nothing =
    throw MapFailure(StreamMapResult.NotStreamable(reason, detail, missing, headersEncrypted))

/** Reads exactly [count] bytes at [offset] or fails as corrupt. */
internal fun ArchiveByteSource.readFully(offset: Long, count: Int): ByteArray {
    val out = ByteArray(count)
    var done = 0
    while (done < count) {
        val n = readAt(offset + done, out, done, count - done)
        if (n <= 0) fail(NotStreamableReason.Corrupt, "Archive ends at ${offset + done}, ${count - done} bytes short")
        done += n
    }
    return out
}

internal inline fun guardedMapping(block: () -> ArchiveMapping): ArchiveMapping = try {
    block()
} catch (e: MapFailure) {
    ArchiveMapping.Unreadable(e.result)
}

/** Little-endian reads on a byte array. */
internal fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xff
internal fun ByteArray.u16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)
internal fun ByteArray.u32(at: Int): Long = (u16(at).toLong()) or (u16(at + 2).toLong() shl 16)
internal fun ByteArray.u64(at: Int): Long = u32(at) or (u32(at + 4) shl 32)
