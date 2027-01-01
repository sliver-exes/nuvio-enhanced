package com.nuvio.app.features.downloads

/**
 * Which byte ranges of a file being downloaded are really on disk. A download that runs several
 * connections writes them in place, so the file holds zero-filled holes between the ranges and only
 * this set says what may be read. Ranges are `[start, end)`.
 */
internal class ByteCoverage private constructor(
    private val starts: LongArray,
    private val ends: LongArray,
) {
    /** Bytes that are on disk, whether or not they touch the start of the file. */
    val coveredBytes: Long get() = starts.indices.sumOf { ends[it] - starts[it] }

    /** How many bytes from [position] on are on disk without a hole; 0 when [position] itself is in a hole. */
    fun runFrom(position: Long): Long {
        for (i in starts.indices) {
            if (position < starts[i]) return 0L
            if (position < ends[i]) return ends[i] - position
        }
        return 0L
    }

    /** Where the first byte on disk at or after [position] is; null when nothing is on disk from there to the end. */
    fun nextStartAtOrAfter(position: Long): Long? {
        for (i in starts.indices) {
            if (position < ends[i]) return maxOf(position, starts[i])
        }
        return null
    }

    /** The end of the last range that finishes at or before [position]: where a connection writing towards it is now. */
    fun writeHeadBefore(position: Long): Long {
        var head = 0L
        for (i in starts.indices) if (ends[i] <= position) head = ends[i]
        return head
    }

    companion object {
        val EMPTY = ByteCoverage(LongArray(0), LongArray(0))

        /** The first [length] bytes, the shape of a download that runs one connection from byte 0. */
        fun prefix(length: Long): ByteCoverage = if (length <= 0L) EMPTY else ByteCoverage(longArrayOf(0L), longArrayOf(length))

        /** Sorts and merges [ranges], given as (start, endExclusive) pairs; empty and reversed ones are dropped. */
        fun of(ranges: List<Pair<Long, Long>>): ByteCoverage {
            val sorted = ranges.filter { it.second > it.first && it.first >= 0L }.sortedBy { it.first }
            if (sorted.isEmpty()) return EMPTY
            val starts = ArrayList<Long>()
            val ends = ArrayList<Long>()
            for ((start, end) in sorted) {
                if (ends.isNotEmpty() && start <= ends.last()) {
                    if (end > ends.last()) ends[ends.lastIndex] = end
                } else {
                    starts += start
                    ends += end
                }
            }
            return ByteCoverage(starts.toLongArray(), ends.toLongArray())
        }
    }
}

/** What a segmented run has on disk: everything before the plan's first byte, plus each segment's finished part. */
internal fun segmentCoverage(segments: List<DownloadSegment>, done: List<Long>): ByteCoverage {
    val from = segments.firstOrNull()?.start ?: return ByteCoverage.EMPTY
    val ranges = ArrayList<Pair<Long, Long>>()
    if (from > 0L) ranges += 0L to from
    for ((index, segment) in segments.withIndex()) {
        val finished = done.getOrElse(index) { 0L }.coerceIn(0L, segment.length)
        if (finished > 0L) ranges += segment.start to segment.start + finished
    }
    return ByteCoverage.of(ranges)
}
