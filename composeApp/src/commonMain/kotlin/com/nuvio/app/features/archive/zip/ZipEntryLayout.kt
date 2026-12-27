package com.nuvio.app.features.archive.zip

import com.nuvio.app.features.archive.ArchiveByteSource
import kotlinx.serialization.Serializable

/** Size of a deflate stored-block header: 1 byte (BFINAL, BTYPE) + LEN (2) + NLEN (2), RFC 1951 section 3.2.4. */
internal const val STORED_BLOCK_HEADER = 5

/**
 * How the bytes of one entry's data can be mapped to the entry's uncompressed bytes without decoding.
 * - [Plain]: method 0, uncompressed byte r is archive byte dataOffset + r.
 * - [StoredBlocks]: method 8 whose deflate stream is only stored blocks of one size (what a "level 0" zip
 *   writer produces). Block i holds raw bytes [i*blockLength, ...) behind a 5-byte header, so
 *   r maps to dataOffset + (r / blockLength) * (blockLength + 5) + 5 + r % blockLength (RFC 1951 3.2.4).
 * - [Compressed]: anything else; only sequential decoding works.
 */
@Serializable
internal sealed interface ZipEntryMapping {
    @Serializable
    data class Plain(val dataOffset: Long, val size: Long) : ZipEntryMapping

    @Serializable
    data class StoredBlocks(
        val dataOffset: Long,
        val blockLength: Int,
        val size: Long,
        val compressedSize: Long,
    ) : ZipEntryMapping

    @Serializable
    data class Compressed(val dataOffset: Long, val compressedSize: Long, val size: Long) : ZipEntryMapping
}

/** Whether uncompressed bytes can be fetched by offset. */
internal val ZipEntryMapping.isRandomAccess: Boolean
    get() = this !is ZipEntryMapping.Compressed

internal val ZipEntryMapping.size: Long
    get() = when (this) {
        is ZipEntryMapping.Plain -> size
        is ZipEntryMapping.StoredBlocks -> size
        is ZipEntryMapping.Compressed -> size
    }

internal val ZipEntryMapping.dataOffset: Long
    get() = when (this) {
        is ZipEntryMapping.Plain -> dataOffset
        is ZipEntryMapping.StoredBlocks -> dataOffset
        is ZipEntryMapping.Compressed -> dataOffset
    }

/** Archive byte holding uncompressed byte [raw]. Only for random-access mappings. */
internal fun ZipEntryMapping.archiveOffsetOf(raw: Long): Long = when (this) {
    is ZipEntryMapping.Plain -> dataOffset + raw
    is ZipEntryMapping.StoredBlocks -> dataOffset + (raw / blockLength) * (blockLength + STORED_BLOCK_HEADER) +
        STORED_BLOCK_HEADER + raw % blockLength
    is ZipEntryMapping.Compressed -> throw IllegalStateException("Compressed entries have no direct mapping")
}

/**
 * Longest run of uncompressed bytes starting at [raw] that sit contiguously in the archive: up to the end of
 * the block for [ZipEntryMapping.StoredBlocks], to the end of the entry for [ZipEntryMapping.Plain].
 */
internal fun ZipEntryMapping.contiguousRawBytes(raw: Long): Long = when (this) {
    is ZipEntryMapping.Plain -> size - raw
    is ZipEntryMapping.StoredBlocks -> minOf(blockLength - raw % blockLength, size - raw)
    is ZipEntryMapping.Compressed -> throw IllegalStateException("Compressed entries have no direct mapping")
}

/** First archive byte after the entry's data. */
internal fun ZipEntryMapping.archiveEnd(): Long = when (this) {
    is ZipEntryMapping.Plain -> dataOffset + size
    is ZipEntryMapping.StoredBlocks -> dataOffset + compressedSize
    is ZipEntryMapping.Compressed -> dataOffset + compressedSize
}

/**
 * Archive range `[start, endExclusive)` that carries uncompressed bytes `[rawStart, rawEndExclusive)`.
 * For blocks the range starts at the header of the first block touched, so a decoder can begin on a block boundary.
 */
internal fun ZipEntryMapping.archiveRangeForRaw(rawStart: Long, rawEndExclusive: Long): LongRange = when (this) {
    is ZipEntryMapping.Plain -> (dataOffset + rawStart)..(dataOffset + rawEndExclusive - 1)
    is ZipEntryMapping.StoredBlocks -> {
        val firstBlock = rawStart / blockLength
        val lastBlock = (rawEndExclusive - 1) / blockLength
        val stride = (blockLength + STORED_BLOCK_HEADER).toLong()
        val start = dataOffset + firstBlock * stride
        val lastBlockRaw = minOf(blockLength.toLong(), size - lastBlock * blockLength)
        val end = dataOffset + lastBlock * stride + STORED_BLOCK_HEADER + lastBlockRaw - 1
        start..end
    }
    is ZipEntryMapping.Compressed -> throw IllegalStateException("Compressed entries have no direct mapping")
}

/** Block-aligned uncompressed offset at or below [raw]; where a resumed stored-block run restarts. */
internal fun ZipEntryMapping.resumePointFor(raw: Long): Long = when (this) {
    is ZipEntryMapping.Plain -> raw
    is ZipEntryMapping.StoredBlocks -> (raw / blockLength) * blockLength
    is ZipEntryMapping.Compressed -> 0L
}

/**
 * Works out the mapping of [entry] by looking at its local header and, for method 8, at a few stored-block
 * headers. Never reads more than a few hundred bytes. A wrong guess is impossible to miss later: the
 * entry CRC is checked at the end of every extraction.
 */
internal fun detectEntryMapping(source: ArchiveByteSource, entry: ZipEntryRecord): ZipEntryMapping {
    val dataOffset = locateEntryData(source, entry)
    val size = entry.uncompressedSize
    return when {
        entry.isEncrypted -> ZipEntryMapping.Compressed(dataOffset, entry.compressedSize, size)
        entry.method == ZIP_METHOD_STORED -> ZipEntryMapping.Plain(dataOffset, size)
        entry.method == ZIP_METHOD_DEFLATE -> detectStoredBlocks(source, dataOffset, entry.compressedSize, size)
            ?: ZipEntryMapping.Compressed(dataOffset, entry.compressedSize, size)
        else -> ZipEntryMapping.Compressed(dataOffset, entry.compressedSize, size)
    }
}

/**
 * Stored-block layout test: the first header gives the block length L (BTYPE 00, LEN, NLEN = ~LEN); then
 * compressedSize must equal size + 5 * ceil(size / L) exactly, and headers sampled at the quarter points and
 * the last block must be the expected stored ones (BFINAL only on the last).
 */
internal fun detectStoredBlocks(
    source: ArchiveByteSource,
    dataOffset: Long,
    compressedSize: Long,
    size: Long,
): ZipEntryMapping.StoredBlocks? {
    if (size <= 0L || compressedSize <= size) return null
    val first = readHeader(source, dataOffset) ?: return null
    val blockLength = first.length
    if (blockLength <= 0) return null
    val blocks = (size + blockLength - 1) / blockLength
    if (compressedSize != size + blocks * STORED_BLOCK_HEADER) return null
    val stride = (blockLength + STORED_BLOCK_HEADER).toLong()
    val last = blocks - 1
    val sampled = linkedSetOf(0L, last, last / 4, last / 2, last * 3 / 4)
    for (index in sampled) {
        val header = readHeader(source, dataOffset + index * stride) ?: return null
        val isLast = index == last
        val expectedLength = if (isLast) (size - index * blockLength).toInt() else blockLength
        if (header.final != isLast || header.length != expectedLength) return null
    }
    return ZipEntryMapping.StoredBlocks(dataOffset, blockLength, size, compressedSize)
}

private class StoredHeader(val final: Boolean, val length: Int)

/** A stored-block header at [offset], or null when the bytes there are not one. */
private fun readHeader(source: ArchiveByteSource, offset: Long): StoredHeader? {
    val bytes = try {
        readFully(source, offset, STORED_BLOCK_HEADER)
    } catch (_: Exception) {
        return null
    }
    val first = bytes[0].toInt() and 0xFF
    // Bit 0 BFINAL, bits 1-2 BTYPE; BTYPE 00 is a stored block and the rest of the byte is padding.
    if (first and 0x06 != 0) return null
    val length = u16(bytes, 1)
    val complement = u16(bytes, 3)
    if (length != complement.inv() and 0xFFFF) return null
    return StoredHeader(final = first and 1 == 1, length = length)
}
