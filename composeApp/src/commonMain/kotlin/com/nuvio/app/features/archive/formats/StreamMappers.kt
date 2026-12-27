package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveFormat

/**
 * Picks the mapper by the bytes of the first part (never the name) and finds the video to play, looking up to
 * [NestedArchives.MaxDepth] archives deep. A stored archive inside a stored archive plays through a [VirtualByteSource]:
 * the inner archive's spans are composed with the outer map, so nothing is extracted. Anything compressed, solid
 * or encrypted comes back as [StreamMapResult.NotStreamable] with the reason, and the caller offers Extract to play
 * (Part A's play-while-extracting).
 */
internal object StreamMappers {
    /** Maps the files of the archive made of [parts] (one part, or all parts of a set in reading order). */
    fun map(parts: List<MapPart>, missingNames: List<String> = emptyList()): ArchiveMapping = guardedMapping {
        if (parts.isEmpty()) fail(NotStreamableReason.Corrupt, "No parts")
        val head = parts[0].source.readFully(0, minOf(8192L, parts[0].size).toInt())
        when (ArchiveMagic.detect(head)) {
            ArchiveFormat.Rar4, ArchiveFormat.Rar5 -> RarStreamMapper(missingNames).map(parts)
            ArchiveFormat.SevenZip -> SevenZipStreamMapper.map(parts)
            ArchiveFormat.Tar -> TarStreamMapper.map(parts)
            ArchiveFormat.Gzip, ArchiveFormat.Xz, ArchiveFormat.Zstd, ArchiveFormat.Bzip2 ->
                fail(NotStreamableReason.Compressed, "Compressed (gzip, xz, zstd or bzip2): play while extracting")
            else -> when {
                head.size >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() ->
                    fail(NotStreamableReason.Unsupported, "Zip is mapped by the zip reader")
                VolumeNaming.parse(parts[0].name)?.scheme == VolumeScheme.RawSplit -> rawSplit(parts)
                else -> fail(NotStreamableReason.Unsupported, "Not an archive")
            }
        }
    }

    /** `.001`, `.002` slices of one plain file (HJSplit and friends): the file is the parts laid end to end. */
    private fun rawSplit(parts: List<MapPart>): ArchiveMapping {
        val total = parts.sumOf { it.size }
        val name = parts[0].name.substringAfterLast('/').dropLast(4)
        val file = VirtualFileMap(name, total, segmentsOfConcatenation(parts.map { it.size }, 0, total))
        return ArchiveMapping.Entries(listOf(MappedEntry(ArchiveEntry(0, name, false, total, total, null), StreamMapResult.Mapped(file))))
    }

    /** The video of the archive as one map, or the reason it cannot be played in place. */
    fun resolveVideo(parts: List<MapPart>, missingNames: List<String> = emptyList(), depth: Int = 0): StreamMapResult {
        val mapping = map(parts, missingNames)
        val entries = when (mapping) {
            is ArchiveMapping.Unreadable -> return mapping.result
            is ArchiveMapping.Entries -> mapping
        }
        entries.bestVideo()?.let { return it.result }
        var firstProblem: StreamMapResult.NotStreamable? = null
        val byIndex = entries.entries.associateBy { it.entry.index }
        for (candidate in NestedArchives.descendInto(entries.entries.map { it.entry }, depth)) {
            when (val outer = byIndex.getValue(candidate.index).result) {
                is StreamMapResult.NotStreamable -> if (firstProblem == null) firstProblem = outer
                is StreamMapResult.Mapped -> {
                    val file = outer.file
                    if (file.segments.any { it.transform != null }) continue
                    val inner = resolveVideo(
                        listOf(MapPart(file.name, VirtualByteSource(file, parts.map { it.source }))),
                        emptyList(),
                        depth + 1,
                    )
                    when (inner) {
                        is StreamMapResult.Mapped -> {
                            val segments = inner.file.segments.flatMap { file.slice(it.offset, it.length) }
                            return StreamMapResult.Mapped(VirtualFileMap(inner.file.name, inner.file.size, segments, inner.file.crc32))
                        }
                        is StreamMapResult.NotStreamable -> if (firstProblem == null) firstProblem = inner
                    }
                }
            }
        }
        return firstProblem ?: StreamMapResult.NotStreamable(NotStreamableReason.Unsupported, "No video in the archive")
    }
}
