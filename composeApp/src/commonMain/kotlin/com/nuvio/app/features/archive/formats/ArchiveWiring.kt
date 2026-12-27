package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveException
import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchiveOutput
import com.nuvio.app.features.archive.ArchivePasswordProvider
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.Crc32
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/*
 * What Part B asked the rest of the app to provide (PART-B.md, "Requests for Part A" 2, 5 and 6): scratch space for
 * nested archives, a downloader for the parts of a multi-part archive, and the checksum of a finished part.
 */

/** Scratch space in the app's private cache (ArchivePlatform.createScratchOutput); null when the disk has no room. */
internal object ArchiveScratchSpace : NestedScratch {
    override fun create(name: String, expectedSize: Long): ScratchFile? {
        val free = ArchivePlatform.scratchFreeBytes()
        if (free != null && expectedSize > 0 && free < expectedSize) return null
        return ArchivePlatform.createScratchOutput(name)?.let(::OutputScratchFile)
    }
}

/** A scratch output that can be read back: the output's own positional reads are the source. */
internal class OutputScratchFile(override val output: ArchiveOutput) : ScratchFile {
    override fun openSource(): ArchiveByteSource = object : ArchiveByteSource {
        override val length: Long get() = output.length
        override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int =
            output.readAt(offset, buffer, bufferOffset, count)

        override fun close() = Unit
    }

    override fun delete() = output.abort()
}

/** The extractor for inner archives: scratch space on disk, every registered format, one level at a time. */
internal fun nestedExtractor(password: ArchivePasswordProvider? = null, cancel: ArchiveCancel = ArchiveCancel.Never) =
    NestedExtractor(ArchiveScratchSpace, { source, pw -> ArchiveExtractors.open(source, pw) }, password, cancel)

/**
 * [VolumeFetcher] that copies part N from its URL into scratch space the first time the reader asks for it, and
 * deletes it when the reader moves on ([delete], called by [VolumeCleaner]). Idempotent: a part already on disk is
 * returned as is. [checksumOf] is the lambda a [VolumeCleaner] needs.
 */
internal class DownloadingVolumeFetcher(
    private val urls: List<String>,
    private val headers: Map<String, String> = emptyMap(),
    private val cancel: ArchiveCancel = ArchiveCancel.Never,
) : VolumeFetcher {
    private val lock = SynchronizedObject()
    private val onDisk = HashMap<Int, ScratchFile>()

    override fun fetch(index: Int, name: String): ArchiveByteSource {
        synchronized(lock) { onDisk[index] }?.let { return it.openSource() }
        val remote = ArchivePlatform.openRemoteSource(urls[index], headers)
            ?: throw ArchiveException("$name cannot be read by parts: the server does not honour Range")
        val scratch = try {
            ArchiveScratchSpace.create(name, remote.length) ?: throw ArchiveException("Not enough free space for $name")
        } catch (e: Throwable) {
            remote.close()
            throw e
        }
        try {
            val buffer = ByteArray(COPY_CHUNK)
            var at = 0L
            while (at < remote.length) {
                if (cancel.isCancelled()) throw ArchiveException("Cancelled")
                val n = remote.readAt(at, buffer, 0, minOf(buffer.size.toLong(), remote.length - at).toInt())
                if (n <= 0) throw ArchiveException("$name ended early at $at of ${remote.length} bytes")
                scratch.output.write(buffer, 0, n)
                at += n
            }
        } catch (e: Throwable) {
            scratch.delete()
            throw e
        } finally {
            remote.close()
        }
        synchronized(lock) { onDisk[index] = scratch }
        return scratch.openSource()
    }

    fun delete(index: Int) {
        synchronized(lock) { onDisk.remove(index) }?.delete()
    }

    /** CRC-32 (8 lowercase hex digits, as an .sfv writes it) or MD5 of the part on disk. */
    fun checksumOf(index: Int, kind: ChecksumKind): String {
        val file = synchronized(lock) { onDisk[index] } ?: throw ArchiveException("Part ${index + 1} is not on disk")
        val source = file.openSource()
        val crc = Crc32()
        val md5 = Md5()
        val buffer = ByteArray(COPY_CHUNK)
        var at = 0L
        while (at < source.length) {
            val n = source.readAt(at, buffer, 0, minOf(buffer.size.toLong(), source.length - at).toInt())
            if (n <= 0) break
            when (kind) {
                ChecksumKind.Crc32 -> crc.update(buffer, 0, n)
                ChecksumKind.Md5 -> md5.update(buffer, 0, n)
            }
            at += n
        }
        return when (kind) {
            ChecksumKind.Crc32 -> crc.value.toString(16).padStart(8, '0')
            ChecksumKind.Md5 -> md5.hexDigest()
        }
    }

    private companion object {
        const val COPY_CHUNK = 256 * 1024
    }
}

/** Sequential volumes over [urls]: download part N, read it, check it against [book], delete it, go on. [keepParts] defers the deletes to the end. */
internal fun sequentialVolumes(
    names: List<String>,
    urls: List<String>,
    headers: Map<String, String>,
    book: ChecksumBook,
    keepParts: Boolean,
    cancel: ArchiveCancel = ArchiveCancel.Never,
): Pair<SequentialVolumes, VolumeCleaner> {
    val fetcher = DownloadingVolumeFetcher(urls, headers, cancel)
    val cleaner = VolumeCleaner(book, fetcher::checksumOf, fetcher::delete, deleteEarly = !keepParts)
    return SequentialVolumes(names, fetcher, cleaner) to cleaner
}
