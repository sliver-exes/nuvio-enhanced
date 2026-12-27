package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipEntryMapping

/** A span of the unpacked video, `[start, endExclusive)`, fetched by one connection. */
internal data class RawSegment(val start: Long, val endExclusive: Long) {
    val length: Long get() = endExclusive - start
}

/**
 * Splits the unpacked bytes `[fromRaw, total)` into at most [maxParts] near-equal spans, none shorter than
 * [minSegmentBytes], with every inner boundary on a stored-block boundary so each span starts at a block
 * header. [fromRaw] must itself be a resume point. Empty when the rest is not worth more than one connection.
 */
internal fun planEntrySegments(
    mapping: ZipEntryMapping,
    fromRaw: Long,
    total: Long,
    maxParts: Int,
    minSegmentBytes: Long,
): List<RawSegment> {
    val remaining = total - fromRaw
    if (fromRaw < 0L || remaining <= 0L || mapping is ZipEntryMapping.Compressed) return emptyList()
    val parts = minOf(maxParts.toLong(), remaining / minSegmentBytes).toInt()
    if (parts < 2) return emptyList()
    val unit = if (mapping is ZipEntryMapping.StoredBlocks) mapping.blockLength.toLong() else 1L
    // Round the span up to whole blocks so the cut points sit on block boundaries.
    val span = ((remaining + parts - 1) / parts + unit - 1) / unit * unit
    val segments = ArrayList<RawSegment>()
    var cursor = fromRaw
    while (cursor < total) {
        val end = minOf(total, cursor + span)
        segments += RawSegment(cursor, end)
        cursor = end
    }
    return segments
}

/** First byte not yet contiguously written, given how many bytes of each span are done. */
internal fun contiguousRawPrefix(segments: List<RawSegment>, done: LongArray, fromRaw: Long): Long {
    var prefix = fromRaw
    for ((index, segment) in segments.withIndex()) {
        prefix = segment.start + done[index]
        if (done[index] < segment.length) break
    }
    return prefix
}
