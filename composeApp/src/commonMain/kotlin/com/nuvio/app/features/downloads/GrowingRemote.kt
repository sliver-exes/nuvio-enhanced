package com.nuvio.app.features.downloads

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchivePlatform

/** Adapts a remote range source to the reader interface the growing-file players use. */
internal class RemoteGrowingReader(private val source: ArchiveByteSource) : GrowingFileReader {
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int =
        source.readAt(offset, buffer, bufferOffset, length)

    override fun close() = source.close()
}

/** Opens the download's source for range reads, or null when the server cannot serve them. */
internal fun remoteRangeOpener(url: String, headers: Map<String, String>): () -> GrowingFileReader? = {
    ArchivePlatform.openRemoteSource(url, headers)?.let(::RemoteGrowingReader)
}

/**
 * Play while downloading, one player connection's view of it: bytes that are on disk come from the
 * file, and a range that is not (a seek past the part that downloaded, a gap between segments, or a
 * paused download) is fetched from the source at that moment, so playback never waits for the download
 * to reach it. A player right behind a connection's write head waits for the download instead of
 * opening a second connection for bytes that are about to arrive.
 */
internal class GrowingRemoteReads(private val file: GrowingLocalFile) {
    private var reader: GrowingFileReader? = null
    private var failures = 0

    /**
     * Fills [buffer] with up to [wanted] bytes of [position] from the source. Returns 0 when the caller
     * should wait (the download is about to deliver them, or the source does not answer).
     */
    fun read(position: Long, running: Boolean, buffer: ByteArray, offset: Int, wanted: Int): Int {
        val open = file.openRemote ?: return 0
        val total = file.totalBytes ?: return 0
        if (failures >= MAX_FAILURES || position >= total) return 0
        val coverage = file.coverage?.invoke() ?: ByteCoverage.prefix(file.safeBytes())
        if (coverage.runFrom(position) > 0L) return 0
        if (running && position - coverage.writeHeadBefore(position) <= NEAR_WRITE_HEAD_BYTES) return 0
        val holeEnd = coverage.nextStartAtOrAfter(position) ?: total
        val count = minOf(wanted.toLong(), holeEnd - position).toInt()
        if (count <= 0) return 0
        StreamingPriority.playerReadsSource(file.downloadId) // fork:hotfix451
        return try {
            val source = reader ?: open()?.also { reader = it } ?: run { failures = MAX_FAILURES; return 0 }
            val read = source.readAt(position, buffer, offset, count)
            if (read > 0) failures = 0 else failures++
            read.coerceAtLeast(0)
        } catch (_: Exception) {
            failures++
            runCatching { reader?.close() }
            reader = null
            0
        }
    }

    fun close() {
        runCatching { reader?.close() }
        reader = null
    }

    companion object {
        /** A player this close behind a write head waits for the download to deliver the bytes. */
        const val NEAR_WRITE_HEAD_BYTES = 2L * 1024 * 1024
        const val MAX_FAILURES = 3
    }
}
