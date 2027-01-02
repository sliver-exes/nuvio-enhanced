package com.nuvio.app.features.rclone

import kotlin.random.Random

/*
 * Pure logic behind the Discover > Cloud extras: search filter chips, excluded folders, folder type hints, the Titles
 * view and the playlists (a series in index order, or a folder played in order or shuffled). Nothing here reads the
 * index or touches rclone; the callers pass rows in. Unit-tested in RcloneBrowseTest.
 */

// ---------------------------------------------------------------- search filter chips (item 20)

internal enum class FilterChip(val group: Int) {
    Uhd(0), Fhd(0),
    Hdr(1),
    Hevc(2), H264(2), Av1(2),
    Y2020s(3), Y2010s(3), YOlder(3),
    Big(4),
}

/**
 * Chips of one group are alternatives (4K or 1080p), the groups together must all hold. [Big] is 10 GB and over.
 * Year chips drop files whose name has no year.
 */
internal data class IndexFilter(val chips: Set<FilterChip> = emptySet()) {
    val isEmpty: Boolean get() = chips.isEmpty()

    fun toggle(chip: FilterChip): IndexFilter = copy(chips = if (chip in chips) chips - chip else chips + chip)

    fun matches(hit: IndexHit): Boolean {
        if (chips.isEmpty()) return true
        val badges = badgeSet(hit.badges)
        return chips.groupBy { it.group }.all { (_, group) -> group.any { holds(it, hit, badges) } }
    }

    private fun holds(chip: FilterChip, hit: IndexHit, badges: Set<String>): Boolean {
        val year = hit.year
        return when (chip) {
            FilterChip.Uhd -> "2160p" in badges
            FilterChip.Fhd -> "1080p" in badges
            FilterChip.Hdr -> "HDR" in badges || "DV" in badges
            FilterChip.Hevc -> "HEVC" in badges
            FilterChip.H264 -> "H.264" in badges
            FilterChip.Av1 -> "AV1" in badges
            FilterChip.Y2020s -> year != null && year >= 2020
            FilterChip.Y2010s -> year != null && year in 2010..2019
            FilterChip.YOlder -> year != null && year < 2010
            FilterChip.Big -> hit.size >= BIG_BYTES
        }
    }

    companion object {
        const val BIG_BYTES = 10L * 1024 * 1024 * 1024

        /** Rows older than the comma format store badges with spaces; both split here. */
        fun badgeSet(badges: String): Set<String> = badges.split(',', ' ').filter { it.isNotEmpty() }.toSet()
    }
}

// ---------------------------------------------------------------- exclude folders (item 6)

internal object RcloneExclude {
    /** [path] is one of the excluded folders or inside one. Paths are from the remote's root, no leading slash. */
    fun isExcluded(path: String, excluded: Collection<String>): Boolean {
        if (excluded.isEmpty()) return false
        for (folder in excluded) {
            if (folder.isEmpty()) continue
            if (path == folder || path.startsWith("$folder/")) return true
        }
        return false
    }

    fun filterEntries(entries: List<IndexEntry>, excluded: Collection<String>): List<IndexEntry> =
        if (excluded.isEmpty()) entries else entries.filterNot { isExcluded(it.path, excluded) }

    fun filterFolders(folders: List<String>, excluded: Collection<String>): List<String> =
        if (excluded.isEmpty()) folders else folders.filterNot { isExcluded(it, excluded) }
}

// ---------------------------------------------------------------- folder type hints (item 7)

internal enum class FolderHint(val key: String, val discoverType: String?) {
    Movies("movies", "movie"),
    Series("series", "series"),
    Anime("anime", "anime"),
    Other("other", null);

    companion object {
        fun fromKey(key: String?): FolderHint? = values().firstOrNull { it.key == key }
    }
}

internal object RcloneHints {
    private val episodeToken = Regex("(?i)\\b(?:episode|ep|e)[ ._-]?(\\d{1,3})\\b")
    private val dashNumber = Regex("\\s-\\s(\\d{1,3})(?:v\\d)?\\b")
    private val leadingNumber = Regex("^(\\d{1,3})[ ._-]")
    private val seasonFolder = Regex("(?i)\\b(?:season|s)[ ._-]?(\\d{1,2})\\b")

    /** The hint of [path] itself or of its nearest ancestor that has one. [hints] maps folder path to hint. */
    fun effective(hints: Map<String, FolderHint>, path: String): FolderHint? = effectivePath(hints, path)?.let { hints[it] }

    /** The folder that carries the hint [effective] finds: [path] itself or its nearest hinted ancestor. */
    fun effectivePath(hints: Map<String, FolderHint>, path: String): String? {
        if (hints.isEmpty()) return null
        var folder = path
        while (true) {
            if (folder in hints) return folder
            if (folder.isEmpty()) return null
            folder = folder.substringBeforeLast('/', "")
        }
    }

    /**
     * What a hint changes about one row. Movies: the row is a film, whatever its name looks like. Series and Anime:
     * expect episodes, so an "E05", "- 05" or "05 Title" name is read as episode 5, with the season taken from a
     * "Season 2" folder above it (else 1). Other: unchanged. A name that already parsed to an episode is kept.
     */
    fun adjust(hit: IndexHit, hint: FolderHint?): IndexHit {
        when (hint) {
            null, FolderHint.Other -> return hit
            FolderHint.Movies ->
                return if (hit.season == null && hit.episode == null) hit else hit.copyWith(season = null, episode = null)
            FolderHint.Series, FolderHint.Anime -> Unit
        }
        if (hit.episode != null) return if (hit.season == null) hit.copyWith(season = 1, episode = hit.episode) else hit
        val stem = hit.name.substringBeforeLast('.')
        val token = episodeToken.find(stem) ?: dashNumber.find(stem) ?: leadingNumber.find(stem) ?: return hit
        val episode = token.groupValues[1].toIntOrNull() ?: return hit
        val folders = RclonePaths.parent(hit.path)
        val season = seasonFolder.findAll(folders).lastOrNull()?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val cleaned = hit.title?.replace(token.value, "")?.trim()?.trim('-', ' ')?.takeIf { it.isNotEmpty() }
        val title = cleaned ?: RclonePaths.name(RclonePaths.parent(hit.path)).takeIf { it.isNotEmpty() && seasonFolder.find(it) == null }
        return hit.copyWith(title = title ?: hit.title, season = season, episode = episode)
    }

    /** [adjust] with the hint that governs [hit]'s folder, found in [hints] (folder path to hint). */
    fun adjustFor(hit: IndexHit, hints: Map<String, FolderHint>): IndexHit =
        adjust(hit, effective(hints, RclonePaths.parent(hit.path)))

    private fun IndexHit.copyWith(title: String? = this.title, season: Int?, episode: Int?) = IndexHit(
        remote = remote, path = path, name = name, size = size, title = title, year = year,
        season = season, episode = episode, badges = badges,
    )
}

// ---------------------------------------------------------------- Titles view (item 5)

/** One episode of a series group, season and episode numbers resolved (season-less names are season 1). */
internal class TitleEpisode(val hit: IndexHit, val season: Int, val episode: Int)

internal class SeriesGroup(
    val remote: String,
    /** Normalised title: the key of the group, and of its playlist id. */
    val key: String,
    val title: String,
    val year: Int?,
    /** Seasons in order, each with its episodes in order. */
    val seasons: List<Pair<Int, List<TitleEpisode>>>,
) {
    val episodes: List<TitleEpisode> get() = seasons.flatMap { it.second }
    val episodeCount: Int get() = seasons.sumOf { it.second.size }
}

internal class TitlesView(val movies: List<IndexHit>, val series: List<SeriesGroup>)

internal object RcloneTitles {
    /** Movies: rows without an episode. Series: rows with one, grouped by normalised title, then by season. */
    fun group(hits: List<IndexHit>): TitlesView {
        val movies = ArrayList<IndexHit>()
        val bySeries = LinkedHashMap<Pair<String, String>, MutableList<IndexHit>>()
        for (hit in hits) {
            if (hit.episode == null) {
                movies += hit
            } else {
                val key = RcloneNameParser.normalizeTitle(hit.title?.takeIf { it.isNotBlank() } ?: hit.name)
                bySeries.getOrPut(hit.remote to key) { ArrayList() } += hit
            }
        }
        val series = bySeries.map { (id, rows) -> seriesGroup(id.second, rows) }
            .sortedWith(compareBy(RcloneListing.naturalOrder) { it.title })
        val sortedMovies = movies.sortedWith(compareBy<IndexHit, String>(RcloneListing.naturalOrder) { it.title ?: it.name }.thenBy { it.year ?: 0 })
        return TitlesView(sortedMovies, series)
    }

    fun seriesGroup(key: String, rows: List<IndexHit>): SeriesGroup {
        // One file per episode: when a season holds two copies the better resolution, then the bigger file, stays.
        val best = LinkedHashMap<Pair<Int, Int>, IndexHit>()
        for (hit in rows.sortedBy { it.path }) {
            val slot = (hit.season ?: 1) to (hit.episode ?: continue)
            val kept = best[slot]
            if (kept == null || qualityScore(hit) > qualityScore(kept)) best[slot] = hit
        }
        val seasons = best.entries
            .map { (slot, hit) -> TitleEpisode(hit, slot.first, slot.second) }
            .groupBy { it.season }
            .entries
            .sortedBy { it.key }
            .map { (season, list) -> season to list.sortedBy { it.episode } }
        val first = rows.first()
        return SeriesGroup(
            remote = first.remote,
            key = key,
            title = first.title?.takeIf { it.isNotBlank() } ?: first.name,
            year = rows.mapNotNull { it.year }.minOrNull(),
            seasons = seasons,
        )
    }

    /** True when the files of [group] all carry their episode number in the name, so the index can find them again by title. */
    fun opensAsSeries(group: SeriesGroup): Boolean =
        group.episodes.isNotEmpty() && group.episodes.all { RcloneNameParser.parse(it.hit.name).episode != null }

    /** The episode after ([season], [episode]) in index order, crossing into the next season; null after the last. */
    fun next(group: SeriesGroup, season: Int, episode: Int): TitleEpisode? {
        val all = group.episodes
        val at = all.indexOfFirst { it.season == season && it.episode == episode }
        return if (at < 0) null else all.getOrNull(at + 1)
    }

    internal fun qualityScore(hit: IndexHit): Long {
        val badges = IndexFilter.badgeSet(hit.badges)
        val resolution = when {
            "2160p" in badges -> 4
            "1080p" in badges -> 3
            "720p" in badges -> 2
            else -> 0
        }
        return resolution * 1_000_000_000_000L + hit.size
    }
}

// ---------------------------------------------------------------- playlists (items 5 and 19)

/**
 * A playable list on a title page: the player's next-episode logic walks it as a series. A series group and a folder
 * both have an id of the form "rclone:<remote>:<path>" whose path starts with a marker, so the id parser, the routes
 * and the stream lookup need no new kind of id.
 */
internal sealed interface RclonePlaylistRef {
    val remote: String

    /** The episode the page opens on, from the file that was tapped; null opens on the first entry. */
    val focus: Pair<Int, Int>?

    /** All episodes of a series, found in the index by title key. */
    data class Series(override val remote: String, val key: String, override val focus: Pair<Int, Int>? = null) : RclonePlaylistRef

    /**
     * Every video inside [folder], in file-manager order ([seed] null) or shuffled with the seed. [hinted]: the folder
     * has a Series or Anime type hint, so the episodes are numbered the way the hint reads the names, as one series.
     */
    data class Folder(
        override val remote: String,
        val folder: String,
        val seed: Long?,
        val hinted: Boolean = false,
        override val focus: Pair<Int, Int>? = null,
        /** Only the videos directly in [folder], not those of its subfolders (a file opened from a folder listing). */
        val flat: Boolean = false, // fork:cloud:siblings
    ) : RclonePlaylistRef
}

internal object RclonePlaylistRefs {
    const val SERIES_PREFIX = "~series/"
    const val FOLDER_PREFIX = "~folder/"
    private val focusSuffix = Regex("@S(\\d{1,3})E(\\d{1,4})$")

    private fun focusText(focus: Pair<Int, Int>?) = focus?.let { "@S${it.first}E${it.second}" }.orEmpty()

    fun seriesRef(remote: String, key: String, focus: Pair<Int, Int>? = null) =
        RcloneItemRef(remote, SERIES_PREFIX + key + focusText(focus))

    fun folderRef(remote: String, folder: String, seed: Long?, hinted: Boolean = false, focus: Pair<Int, Int>? = null, flat: Boolean = false) =
        RcloneItemRef(remote, FOLDER_PREFIX + (if (hinted) "h" else if (flat) "f" else if (seed == null) "o" else "s$seed") + "/" + folder + focusText(focus))

    fun parse(ref: RcloneItemRef): RclonePlaylistRef? {
        val match = focusSuffix.find(ref.path)
        val focus = match?.let { (it.groupValues[1].toIntOrNull() ?: return null) to (it.groupValues[2].toIntOrNull() ?: return null) }
        val path = if (match != null) ref.path.substring(0, match.range.first) else ref.path
        if (path.startsWith(SERIES_PREFIX)) {
            val key = path.removePrefix(SERIES_PREFIX)
            return if (key.isEmpty()) null else RclonePlaylistRef.Series(ref.remote, key, focus)
        }
        if (path.startsWith(FOLDER_PREFIX)) {
            val rest = path.removePrefix(FOLDER_PREFIX)
            val mode = rest.substringBefore('/')
            val folder = rest.substringAfter('/', "")
            val seed = when {
                mode == "o" || mode == "h" || mode == "f" -> null // "f": fork:cloud:siblings
                mode.startsWith("s") -> mode.drop(1).toLongOrNull() ?: return null
                else -> return null
            }
            return RclonePlaylistRef.Folder(ref.remote, folder, seed, hinted = mode == "h", focus = focus, flat = mode == "f")
        }
        return null
    }

    fun isPlaylist(ref: RcloneItemRef): Boolean = parse(ref) != null
}

/** One line of a playlist. Folder playlists number their entries 1..n as season 1, so the player's episode order is theirs. */
internal class PlaylistEntry(val hit: IndexHit, val season: Int, val episode: Int)

internal object RclonePlaylists {
    /** The episodes of one series, in order. */
    fun seriesEntries(key: String, hits: List<IndexHit>): List<PlaylistEntry> {
        val episodes = hits.filter { it.episode != null }
        if (episodes.isEmpty()) return emptyList()
        return RcloneTitles.seriesGroup(key, episodes).episodes.map { PlaylistEntry(it.hit, it.season, it.episode) }
    }

    /** [hits] in file-manager order by path, or shuffled by [seed] (the same seed always gives the same order). */
    fun folderEntries(hits: List<IndexHit>, seed: Long?): List<PlaylistEntry> {
        val ordered = hits.sortedWith(compareBy(RcloneListing.naturalOrder) { it.path })
        val list = if (seed == null) ordered else ordered.shuffled(Random(seed))
        return list.mapIndexed { index, hit -> PlaylistEntry(hit, 1, index + 1) }
    }

    fun entryFor(entries: List<PlaylistEntry>, season: Int, episode: Int): PlaylistEntry? =
        entries.firstOrNull { it.season == season && it.episode == episode }

    /** The entry after [season]/[episode], or null at the end. */
    fun next(entries: List<PlaylistEntry>, season: Int, episode: Int): PlaylistEntry? {
        val at = entries.indexOfFirst { it.season == season && it.episode == episode }
        return if (at < 0) null else entries.getOrNull(at + 1)
    }

    /**
     * Walks the folders below [folder] through [children] (the index's own folder listing) and collects the videos.
     * At most [limit] videos and [MAX_FOLDERS] folders, so a huge tree cannot stall the page.
     */
    suspend fun collect(
        folder: String,
        limit: Int,
        children: suspend (String) -> IndexChildren,
    ): List<IndexHit> = collectCapped(folder, limit, children).hits

    /** What [collectCapped] found; [truncated] is true when the video or folder cap left part of the tree unread. */
    class Collected(val hits: List<IndexHit>, val truncated: Boolean)

    /** Like [collect], but says when a cap cut the walk short, so a caller can tell the user instead of dropping files silently. */
    suspend fun collectCapped(
        folder: String,
        limit: Int,
        children: suspend (String) -> IndexChildren,
    ): Collected {
        val out = ArrayList<IndexHit>()
        val queue = ArrayDeque<String>()
        queue.addLast(folder)
        var visited = 0
        while (queue.isNotEmpty() && out.size < limit && visited < MAX_FOLDERS) {
            val current = queue.removeFirst()
            visited++
            val found = children(current)
            out += found.videos
            for (name in found.folders.sortedWith(RcloneListing.naturalOrder)) queue.addLast(RclonePaths.join(current, name))
        }
        val truncated = queue.isNotEmpty() || out.size > limit
        return Collected(if (out.size > limit) out.take(limit) else out, truncated)
    }

    const val MAX_FOLDERS = 400
}

// ---------------------------------------------------------------- folder type feed (item 7)

internal object RcloneHintFeed {
    /** The hinted folders (remote, path) whose hint is [hint]. */
    fun foldersFor(hints: Map<String, Map<String, FolderHint>>, hint: FolderHint): List<Pair<String, String>> =
        hints.flatMap { (remote, byPath) -> byPath.filterValues { it == hint }.keys.map { remote to it } }
            .sortedWith(compareBy({ it.first }, { it.second }))

    /** Hinted folders nested in another folder with the same hint add nothing: their files are listed through the parent. */
    fun topLevel(folders: List<Pair<String, String>>): List<Pair<String, String>> =
        folders.filter { (remote, path) ->
            folders.none { (r, p) -> r == remote && p != path && (p.isEmpty() || path.startsWith("$p/")) }
        }
}

// ---------------------------------------------------------------- paged folder browsing

internal class CloudPage(val folders: List<String>, val videos: List<IndexHit>)

/**
 * Walks one folder of the index a page at a time: all sub-folders first, then the videos, each read with
 * LIMIT/OFFSET so a folder of any size never loads at once. The caller asks for the next page when the list scrolls
 * to its end.
 */
internal class FolderPager(
    private val pageSize: Int,
    private val folders: suspend (offset: Int, limit: Int) -> List<String>,
    private val videos: suspend (offset: Int, limit: Int) -> List<IndexHit>,
) {
    private var folderOffset = 0
    private var videoOffset = 0
    private var foldersDone = false
    private var videosDone = false

    val done: Boolean get() = foldersDone && videosDone

    suspend fun next(): CloudPage {
        if (!foldersDone) {
            val page = folders(folderOffset, pageSize)
            folderOffset += page.size
            if (page.size < pageSize) foldersDone = true
            if (page.isNotEmpty()) return CloudPage(page, emptyList())
        }
        if (!videosDone) {
            val page = videos(videoOffset, pageSize)
            videoOffset += page.size
            if (page.size < pageSize) videosDone = true
            if (page.isNotEmpty()) return CloudPage(emptyList(), page)
        }
        return CloudPage(emptyList(), emptyList())
    }
}
