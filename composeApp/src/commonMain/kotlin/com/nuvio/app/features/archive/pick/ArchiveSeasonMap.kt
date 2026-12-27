package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.streams.FilenameEpisodeMatcher

internal data class ArchiveEpisodeSlot(
    val entry: ArchiveEntry,
    val season: Int,
    val episode: Int,
)

internal data class ArchiveSeasonMapping(
    val episodes: List<ArchiveEpisodeSlot>,
    /** Video entries whose names had no episode number. */
    val unmapped: List<ArchiveEntry>,
) {
    /** A pack when two or more videos map to distinct episodes. */
    val isSeasonPack: Boolean get() = episodes.map { it.season to it.episode }.distinct().size >= 2
}

internal object ArchiveSeasonMapper {
    /**
     * Maps video entries to season/episode with the app's own filename parser
     * ([FilenameEpisodeMatcher.extractSeasonEpisode]). The folder name supplies the season when the file name has
     * only an episode ("Season 2/E03.mkv"); [defaultSeason] is used after that. Duplicates keep the larger file.
     */
    fun map(videos: List<ArchiveEntry>, defaultSeason: Int = 1): ArchiveSeasonMapping {
        val slots = LinkedHashMap<Pair<Int, Int>, ArchiveEpisodeSlot>()
        val unmapped = ArrayList<ArchiveEntry>()
        for (entry in videos) {
            val parsed = FilenameEpisodeMatcher.extractSeasonEpisode(entry.name)
            if (parsed == null) {
                unmapped += entry
                continue
            }
            val season = parsed.first ?: seasonFromFolders(entry.path) ?: defaultSeason
            val key = season to parsed.second
            val old = slots[key]
            if (old == null || entry.uncompressedSize > old.entry.uncompressedSize) {
                slots[key] = ArchiveEpisodeSlot(entry, season, parsed.second)
            }
        }
        return ArchiveSeasonMapping(
            episodes = slots.values.sortedWith(compareBy({ it.season }, { it.episode })),
            unmapped = unmapped,
        )
    }

    private val seasonFolder = Regex("""(?i)(?:season|series|staffel|saison|temporada|\bS)[\s._-]*(\d{1,2})\b""")

    fun seasonFromFolders(path: String): Int? =
        path.split('/').dropLast(1).asReversed().firstNotNullOfOrNull { seasonFolder.find(it)?.groupValues?.get(1)?.toIntOrNull() }

    /** "1x2" key of the episode a file name carries, or null. */
    fun episodeKey(name: String): String? =
        FilenameEpisodeMatcher.extractSeasonEpisode(name)?.let { "${it.first ?: 0}x${it.second}" }

    fun label(season: Int, episode: Int): String =
        "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
}
