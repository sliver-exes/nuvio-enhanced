package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveListing

/** One row of the peek picker. */
internal data class ArchivePickRow(
    val entry: ArchiveEntry,
    val kind: ArchiveEntryKind,
    val selected: Boolean,
    /** "S01E02" when the entry maps to an episode. */
    val episodeLabel: String? = null,
)

/**
 * Selection state for the peek picker. Videos and subtitles start ticked, junk and others unticked. Directories are
 * never listed. Immutable; every change returns a new state.
 */
internal data class ArchivePickerState(
    val rows: List<ArchivePickRow>,
    val mapping: ArchiveSeasonMapping,
) {
    val selectedEntries: List<ArchiveEntry> get() = rows.filter { it.selected }.map { it.entry }
    val selectedCount: Int get() = rows.count { it.selected }

    /** Sum of the selected entries' real sizes; entries of unknown size (-1) add nothing. */
    val selectedBytes: Long get() = rows.filter { it.selected }.sumOf { it.entry.uncompressedSize.coerceAtLeast(0L) }
    val hasUnknownSize: Boolean get() = rows.any { it.selected && it.entry.uncompressedSize < 0L }
    val hasEncrypted: Boolean get() = rows.any { it.selected && it.entry.isEncrypted }
    val canConfirm: Boolean get() = selectedCount > 0
    val isSeasonPack: Boolean get() = mapping.isSeasonPack

    fun toggle(index: Int): ArchivePickerState =
        copy(rows = rows.map { if (it.entry.index == index) it.copy(selected = !it.selected) else it })

    fun selectAllVideos(): ArchivePickerState =
        copy(rows = rows.map { it.copy(selected = it.kind == ArchiveEntryKind.Video || it.kind == ArchiveEntryKind.Subtitle) })

    /** Only the entries with these indices ticked. */
    fun withSelection(indices: Set<Int>): ArchivePickerState = copy(rows = rows.map { it.copy(selected = it.entry.index in indices) })

    fun selectNone(): ArchivePickerState = copy(rows = rows.map { it.copy(selected = false) })

    companion object {
        fun from(listing: ArchiveListing, defaultSeason: Int = 1): ArchivePickerState = from(listing.entries, defaultSeason)

        fun from(entries: List<ArchiveEntry>, defaultSeason: Int = 1): ArchivePickerState {
            val files = entries.filter { !it.isDirectory }
            val kinds = files.associate { it.index to ArchiveJunkRules.classify(it) }
            val videos = files.filter { kinds[it.index] == ArchiveEntryKind.Video }
            val mapping = ArchiveSeasonMapper.map(videos, defaultSeason)
            val labels = if (mapping.isSeasonPack) {
                mapping.episodes.associate { it.entry.index to ArchiveSeasonMapper.label(it.season, it.episode) }
            } else emptyMap()
            // Video rows first (episode order for packs), then subtitles, then the rest.
            val order = compareBy<ArchiveEntry>(
                { kinds.getValue(it.index).ordinal.let { o -> if (o == ArchiveEntryKind.Subtitle.ordinal) 1 else if (o == ArchiveEntryKind.Video.ordinal) 0 else 2 } },
                { labels[it.index] ?: "~" },
                { it.path.lowercase() },
            )
            val skipped = mapping.episodes.map { it.entry.index }.toSet().let { kept ->
                // Season pack: a duplicate episode that lost to a bigger file is listed but unticked.
                if (mapping.isSeasonPack) videos.map { it.index }.toSet() - kept - mapping.unmapped.map { it.index }.toSet() else emptySet()
            }
            val rows = files.sortedWith(order).map { e ->
                val kind = kinds.getValue(e.index)
                ArchivePickRow(e, kind, selected = ArchiveJunkRules.isKept(kind) && e.index !in skipped, episodeLabel = labels[e.index])
            }
            return ArchivePickerState(rows, mapping)
        }
    }
}
