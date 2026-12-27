package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.NotStreamable
import com.nuvio.app.features.archive.PlatformSegmentOpener
import com.nuvio.app.features.archive.SegmentSource
import com.nuvio.app.features.archive.StreamProbe
import com.nuvio.app.features.archive.VirtualFile
import com.nuvio.app.features.archive.VirtualSegment
import com.nuvio.app.features.archive.videoMimeType
import com.nuvio.app.features.archive.StreamMapResult as CoreResult
import com.nuvio.app.features.archive.StreamMapper as CoreMapper

/** The direct-play mappers (rar, 7z, tar), registered with the core's [com.nuvio.app.features.archive.StreamMappers]. */
internal fun libArchiveStreamMappers(): List<CoreMapper> =
    listOf(ArchiveFormat.Rar4, ArchiveFormat.Rar5, ArchiveFormat.SevenZip, ArchiveFormat.Tar).map(::LibArchiveStreamMapper)

/**
 * Lets the core's proxy play what this module maps: reads the headers of the parts (one part, or every part the
 * probe's [com.nuvio.app.features.archive.PartLocator] finds), maps the entry, and turns the byte spans into a
 * [VirtualFile] over the same parts. Nothing is decoded; compressed, solid, encrypted or incomplete archives come
 * back as the reason, and the caller offers Extract to play.
 */
internal class LibArchiveStreamMapper(override val format: ArchiveFormat) : CoreMapper {
    override fun canMap(header: ByteArray): Boolean = ArchiveMagic.detect(header) == format

    override fun map(probe: StreamProbe): CoreResult {
        val sources = ArrayList<SegmentSource>()
        val parts = ArrayList<MapPart>()
        var missing: List<String> = emptyList()
        val opened = ArrayList<com.nuvio.app.features.archive.ArchiveByteSource>()
        try {
            val locator = probe.parts
            if (locator == null) {
                sources += probe.location
                parts += MapPart(probe.displayName, probe.source)
            } else {
                val set = locator.locate(probe.location, probe.displayName)
                missing = set.missing
                for (part in set.parts) {
                    val source = PlatformSegmentOpener.open(part.source)
                        ?: return CoreResult.Refused(NotStreamable.Corrupt("Cannot read ${part.name}"))
                    opened += source
                    sources += part.source
                    parts += MapPart(part.name, source)
                }
                if (parts.isEmpty()) return CoreResult.Refused(NotStreamable.MissingParts(missing))
            }
            val mapping = StreamMappers.map(parts, missing)
            val entries = when (mapping) {
                is ArchiveMapping.Unreadable -> return refused(mapping.result)
                is ArchiveMapping.Entries -> mapping
            }
            val chosen = probe.entryIndex?.let { wanted -> entries.entries.firstOrNull { it.entry.index == wanted } }
                ?: entries.bestVideo()
                ?: return CoreResult.Refused(NotStreamable.Corrupt("No video in the archive"))
            return when (val result = chosen.result) {
                is StreamMapResult.NotStreamable -> refused(result)
                is StreamMapResult.Mapped -> {
                    val file = result.file
                    // This module ships no decryption: a segment with a transform is not played in place.
                    if (file.segments.any { it.transform != null }) return CoreResult.Refused(NotStreamable.Encrypted(needsPassword = true))
                    CoreResult.Mapped(
                        VirtualFile(
                            file.name, videoMimeType(file.name),
                            file.segments.map { VirtualSegment(sources[it.partIndex], it.offset, it.length) },
                        ),
                    )
                }
            }
        } finally {
            // The parts opened here were only read for headers; the proxy opens its own sources from [sources].
            opened.forEach { runCatching { it.close() } }
        }
    }

    private fun refused(result: StreamMapResult.NotStreamable): CoreResult = CoreResult.Refused(
        when (result.reason) {
            NotStreamableReason.Compressed -> NotStreamable.Compressed
            NotStreamableReason.Solid -> NotStreamable.Solid
            NotStreamableReason.Encrypted -> NotStreamable.Encrypted(needsPassword = true)
            NotStreamableReason.MissingParts -> NotStreamable.MissingParts(result.missingParts)
            NotStreamableReason.Corrupt, NotStreamableReason.Unsupported -> NotStreamable.Corrupt(result.detail ?: "Not playable in place")
        },
    )
}
