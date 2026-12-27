package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveException
import com.nuvio.app.features.archive.ArchiveFormat

/** Blocks the calling worker thread (never the main thread) for [millis]. */
internal expect fun sleepMillis(millis: Long)

/** The parts of one archive set, in reading order, as the native reader sees them. */
internal interface ArchiveVolumes {
    val count: Int

    fun name(index: Int): String

    /** Blocks until volume [index] is complete on disk (downloading it if needed) and returns it. */
    fun open(index: Int): ArchiveByteSource

    /** The reader is done with volume [index]; it may be verified and deleted. Called in order. */
    fun finished(index: Int)

    /**
     * True while deleting a finished part would be unsafe (a password is not proven yet, so a wrong one could
     * still force a second read). Finished parts are then kept until the hold ends.
     */
    fun hold(held: Boolean) = Unit
}

/** A set of one: a plain archive file. */
internal class SingleVolume(private val source: ArchiveByteSource, private val label: String) : ArchiveVolumes {
    override val count: Int get() = 1
    override fun name(index: Int): String = label
    override fun open(index: Int): ArchiveByteSource = source
    override fun finished(index: Int) = Unit
}

/** The first part only. Used to list or probe a multi-part archive without fetching the rest. */
internal class FirstVolumeOnly(private val all: ArchiveVolumes) : ArchiveVolumes {
    override val count: Int get() = 1
    override fun name(index: Int): String = all.name(index)
    override fun open(index: Int): ArchiveByteSource = all.open(index)
    override fun finished(index: Int) = Unit
}

/** Fetches a part: returns once it is fully on disk. Implemented by the download layer. */
internal fun interface VolumeFetcher {
    /** Must be idempotent: a part already on disk is returned as is (the probe and the extraction pass both ask). */
    fun fetch(index: Int, name: String): ArchiveByteSource
}

/**
 * Part N is downloaded when the reader first asks for it, and verified and deleted when the reader moves on:
 * the flow "download part, extract, verify, delete, next". Space needed is one part plus the output.
 */
internal class SequentialVolumes(
    private val names: List<String>,
    private val fetcher: VolumeFetcher,
    private val cleaner: VolumeCleaner,
) : ArchiveVolumes {
    override val count: Int get() = names.size
    override fun name(index: Int): String = names[index]

    override fun open(index: Int): ArchiveByteSource = fetcher.fetch(index, names[index])

    override fun finished(index: Int) = cleaner.consumed(index, names[index])

    override fun hold(held: Boolean) = cleaner.hold(held)
}

/**
 * Checks a finished part against the release's `.sfv`/`.md5` (when it lists the part) and deletes it.
 * A part that fails its check is kept and reported through [firstFailure], so the user can fetch it again.
 */
internal class VolumeCleaner(
    private val book: ChecksumBook,
    /** Computes the checksums of a finished part; [kind] says which one the book wants. */
    private val checksum: (index: Int, kind: ChecksumKind) -> String,
    private val delete: (index: Int) -> Unit,
    /** False keeps every part until [finishAll], for users who want the archive kept on failure. */
    private val deleteEarly: Boolean = true,
) {
    private val pendingDelete = ArrayList<Int>()
    private var held = false

    var firstFailure: ChecksumVerdict.Mismatch? = null
        private set

    var failedPart: String? = null
        private set

    fun consumed(index: Int, name: String) {
        val entry = book.expectedFor(name)
        if (entry != null) {
            val actual = checksum(index, entry.kind)
            if (actual != entry.hex) {
                if (firstFailure == null) {
                    firstFailure = ChecksumVerdict.Mismatch(entry.hex, actual)
                    failedPart = name
                }
                throw ArchiveException("Part $name does not match its checksum file")
            }
        }
        if (deleteEarly && !held) delete(index) else pendingDelete.add(index)
    }

    /** While held, finished parts are queued instead of deleted; releasing deletes the queue if [deleteEarly]. */
    fun hold(held: Boolean) {
        this.held = held
        if (!held && deleteEarly) finishAll()
    }

    /** The whole extraction succeeded: removes what [deleteEarly] = false held back. */
    fun finishAll() {
        pendingDelete.forEach(delete)
        pendingDelete.clear()
    }
}

/** Several raw slices (`.7z.001`, `.002`) read as one file. All slices must exist before reading. */
internal class ConcatByteSource(private val parts: List<ArchiveByteSource>) : ArchiveByteSource {
    private val starts: LongArray
    override val length: Long

    init {
        var total = 0L
        starts = LongArray(parts.size) { i -> total.also { total += parts[i].length } }
        length = total
    }

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset < 0 || offset >= length || count == 0) return if (count == 0) 0 else -1
        var index = starts.indexOfLast { it <= offset }
        // A zero-length slice shares its start with the next one: step over it.
        while (index < parts.size - 1 && starts[index] + parts[index].length <= offset) index++
        val local = offset - starts[index]
        val room = (parts[index].length - local).coerceAtMost(count.toLong()).toInt()
        return parts[index].readAt(local, buffer, bufferOffset, room)
    }

    override fun close() = parts.forEach { it.close() }
}

/**
 * A file that is still downloading, read as if complete. A read waits until bytes at its offset exist.
 * Lets the forward readers (tar and compressed tars, rar) extract while the rest is on its way.
 * [length] is the final size from the response headers; [availableBytes] is how much is on disk now.
 */
internal class GrowingByteSource(
    private val inner: ArchiveByteSource,
    override val length: Long,
    private val availableBytes: () -> Long,
    private val cancel: ArchiveCancel = ArchiveCancel.Never,
    private val pollMillis: Long = 100,
    private val sleep: (Long) -> Unit = ::sleepMillis,
    /** Gives up when no new byte arrives for this long, so a dead download does not hold the extractor forever. */
    private val stallMillis: Long = 120_000,
) : ArchiveByteSource {
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= length) return -1
        if (count == 0) return 0
        var available = availableBytes()
        var waited = 0L
        while (available <= offset) {
            if (cancel.isCancelled()) throw ArchiveException("Cancelled")
            if (waited >= stallMillis) throw ArchiveException("The download stalled before byte $offset")
            sleep(pollMillis)
            waited += pollMillis
            val now = availableBytes()
            if (now > available) waited = 0
            available = now
        }
        val room = minOf(count.toLong(), available - offset, length - offset).toInt()
        return inner.readAt(offset, buffer, bufferOffset, room)
    }

    override fun close() = inner.close()
}

/** Which formats a forward reader can work through while the download is still running. */
internal object StreamingPolicy {
    /**
     * Tar and compressed tars read strictly forward. The RAR readers only consume forward during a read
     * (libarchive 3.8.12 archive_read_support_format_rar.c and _rar5.c; `seek_data` is an optional extra,
     * and rar5 says "We're a streaming unpacker"). 7z calls `__archive_read_seek`
     * (archive_read_support_format_7zip.c:5125) and keeps its header at the end of the file, so it needs
     * the whole file first. Zip belongs to Part A's reader.
     */
    fun canExtractWhileDownloading(format: ArchiveFormat): Boolean = when (format) {
        ArchiveFormat.Tar,
        ArchiveFormat.Gzip,
        ArchiveFormat.Xz,
        ArchiveFormat.Zstd,
        ArchiveFormat.Bzip2,
        ArchiveFormat.Rar4,
        ArchiveFormat.Rar5,
        -> true
        else -> false
    }
}
