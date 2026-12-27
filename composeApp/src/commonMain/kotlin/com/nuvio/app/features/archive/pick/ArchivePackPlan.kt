package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry

/** One file to extract and file in Downloads: an episode of the series, or a loose video / subtitle. */
internal data class ArchivePackItem(
    val entry: ArchiveEntry,
    val season: Int?,
    val episode: Int?,
    /** Saved file name: "<title> S01E02.<ext>" for episodes, the entry's own name otherwise. */
    val fileName: String,
)

internal object ArchivePackPlan {
    /** Turns the picker's selection into items; episode files get one series name so Downloads groups them. */
    fun build(state: ArchivePickerState, seriesTitle: String): List<ArchivePackItem> {
        val bySlot = state.mapping.episodes.associateBy { it.entry.index }
        val safe = seriesTitle.replace(Regex("""[\\/:*?"<>|]"""), " ").trim().ifEmpty { "Series" }
        return state.selectedEntries.map { entry ->
            val slot = bySlot[entry.index].takeIf { state.isSeasonPack }
            if (slot == null) {
                ArchivePackItem(entry, null, null, entry.name)
            } else {
                val ext = entry.extension.ifEmpty { "mkv" }
                ArchivePackItem(entry, slot.season, slot.episode, "$safe ${ArchiveSeasonMapper.label(slot.season, slot.episode)}.$ext")
            }
        }
    }
}
