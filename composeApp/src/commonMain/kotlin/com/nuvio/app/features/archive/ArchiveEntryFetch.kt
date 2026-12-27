package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.crcOfOutput

/** What [ArchiveEntryFetch.run] found and did. */
internal class EntryFetchOutcome(val result: ExtractResult, val entry: ArchiveEntry?)

/**
 * Entry-only download of one video out of an archive that is read by Range requests, shared by Android (non-zip
 * formats) and iOS (every format):
 * 1. When a [StreamMapper] turns the entry into a [VirtualFile] (stored zip, stored rar, 7z copy, tar), its
 *    segments are copied by offset: resumable at any byte, checked by CRC when the plan has one, else by size.
 * 2. Otherwise the extractor registry decodes the entry as it arrives; it resumes by restarting the decoder and
 *    skipping what [output] already holds (costs bandwidth, not space) and checks the entry CRC itself.
 */
internal object ArchiveEntryFetch {
    private const val CHUNK = 256 * 1024
    private const val PROGRESS_STEP = 1L shl 20

    fun run(
        source: ArchiveByteSource,
        location: SegmentSource,
        displayName: String,
        plan: ArchiveVideoPlan,
        output: ArchiveOutput,
        opener: SegmentOpener = PlatformSegmentOpener,
        cancel: ArchiveCancel,
        onProgress: (bytesDone: Long) -> Unit,
    ): EntryFetchOutcome {
        val mapped = runCatching {
            StreamMappers.map(StreamProbe(source, location, displayName, entryIndex = plan.entryIndex))
        }.getOrNull()
        if (mapped is StreamMapResult.Mapped) {
            return EntryFetchOutcome(copyVirtual(mapped.file, opener, plan.crc32.takeIf { it != 0L }, output, cancel, onProgress), null)
        }
        val session = try {
            ArchiveExtractors.open(source)
        } catch (error: ArchiveException) {
            return EntryFetchOutcome(ExtractResult.Failed(error.message ?: "Not a readable archive", error), null)
        } ?: return EntryFetchOutcome(ExtractResult.Unsupported("Not a supported archive"), null)
        val entry = session.listing.entries.getOrNull(plan.entryIndex)?.takeIf { it.path == plan.entryName }
            ?: singleVideoEntry(session.listing.entries)
            ?: return EntryFetchOutcome(ExtractResult.Failed("The archive does not hold the expected video"), null)
        val result = session.extract(entry, output, cancel) { onProgress(it.bytesDone) }
        return EntryFetchOutcome(result, entry)
    }

    /** Copies [file] into [output] from the output's length on, then checks it. */
    fun copyVirtual(
        file: VirtualFile,
        opener: SegmentOpener,
        expectedCrc: Long?,
        output: ArchiveOutput,
        cancel: ArchiveCancel,
        onProgress: (Long) -> Unit,
    ): ExtractResult {
        val total = file.size
        var position = output.length.coerceIn(0L, total)
        if (output.length != position) output.truncate(position)
        onProgress(position)
        val reader = VirtualFileSource(file, opener)
        try {
            val buffer = ByteArray(CHUNK)
            var lastReport = position
            while (position < total) {
                if (cancel.isCancelled()) return ExtractResult.Cancelled
                val read = reader.readAt(position, buffer, 0, minOf(buffer.size.toLong(), total - position).toInt())
                if (read <= 0) return ExtractResult.Failed("The archive ended early at $position of $total")
                output.write(buffer, 0, read)
                position += read
                if (position - lastReport >= PROGRESS_STEP) {
                    lastReport = position
                    onProgress(position)
                }
            }
        } finally {
            reader.close()
        }
        onProgress(total)
        if (output.length != total) return ExtractResult.Failed("Wrote ${output.length} bytes, expected $total")
        if (expectedCrc == null) return ExtractResult.Success(total, null, crcChecked = false)
        val crc = Crc32()
        crcOfOutput(output, total, crc, cancel)?.let { return it }
        return if (crc.value == expectedCrc) {
            ExtractResult.Success(total, crc.value, crcChecked = true)
        } else {
            ExtractResult.CrcMismatch(expectedCrc, crc.value)
        }
    }
}

/**
 * Remembers the inner-named partial file of an archive download (iOS writes `<inner name>.part`, which differs
 * from the record's file name), so deleting the download removes it too.
 */
internal object ArchivePartNames {
    /** Key/value storage; replaced in tests. */
    internal var store: PartNameStore = object : PartNameStore {
        override fun load(key: String): String? =
            com.nuvio.app.features.downloads.DownloadsSettingsStorage.loadString(key)?.takeIf { it.isNotEmpty() }

        override fun save(key: String, value: String) =
            com.nuvio.app.features.downloads.DownloadsSettingsStorage.saveString(key, value)
    }

    private fun key(destinationFileName: String) = "archive_part_name_$destinationFileName"

    /** The partial file name (with ".part") the archive download of [savedName] writes for [entryPath]. */
    fun partFileName(savedName: String, entryPath: String): String = nameForInnerVideo(savedName, entryPath) + ".part"

    private fun modeKey(savedName: String) = "archive_mode_$savedName"

    /** True once the download saved as [savedName] started as an archive download (it resumes in that mode). */
    fun isArchiveMode(savedName: String): Boolean = store.load(modeKey(savedName)) != null

    fun remember(savedName: String, entryPath: String) {
        val part = partFileName(savedName, entryPath)
        // Same name as the record's own partial: nothing extra to remember.
        if (part == "$savedName.part") {
            if (store.load(key(savedName)) != null) store.save(key(savedName), "")
        } else {
            store.save(key(savedName), part)
        }
        store.save(modeKey(savedName), "1")
    }

    /** Extra partial file of the download saved as [savedName], or null. */
    fun extraPartFor(savedName: String): String? = store.load(key(savedName))

    fun forget(savedName: String) {
        if (store.load(key(savedName)) != null) store.save(key(savedName), "")
        if (store.load(modeKey(savedName)) != null) store.save(modeKey(savedName), "")
    }
}

internal interface PartNameStore {
    fun load(key: String): String?
    fun save(key: String, value: String)
}
