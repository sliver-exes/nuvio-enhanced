package com.nuvio.app.features.downloads

import kotlinx.serialization.Serializable

/** Files at least this big are fetched in parallel segments when the server honours Range. */
internal const val SEGMENTED_MIN_TOTAL_BYTES = 50L * 1024 * 1024
/** Connections per file on a host that honours Range (was 4: a server that throttles each connection gives twice the speed with 8). */
internal const val SEGMENT_COUNT = 8 // fork:dl:segments
/** No part under this size (aria2 `--min-split-size`, default 20M, https://aria2.github.io/manual/en/html/aria2c.html). */
internal const val MIN_SEGMENT_BYTES = 20L * 1024 * 1024 // fork:dl:segments
/** The most connections one file may ever use; the default is [SEGMENT_COUNT]. */
internal const val SEGMENT_COUNT_MAX = 32 // fork:dl:segments

/** Bytes `[start, endInclusive]` of the file, fetched by one connection. */
@Serializable
internal data class DownloadSegment(val start: Long, val endInclusive: Long) {
    val length: Long get() = endInclusive - start + 1
}

/**
 * Splits `[from, total)` into at most [maxParts] near-equal segments, none under [minSegmentBytes].
 * Empty when the rest is too small to be worth more than one connection.
 */
internal fun planDownloadSegments(
    from: Long,
    total: Long,
    maxParts: Int = SEGMENT_COUNT,
    minSegmentBytes: Long = MIN_SEGMENT_BYTES,
): List<DownloadSegment> {
    val remaining = total - from
    if (from < 0L || remaining <= 0L) return emptyList()
    val parts = minOf(maxParts.toLong(), remaining / minSegmentBytes).toInt()
    if (parts < 2) return emptyList()
    val base = remaining / parts
    val extra = remaining % parts
    var cursor = from
    return List(parts) { index ->
        val size = base + if (index < extra) 1 else 0
        DownloadSegment(cursor, cursor + size - 1).also { cursor += size }
    }
}

/** First byte not yet contiguously written, given how many bytes of each segment are done. */
internal fun contiguousSegmentPrefix(segments: List<DownloadSegment>, done: LongArray, from: Long): Long {
    var prefix = from
    for ((index, segment) in segments.withIndex()) {
        prefix = segment.start + done[index]
        if (done[index] < segment.length) break
    }
    return prefix
}

