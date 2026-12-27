package com.nuvio.app.features.archive

import com.nuvio.app.features.downloads.growingServerSleep
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

/**
 * An [ArchiveOutput] that can be read while it is written: the decoder appends, the loopback proxy reads. A read
 * past the written end waits for the decoder (so a seek ahead of the decoder blocks until it gets there).
 */
internal class GrowingArchiveOutput(
    private val inner: ArchiveOutput,
    override val expectedLength: Long,
) : ArchiveOutput, GrowingFile {
    private val lock = SynchronizedObject()

    @Volatile
    private var writtenBytes = inner.length

    @Volatile
    private var finished = false

    @Volatile
    private var closed = false

    override val written: Long get() = writtenBytes
    override val done: Boolean get() = finished || closed
    override val length: Long get() = inner.length

    override fun write(buffer: ByteArray, offset: Int, count: Int) {
        synchronized(lock) {
            inner.write(buffer, offset, count)
            writtenBytes = inner.length
        }
    }

    override fun truncate(size: Long) {
        synchronized(lock) {
            inner.truncate(size)
            writtenBytes = inner.length
        }
    }

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int =
        synchronized(lock) { inner.readAt(offset, buffer, bufferOffset, count) }

    override fun readAtWaiting(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        while (true) {
            val available = writtenBytes
            if (offset < available) {
                return readAt(offset, buffer, bufferOffset, minOf(count.toLong(), available - offset).toInt())
            }
            if (done) return -1
            growingServerSleep(WAIT_STEP_MS)
        }
    }

    /** The decoder is done (successfully or not): waiting readers get what exists, then the end. */
    fun finish() {
        finished = true
    }

    /** The player went away: waiting readers return at once. */
    fun close() {
        closed = true
    }

    /** Never commits: the output is a scratch copy for playback, removed with [abort] when the player closes. */
    override fun commit(): String = throw UnsupportedOperationException("Play-while-extracting output is scratch")

    override fun abort() {
        closed = true
        inner.abort()
    }

    private companion object {
        const val WAIT_STEP_MS = 25L
    }
}

/**
 * Plays an entry that cannot be read in place (compressed): the decoder writes a scratch video next to the
 * archive while the player reads it through the loopback proxy. Play starts once [PRELOAD_BYTES] are decoded;
 * a seek past the decoded end waits. Closing the player cancels the decoder and deletes the scratch file.
 */
internal object ArchivePlayWhileExtracting {
    private const val PRELOAD_BYTES = 8L * 1024 * 1024
    private const val PRELOAD_TIMEOUT_MS = 90_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Blocks while the first bytes decode; returns the loopback URL, or null when nothing could be started
     * (no extractor, unreadable archive, no space for the scratch file, decode failed early).
     * [createOutput] makes the scratch file for the given name (next to a local archive, or in the cache for a
     * remote one) and [freeBytes] says how much room is there. The archive may be local or a Range-streamed URL.
     */
    fun start(
        entryIndex: Int?,
        openArchive: () -> ArchiveByteSource?,
        createOutput: (String) -> ArchiveOutput?,
        freeBytes: () -> Long?,
        password: ArchivePasswordProvider? = null,
    ): String? {
        val source = openArchive() ?: return null
        val session = runCatching { ArchiveExtractors.open(source, password) }.getOrNull()
        if (session == null) {
            source.close()
            return null
        }
        val entry = entryIndex?.let { i -> session.listing.entries.getOrNull(i) }
            ?: singleVideoEntry(session.listing.entries)
        if (entry == null || entry.isDirectory || entry.uncompressedSize <= 0L) {
            session.close()
            return null
        }
        val name = entry.path.substringAfterLast('/')
        if (checkExtractSpace(entry.uncompressedSize, freeBytes()) is SpaceVerdict.Short) {
            session.close()
            return null
        }
        val raw = createOutput(name)
        if (raw == null) {
            session.close()
            return null
        }
        val growing = GrowingArchiveOutput(raw, entry.uncompressedSize)
        val state = SynchronizedObject()
        var jobEnded = false
        var playerClosed = false
        var cleaned = false
        val cancelled = CancelFlag()

        fun cleanupLocked(): Boolean {
            if (cleaned || !jobEnded || !playerClosed) return false
            cleaned = true
            return true
        }

        fun cleanup() {
            runCatching { growing.abort() }
            runCatching { session.close() }
        }

        scope.launch {
            try {
                session.extract(entry, growing, ArchiveCancel { cancelled.value })
            } catch (_: Throwable) {
                // A failed decode ends the file early; the reader sees the end of data.
            } finally {
                growing.finish()
                val doIt = synchronized(state) { jobEnded = true; cleanupLocked() }
                if (doIt) cleanup()
            }
        }

        val deadline = PRELOAD_TIMEOUT_MS / 25
        var waited = 0L
        val need = minOf(PRELOAD_BYTES, entry.uncompressedSize)
        while (growing.written < need && !growing.done && waited < deadline) {
            growingServerSleep(25)
            waited++
        }
        val file = VirtualFile(name, videoMimeType(name), listOf(VirtualSegment(SegmentSource.Growing(growing), 0L, entry.uncompressedSize)))
        val url = if (growing.written >= need) {
            ArchiveServers.serve(file) {
                cancelled.value = true
                growing.close()
                val doIt = synchronized(state) { playerClosed = true; cleanupLocked() }
                if (doIt) cleanup()
            }
        } else {
            null
        }
        if (url == null) {
            cancelled.value = true
            growing.close()
            val doIt = synchronized(state) { playerClosed = true; cleanupLocked() }
            if (doIt) cleanup()
        }
        return url
    }

    private class CancelFlag {
        @Volatile
        var value = false
    }
}
