package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveException
import com.nuvio.app.features.archive.ArchiveExtractor
import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.ArchiveFormatException
import com.nuvio.app.features.archive.ArchiveListing
import com.nuvio.app.features.archive.ArchiveOutput
import com.nuvio.app.features.archive.ArchivePasswordProvider
import com.nuvio.app.features.archive.ArchiveSession
import com.nuvio.app.features.archive.ExtractProgress
import com.nuvio.app.features.archive.ExtractResult

/** The libarchive readers (rar4, rar5, 7z, tar and compressed tars). Cheap: loads no native code. [ArchiveExtractors] starts with them. */
internal fun libArchiveExtractors(): List<ArchiveExtractor> = listOf(
    ArchiveFormat.Rar4, ArchiveFormat.Rar5, ArchiveFormat.SevenZip, ArchiveFormat.Tar,
    ArchiveFormat.Gzip, ArchiveFormat.Xz, ArchiveFormat.Zstd, ArchiveFormat.Bzip2,
).map(::LibArchiveExtractor)

/** Registers them again (a test that replaced one). */
internal fun registerLibArchiveExtractors() {
    libArchiveExtractors().forEach { ArchiveExtractors.register(it) }
}

/** What the forward pass does with one entry: [output] gets the bytes, null skips it. */
internal fun interface EntryPlanner {
    fun plan(entry: ArchiveEntry): ArchiveOutput?
}

/** One [ArchiveExtractor] per format, all reading through the platform's libarchive. */
internal class LibArchiveExtractor(override val format: ArchiveFormat) : ArchiveExtractor {
    override fun canRead(header: ByteArray): Boolean = ArchiveMagic.detect(header) == format

    override fun open(source: ArchiveByteSource, password: ArchivePasswordProvider?): ArchiveSession =
        openVolumes(SingleVolume(source, "archive"), password, "archive", ArchiveCancel.Never)

    /**
     * Opens a (possibly multi-part) archive. Reads the first header to prove the format, then closes the native
     * handle; listing and extraction start their own pass. [archiveName] is shown in password prompts.
     */
    fun openVolumes(
        volumes: ArchiveVolumes,
        password: ArchivePasswordProvider?,
        archiveName: String,
        cancel: ArchiveCancel,
    ): LibArchiveSession {
        val tracker = PasswordTracker(password, archiveName)
        val first = if (volumes.count > 1) FirstVolumeOnly(volumes) else volumes
        val probe = try {
            NativeLibArchive.open(first, tracker, cancel, consume = false)
        } catch (e: ArchiveException) {
            throw if (tracker.wasAsked) PasswordNeededException(tracker.refused || tracker.attempts > 1, e) else e
        }
        try {
            probe.nextEntry()
        } catch (e: ArchiveException) {
            if (tracker.wasAsked) throw PasswordNeededException(tracker.refused || tracker.attempts > 1, e)
            throw ArchiveFormatException(e.message ?: "Not a readable $format archive")
        } finally {
            probe.close()
        }
        return LibArchiveSession(format, volumes, password, archiveName, cancel)
    }
}

/** The archive (or its headers) is encrypted and no working password was supplied. */
internal class PasswordNeededException(val wrongPassword: Boolean, cause: Throwable? = null) :
    ArchiveException("Password required", cause)

internal class LibArchiveSession(
    private val format: ArchiveFormat,
    private val volumes: ArchiveVolumes,
    private val password: ArchivePasswordProvider?,
    private val archiveName: String,
    private val cancel: ArchiveCancel,
) : ArchiveSession {
    /** Tar has no checksums; the rar and 7z readers check them at the end of each entry. */
    private val hasChecksums = format == ArchiveFormat.Rar4 || format == ArchiveFormat.Rar5 || format == ArchiveFormat.SevenZip

    /** Full listing: one pass over every header. For a compressed tar that decodes the whole file, so ask late. */
    override val listing: ArchiveListing by lazy { buildListing() }

    override fun close() = Unit

    private fun buildListing(): ArchiveListing {
        val view = if (volumes.count > 1) FirstVolumeOnly(volumes) else volumes
        val native = NativeLibArchive.open(view, PasswordTracker(password, archiveName), cancel, consume = false)
        val entries = ArrayList<ArchiveEntry>()
        var truncated = false
        try {
            var index = 0
            while (true) {
                val header = try {
                    native.nextEntry()
                } catch (e: ArchiveException) {
                    // A multi-part set listed from its first part ends inside an entry that continues in the next part.
                    if (entries.isEmpty() || volumes.count == 1) throw e
                    truncated = true
                    null
                } ?: break
                toEntry(index++, header)?.let(entries::add)
            }
        } finally {
            native.close()
        }
        return ArchiveListing(
            format = format,
            entries = entries,
            solid = format == ArchiveFormat.SevenZip || format == ArchiveFormat.Rar4 || format == ArchiveFormat.Rar5,
            randomAccess = false,
            comment = if (truncated) "Listing from the first part only" else null,
        )
    }

    /** Extracts one entry by index: a new forward pass that skips the entries before it. */
    override fun extract(
        entry: ArchiveEntry,
        output: ArchiveOutput,
        cancel: ArchiveCancel,
        onProgress: (ExtractProgress) -> Unit,
    ): ExtractResult {
        val results = extractForward(
            planner = { if (it.index == entry.index) output else null },
            cancel = cancel,
            onProgress = onProgress,
            stopAfterFirst = true,
        )
        return results[entry.index] ?: results[-1] ?: ExtractResult.Failed("Entry ${entry.path} was not found in the archive")
    }

    /**
     * One pass from the start: [planner] picks the entries to write as their headers arrive, so the whole
     * archive is read once and can be consumed while it is still downloading. Returns a result per
     * extracted entry index. Stops at the first non-success. Outputs are never committed or aborted here.
     */
    fun extractForward(
        planner: EntryPlanner,
        cancel: ArchiveCancel = this.cancel,
        onProgress: (ExtractProgress) -> Unit = {},
        stopAfterFirst: Boolean = false,
    ): Map<Int, ExtractResult> {
        val tracker = PasswordTracker(password, archiveName)
        val results = LinkedHashMap<Int, ExtractResult>()
        val native = try {
            NativeLibArchive.open(volumes, tracker, cancel, consume = true)
        } catch (e: ArchiveException) {
            results[-1] = failure(e, null, tracker)
            return results
        }
        var provenPassword = false
        var heldVolumes = false
        try {
            var index = 0
            val buffer = ByteArray(CHUNK)
            while (true) {
                if (cancel.isCancelled()) {
                    results[index] = ExtractResult.Cancelled
                    return results
                }
                val header = try {
                    native.nextEntry()
                } catch (e: ArchiveException) {
                    results[index] = failure(e, null, tracker)
                    return results
                } ?: break
                val entry = toEntry(index, header)
                val output = entry?.let { planner.plan(it) }
                if (entry == null || output == null) {
                    index++
                    continue
                }
                if (header.isEncrypted && !provenPassword && !heldVolumes) {
                    // The password is only proven when this entry's checksum passes: keep finished parts until then.
                    volumes.hold(true)
                    heldVolumes = true
                }
                val result = copyEntry(native, entry, output, buffer, cancel, tracker, onProgress)
                results[index] = result
                if (result is ExtractResult.Success && header.isEncrypted) {
                    provenPassword = true
                    if (heldVolumes) {
                        volumes.hold(false)
                        heldVolumes = false
                    }
                }
                if (result !is ExtractResult.Success || stopAfterFirst) return results
                index++
            }
        } finally {
            native.close()
        }
        return results
    }

    private fun copyEntry(
        native: NativeArchive,
        entry: ArchiveEntry,
        output: ArchiveOutput,
        buffer: ByteArray,
        cancel: ArchiveCancel,
        tracker: PasswordTracker,
        onProgress: (ExtractProgress) -> Unit,
    ): ExtractResult {
        if (output.length > 0) output.truncate(0)
        var done = 0L
        try {
            while (true) {
                if (cancel.isCancelled()) return ExtractResult.Cancelled
                val n = native.read(buffer, 0, buffer.size)
                if (n <= 0) break
                output.write(buffer, 0, n)
                done += n
                onProgress(ExtractProgress(entry.index, done, entry.uncompressedSize))
            }
        } catch (e: ArchiveException) {
            return failure(e, entry, tracker)
        }
        if (entry.uncompressedSize >= 0 && done != entry.uncompressedSize) {
            return ExtractResult.Failed("Entry ${entry.path} ended at $done of ${entry.uncompressedSize} bytes")
        }
        return ExtractResult.Success(bytesWritten = done, crc32 = null, crcChecked = hasChecksums)
    }

    private fun failure(e: ArchiveException, entry: ArchiveEntry?, tracker: PasswordTracker): ExtractResult {
        if (e is PasswordNeededException) return ExtractResult.PasswordRequired(e.wrongPassword)
        if (tracker.refused) return ExtractResult.PasswordRequired(tracker.attempts > 1)
        val message = e.message.orEmpty()
        // 7z and zip AES have no password check value: a wrong password shows as a failed checksum.
        if (entry?.isEncrypted == true && tracker.wasAsked && looksLikeChecksumError(message)) {
            return ExtractResult.PasswordRequired(wrongPassword = true)
        }
        if (message.contains("Cancelled", ignoreCase = true)) return ExtractResult.Cancelled
        return ExtractResult.Failed(message.ifEmpty { "Extraction failed" }, e)
    }

    private fun looksLikeChecksumError(message: String): Boolean =
        message.contains("crc", ignoreCase = true) || message.contains("checksum", ignoreCase = true) ||
            message.contains("decrypt", ignoreCase = true) || message.contains("password", ignoreCase = true) ||
            message.contains("passphrase", ignoreCase = true)

    companion object {
        private const val CHUNK = 256 * 1024

        /** Turns a header into the shared entry type; null for links and other bodiless things. */
        internal fun toEntry(index: Int, header: NativeEntry): ArchiveEntry? {
            if (!header.isRegularFile && !header.isDirectory) return null
            val path = safePath(header.path) ?: return null
            return ArchiveEntry(
                index = index,
                path = path,
                isDirectory = header.isDirectory,
                uncompressedSize = if (header.isDirectory) 0 else header.size,
                compressedSize = -1,
                crc32 = null,
                isEncrypted = header.isEncrypted,
                modifiedEpochMs = header.modifiedEpochMs,
            )
        }

        /** Forward slashes, no leading slash, no `..`; null when the path climbs out of the archive. */
        internal fun safePath(raw: String): String? {
            val parts = raw.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty() || parts.any { it == ".." }) return null
            return parts.joinToString("/")
        }
    }
}
