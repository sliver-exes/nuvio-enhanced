package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveOutput
import com.nuvio.app.features.archive.ArchivePasswordProvider
import com.nuvio.app.features.archive.ArchiveSession
import com.nuvio.app.features.archive.ExtractResult

/** Picks the video to play and the archives that may hide it. Pure functions on listings. */
internal object NestedArchives {
    /** An archive may hold an archive that holds the video; deeper nesting is not followed. */
    const val MaxDepth = 2

    private val videoExtensions = setOf("mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "mts", "webm", "wmv", "flv", "mpg", "mpeg", "ogv", "vob")
    private val archiveExtensions = setOf("rar", "7z", "zip", "tar", "gz", "tgz", "xz", "txz", "zst", "bz2", "tbz", "tbz2", "001")

    fun isVideo(entry: ArchiveEntry): Boolean = !entry.isDirectory && entry.extension in videoExtensions && !isSample(entry)

    /** Files named like an archive. The bytes are checked after extraction; this only chooses what to try. */
    fun isArchiveCandidate(entry: ArchiveEntry): Boolean {
        if (entry.isDirectory) return false
        if (entry.extension in archiveExtensions) return true
        // r00, r01 ... of an old-style set
        return entry.extension.length == 3 && entry.extension[0] == 'r' && entry.extension.drop(1).all(Char::isDigit)
    }

    /** `sample` clips are small previews that ship next to the real video. */
    fun isSample(entry: ArchiveEntry): Boolean {
        val lower = entry.path.lowercase()
        return lower.split('/').any { it == "sample" || it == "samples" } ||
            entry.name.lowercase().let { it.startsWith("sample") || it.contains("-sample") || it.contains(".sample") || it.contains("_sample") }
    }

    /** The largest non-sample video, or null. */
    fun bestVideo(entries: List<ArchiveEntry>): ArchiveEntry? = entries.filter(::isVideo).maxByOrNull { it.uncompressedSize }

    /** Archive entries to open next when there is no video at this level, largest first, only while depth allows. */
    fun descendInto(entries: List<ArchiveEntry>, depth: Int): List<ArchiveEntry> =
        if (depth >= MaxDepth) emptyList()
        else entries.filter(::isArchiveCandidate)
            // Continuation parts (.r00, .part2.rar, .002) only make sense with their first part.
            .filter { (VolumeNaming.parse(it.name)?.order ?: 0) == 0 }
            .sortedByDescending { it.uncompressedSize }
}

/** Where inner archives go while they are unpacked: a scratch file that can be read back and then deleted. */
internal interface NestedScratch {
    /** Creates a scratch output for [name] with room for [expectedSize] bytes, or null when the disk has no room. */
    fun create(name: String, expectedSize: Long): ScratchFile?
}

internal interface ScratchFile {
    val output: ArchiveOutput

    /** Reopens what was written as a readable source. */
    fun openSource(): ArchiveByteSource

    /** Removes the file. Always called, success or not. */
    fun delete()
}

/** The video found by [NestedExtractor.find]: which session holds it and how deep that is. */
internal class NestedHit(val session: ArchiveSession, val entry: ArchiveEntry, val depth: Int, private val cleanup: () -> Unit) {
    /** Closes the nested sessions and deletes their scratch files. Call after the video is extracted. */
    fun release() = cleanup()
}

internal sealed interface NestedOutcome {
    class Found(val hit: NestedHit) : NestedOutcome
    data object NoVideo : NestedOutcome
    data class NeedsPassword(val archiveName: String, val wrong: Boolean) : NestedOutcome
    data class Failed(val message: String) : NestedOutcome
}

/**
 * Looks for a video in an archive, opening up to [NestedArchives.MaxDepth] inner archives on the way. An inner
 * archive is written to scratch space, opened through [openSource], and its scratch file stays until [NestedHit.release].
 */
internal class NestedExtractor(
    private val scratch: NestedScratch,
    private val openSource: (ArchiveByteSource, ArchivePasswordProvider?) -> ArchiveSession?,
    private val password: ArchivePasswordProvider? = null,
    private val cancel: ArchiveCancel = ArchiveCancel.Never,
) {
    fun find(outer: ArchiveSession, depth: Int = 0): NestedOutcome {
        val cleanups = ArrayList<() -> Unit>()
        val outcome = search(outer, depth, cleanups)
        if (outcome !is NestedOutcome.Found) cleanups.asReversed().forEach { it() }
        return outcome
    }

    private fun search(session: ArchiveSession, depth: Int, cleanups: MutableList<() -> Unit>): NestedOutcome {
        val entries = session.listing.entries
        NestedArchives.bestVideo(entries)?.let { video ->
            val all = cleanups.toList()
            return NestedOutcome.Found(NestedHit(session, video, depth) { all.asReversed().forEach { it() } })
        }
        for (inner in NestedArchives.descendInto(entries, depth)) {
            if (cancel.isCancelled()) return NestedOutcome.Failed("Cancelled")
            val file = scratch.create(inner.name, inner.uncompressedSize) ?: return NestedOutcome.Failed("Not enough free space to open ${inner.name}")
            cleanups.add(file::delete)
            when (val result = session.extract(inner, file.output, cancel)) {
                is ExtractResult.Success -> Unit
                is ExtractResult.PasswordRequired -> {
                    file.output.abort()
                    return NestedOutcome.NeedsPassword(inner.name, result.wrongPassword)
                }
                is ExtractResult.Cancelled -> return NestedOutcome.Failed("Cancelled")
                else -> {
                    file.output.abort()
                    continue
                }
            }
            file.output.commit()
            val source = file.openSource()
            val child = try {
                openSource(source, password)
            } catch (e: Exception) {
                source.close()
                null
            }
            if (child == null) {
                source.close()
                continue
            }
            cleanups.add { child.close(); source.close() }
            val found = search(child, depth + 1, cleanups)
            if (found !is NestedOutcome.NoVideo) return found
        }
        return NestedOutcome.NoVideo
    }
}
