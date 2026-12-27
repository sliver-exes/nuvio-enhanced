package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.home.PosterShape
import com.nuvio.app.features.library.LibraryItem

/*
 * Cloud cards: what Library > Cloud shows for the indexed cloud, one card per title (a movie file, a series, or a plain
 * folder). Built from the local index only, never from a live call. Pure where it can be: [RcloneCloudLibrary.build]
 * takes rows in and gives cards out. Parts B (Library grid) and C (folder browser) code against this file.
 */

internal enum class CloudCardKind(val libraryType: String) {
    /** One video file (a loose film, or the one video of a film folder). */
    Movie("movie"),

    /** A series: files that parse as episodes of one title, or one folder of seasons or episodes. */
    Series("series"),

    /** A plain folder: tapping it opens the folder browser, not a title page. */
    Folder("folder"),
}

/** One episode of a [CloudCard] of kind [CloudCardKind.Series], numbered as the playlist numbers it (see [PlaylistEntry]). */
internal class CloudEpisode(val season: Int, val episode: Int, val remote: String, val path: String)

/**
 * One cloud title.
 *
 * [id] is the key the library and watched stores use, so no new store exists:
 * - Movie: `RcloneItemRef(remote, path).encode()` (the file id, "rclone:...").
 * - Series made of files of one title: [RclonePlaylistRefs.seriesRef] (remote, normalised title).
 * - Series made of one folder: [RclonePlaylistRefs.folderRef] (remote, folder, seed null, hinted = true).
 * - Folder: [RcloneCloudIds.folderId] (a `~dir/` path in an "rclone:" id; never a playlist, never opened as a title page).
 */
internal class CloudCard(
    val id: String,
    val kind: CloudCardKind,
    val remote: String,
    /** Movie: the file path. Series folder / Folder: the folder path. Series by title: the first episode's path. */
    val path: String,
    /** Parsed title (folder name for a series folder or a folder); the online match replaces it once enriched. */
    val title: String,
    val year: Int?,
    /** Series only, in play order, at most [RcloneCloudLibrary.EPISODE_CAP]. Empty for a Movie and a Folder. */
    val episodes: List<CloudEpisode> = emptyList(),
    /** More than [RcloneCloudLibrary.EPISODE_CAP] episodes exist; [episodes] is the first part. */
    val episodesTruncated: Boolean = false,
    /** The file the online lookup is anchored on (Movie: the file; Series: its first episode); null for a Folder. */
    val anchor: IndexHit? = null,
    /** Position in "recently added" order, 0 = newest. Becomes the library item's [LibraryItem.savedAtEpochMs] order. */
    val rank: Int = Int.MAX_VALUE,
    /** Epoch ms the newest file was added or changed, 0 when the index did not say. Wins over [rank] when set. */
    val addedAtEpochMs: Long = 0L,
    /** Folder only: how many videos sit in it and below it (known once the folder was walked), 0 while unknown. */
    val videoCount: Int = 0,
) {
    /** The videos the card stands for: 1 for a Movie, the episodes of a Series, [videoCount] for a Folder; 0 = unknown. */
    val videos: Int get() = when (kind) {
        CloudCardKind.Movie -> 1
        CloudCardKind.Series -> episodeCount
        CloudCardKind.Folder -> videoCount
    }

    val seasonCount: Int get() = episodes.map { it.season }.distinct().size
    val episodeCount: Int get() = episodes.size

    /** Mark watched / unwatched apply (a Folder has no watched state). */
    val supportsWatched: Boolean get() = kind != CloudCardKind.Folder

    /** Tapping opens the folder browser at [remote]/[path] instead of a title page. */
    val opensFolder: Boolean get() = kind == CloudCardKind.Folder

    /** The meta type of the page this card opens ("movie" or "series"); null for a Folder. */
    val pageType: String? get() = when (kind) {
        CloudCardKind.Movie -> "movie"
        CloudCardKind.Series -> "series"
        CloudCardKind.Folder -> null
    }
}

/** The id form of a plain folder card. Playlist ids ([RclonePlaylistRefs.parse]) never match it. */
internal object RcloneCloudIds {
    const val FOLDER_PREFIX = "~dir/"

    fun folderId(remote: String, folder: String): String = RcloneItemRef(remote, FOLDER_PREFIX + folder).encode()

    /** (remote, folder) of an id made by [folderId]; null for any other id. The root folder is "". */
    fun parseFolder(id: String?): Pair<String, String>? {
        val ref = RcloneItemRef.parse(id) ?: return null
        if (!ref.path.startsWith(FOLDER_PREFIX)) return null
        return ref.remote to ref.path.removePrefix(FOLDER_PREFIX)
    }

    fun isFolderId(id: String?): Boolean = parseFolder(id) != null
}

/** Pure test: is a folder one series? See [detect]. */
internal object RcloneSeriesFolder {
    /** How [detect] decided; the rule is checked in this order. */
    enum class Why { Hint, SeasonFolders, EpisodeFiles }

    private val seasonName = Regex("(?i)^(?:season|series|saison|staffel|s)[ ._-]*\\d{1,2}$")
    private val strippedName = Regex("(?i)^(?:season|series|saison|staffel|s)[ ._-]*\\d{1,2}$|^specials?$|^extras?$")

    /** "Season 2", "S02", "Staffel 3": the folders that make a parent folder a series. */
    fun isSeasonFolder(name: String): Boolean = seasonName.matches(name.trim())

    /** A season folder, "Specials" or "Extras": part of a series, never a title of its own. */
    fun isSeriesPart(name: String): Boolean = strippedName.matches(name.trim())

    /**
     * Series if (a) [hint] is Series or Anime and the folder is not a collection (a collection has a child folder that is
     * not a season or extras folder), or (b) some child folder of [folder] is a season folder and [tree] holds videos, or
     * (c) at least [MIN_EPISODE_FILES] videos directly in [folder] parse as episodes of one title. [tree] is every video found by the
     * capped walk below [folder] ([RclonePlaylists.collectCapped]). Null when none holds.
     */
    fun detect(folder: String, childFolders: List<String>, tree: List<IndexHit>, hint: FolderHint?): Why? {
        if (tree.isEmpty()) return null
        val collection = childFolders.any { !isSeriesPart(it) }
        if ((hint == FolderHint.Series || hint == FolderHint.Anime) && !collection) return Why.Hint
        if (childFolders.any { isSeasonFolder(it) }) return Why.SeasonFolders
        val direct = tree.filter { RclonePaths.parent(it.path) == folder && it.episode != null }
        val byTitle = direct.groupBy { RcloneNameParser.normalizeTitle(it.title?.takeIf { t -> t.isNotBlank() } ?: it.name) }
        if (byTitle.values.any { it.size >= MIN_EPISODE_FILES }) return Why.EpisodeFiles
        return null
    }

    const val MIN_EPISODE_FILES = 3
}

internal object RcloneCloudLibrary {
    const val EPISODE_CAP = 1000

    /**
     * The cards for [hits] (video rows of the active remotes, newest first, so index order is [CloudCard.rank]) and the
     * plain [folders] ((remote, path), candidates for Folder cards). Pure. Rules, in order:
     * 1. Folders detected by [RcloneSeriesFolder.detect] become one Series card and claim every file below them.
     * 2. Unclaimed files with an episode group by (remote, normalised title) into Series cards ([RcloneTitles.group]).
     * 3. Unclaimed files without an episode are Movie cards (a folder of loose films gives one card per film).
     * 4. A candidate in [folders] is a Folder card unless a Series card sits on it or below it.
     * Excluded folders ([RcloneBrowseState.exclude]) are dropped, a combine/alias duplicate shows once
     * ([RcloneIndexDedupe.acrossRemotes] with [remotes] as the order). Sorted by [CloudCard.rank].
     */
    fun build(
        hits: List<IndexHit>,
        folders: List<Pair<String, String>>,
        remotes: List<String>,
        prefs: RcloneBrowseState = RcloneBrowsePrefs.state.value,
    ): List<CloudCard> {
        val kept = RcloneIndexDedupe.acrossRemotes(
            hits.filter { it.remote in remotes && !RcloneExclude.isExcluded(it.path, prefs.excluded(it.remote)) },
            remotes,
        )
        val rankOf = HashMap<String, Int>(kept.size * 2)
        kept.forEachIndexed { index, hit -> if (key(hit) !in rankOf) rankOf[key(hit)] = index }
        fun rank(hit: IndexHit): Int = rankOf[key(hit)] ?: Int.MAX_VALUE

        // 1. Series folders: every file is given the show folder it would belong to, then each group is checked.
        val candidates = LinkedHashMap<Pair<String, String>, MutableList<IndexHit>>()
        for (hit in kept) {
            val root = showRootOf(hit, prefs.hintsOf(hit.remote)) ?: continue
            candidates.getOrPut(hit.remote to root) { ArrayList() } += hit
        }
        val cards = ArrayList<CloudCard>()
        val claimed = HashSet<String>()
        val seriesFolders = ArrayList<Pair<String, String>>()
        for ((place, group) in candidates) {
            val (remote, root) = place
            val hints = prefs.hintsOf(remote)
            val children = group.mapNotNull { childBelow(root, it.path) }.distinct()
            RcloneSeriesFolder.detect(root, children, group, RcloneHints.effective(hints, root)) ?: continue
            val card = seriesFolderCard(remote, root, group, hints, group.minOf(::rank)) ?: continue
            cards += card
            seriesFolders += place
            group.forEach { claimed += key(it) }
        }

        // 2 and 3. The rest: episodes group by title, everything else is a film.
        val rest = kept.filter { key(it) !in claimed }
        val view = RcloneTitles.group(rest)
        for (group in view.series) {
            val episodes = group.episodes
            val first = episodes.first().hit
            cards += CloudCard(
                id = RclonePlaylistRefs.seriesRef(group.remote, group.key).encode(),
                kind = CloudCardKind.Series,
                remote = group.remote,
                path = first.path,
                title = group.title,
                year = group.year,
                episodes = episodes.take(EPISODE_CAP).map { CloudEpisode(it.season, it.episode, it.hit.remote, it.hit.path) },
                episodesTruncated = episodes.size > EPISODE_CAP,
                anchor = first,
                rank = group.seasons.flatMap { it.second }.minOf { rank(it.hit) },
            )
        }
        for (hit in view.movies) cards += movieCard(hit, rank(hit))

        // 4. Plain folders.
        for ((remote, folder) in folders.distinct()) {
            if (remote !in remotes || RcloneExclude.isExcluded(folder, prefs.excluded(remote))) continue
            if (seriesFolders.any { (r, s) -> r == remote && (s == folder || s.startsWith("$folder/") || folder.isEmpty()) }) continue
            val below = kept.filter { it.remote == remote && (folder.isEmpty() || it.path.startsWith("$folder/")) }
            cards += folderCard(remote, folder, below.minOfOrNull(::rank) ?: Int.MAX_VALUE, below.size)
        }
        return cards.sortedBy { it.rank }
    }

    private fun key(hit: IndexHit) = hit.remote + "\u0000" + hit.path

    /** The first folder name of [path] below [root], or null for a file right in [root]. */
    private fun childBelow(root: String, path: String): String? {
        val rest = if (root.isEmpty()) path else path.removePrefix("$root/")
        return if ('/' in rest) rest.substringBefore('/') else null
    }

    /**
     * The folder [hit] would be a series file of: under a Series or Anime hint the hinted folder (or its child, when the
     * hinted folder is a collection of shows); else the folder above the season folders; else the folder of a file that
     * parses as an episode (to be confirmed by [RcloneSeriesFolder.detect]). Null for a plain film.
     */
    private fun showRootOf(hit: IndexHit, hints: Map<String, FolderHint>): String? {
        val parent = RclonePaths.parent(hit.path)
        val hintFolder = RcloneHints.effectivePath(hints, parent)
        val hint = hintFolder?.let { hints[it] }
        if (hintFolder != null && (hint == FolderHint.Series || hint == FolderHint.Anime)) {
            val below = if (hintFolder.isEmpty()) parent else parent.removePrefix(hintFolder).trimStart('/')
            if (below.isEmpty()) return hintFolder
            val first = below.substringBefore('/')
            return if (RcloneSeriesFolder.isSeriesPart(first)) hintFolder else RclonePaths.join(hintFolder, first)
        }
        var folder = parent
        var sawSeason = false
        while (folder.isNotEmpty() && RcloneSeriesFolder.isSeriesPart(RclonePaths.name(folder))) {
            if (RcloneSeriesFolder.isSeasonFolder(RclonePaths.name(folder))) sawSeason = true
            folder = RclonePaths.parent(folder)
        }
        if (sawSeason && folder.isNotEmpty()) return folder
        return if (hit.episode != null && parent.isNotEmpty()) parent else null
    }

    /** One Series card for a detected folder, numbered the way its title page numbers it (see RclonePlaylist.loadFolder). */
    private fun seriesFolderCard(remote: String, root: String, files: List<IndexHit>, hints: Map<String, FolderHint>, rank: Int): CloudCard? {
        val adjusted = files.map { RcloneHints.adjust(it, RcloneHints.effective(hints, RclonePaths.parent(it.path)) ?: FolderHint.Series) }
        val entries = RclonePlaylists.seriesEntries("", adjusted).ifEmpty { RclonePlaylists.folderEntries(adjusted, null) }
        if (entries.isEmpty()) return null
        val name = RclonePaths.name(root).ifEmpty { remote }
        val parsed = RcloneNameParser.parse(name)
        return CloudCard(
            id = RclonePlaylistRefs.folderRef(remote, root, null, hinted = true).encode(),
            kind = CloudCardKind.Series,
            remote = remote,
            path = root,
            title = parsed.title.ifBlank { name },
            year = parsed.year,
            episodes = entries.take(EPISODE_CAP).map { CloudEpisode(it.season, it.episode, it.hit.remote, it.hit.path) },
            episodesTruncated = entries.size > EPISODE_CAP,
            anchor = entries.first().hit,
            rank = rank,
        )
    }

    /** An archive file (zip, rar, 7z...) as a card of its own: named by its file name, opened like a video. */
    fun archiveCard(hit: IndexHit, rank: Int = Int.MAX_VALUE): CloudCard = CloudCard(
        id = RcloneItemRef(hit.remote, hit.path).encode(),
        kind = CloudCardKind.Movie,
        remote = hit.remote,
        path = hit.path,
        title = hit.name,
        year = hit.year,
        anchor = hit,
        rank = rank,
    )

    private fun movieCard(hit: IndexHit, rank: Int): CloudCard {
        val fromName = hit.title?.takeIf { it.isNotBlank() }
        val folderName = RclonePaths.name(RclonePaths.parent(hit.path))
        // A file whose name says nothing ("movie.mkv") is named by the folder it sits in.
        val weak = fromName == null || RcloneLookupNames.isWeak(fromName)
        val folderParsed = if (weak && folderName.isNotEmpty()) RcloneNameParser.parse(folderName) else null
        val title = if (folderParsed != null && folderParsed.title.isNotBlank()) folderParsed.title else fromName ?: hit.name
        return CloudCard(
            id = RcloneItemRef(hit.remote, hit.path).encode(),
            kind = CloudCardKind.Movie,
            remote = hit.remote,
            path = hit.path,
            title = title,
            year = hit.year ?: folderParsed?.year,
            anchor = hit,
            rank = rank,
        )
    }

    private fun folderCard(remote: String, folder: String, rank: Int, videoCount: Int = 0): CloudCard {
        val name = RclonePaths.name(folder).ifEmpty { remote }
        return CloudCard(
            id = RcloneCloudIds.folderId(remote, folder),
            kind = CloudCardKind.Folder,
            remote = remote,
            path = folder,
            title = name,
            year = null,
            rank = rank,
            videoCount = videoCount,
        )
    }

    /**
     * Reads the index of [remotes] (the remotes the user has switched ON; the code has no per-remote "hidden" flag, see
     * API-A.md) and builds the cards: pages [RcloneIndexing.recentVideos] until [maxFiles] rows, plus the root folders of
     * each remote as Folder candidates. Index only, no rclone call; empty when [remotes] is empty.
     */
    suspend fun load(remotes: List<String>, maxFiles: Int = DEFAULT_MAX_FILES): List<CloudCard> {
        if (remotes.isEmpty()) return emptyList()
        val perRemote = remotes.map { remote ->
            val rows = ArrayList<IndexHit>()
            var offset = 0
            while (rows.size < maxFiles) {
                val page = RcloneIndexing.recentVideos(remote, offset, PAGE)
                rows += page
                offset += page.size
                if (page.size < PAGE) break
            }
            rows
        }
        // Remotes interleave, newest first of each, so no remote's whole list ranks above another's.
        val merged = ArrayList<IndexHit>()
        var at = 0
        while (merged.size < maxFiles && perRemote.any { at < it.size }) {
            perRemote.forEach { list -> if (at < list.size && merged.size < maxFiles) merged += list[at] }
            at++
        }
        val folders = remotes.flatMap { remote ->
            RcloneIndexing.childFolders(remote, "", 0, ROOT_FOLDERS).map { remote to it }
        }
        return build(merged, folders, remotes)
    }

    /**
     * The card of one video file: a Movie card. A file that parses as an episode gives the Series card of its title
     * (the id the file opens under, see [IndexHit.toMetaPreview]) holding only this file; [build] over the index rows
     * gives the whole series.
     */
    fun cardForFile(hit: IndexHit, rank: Int = Int.MAX_VALUE): CloudCard {
        val episode = hit.episode
        val key = RcloneNameParser.normalizeTitle(hit.title?.takeIf { it.isNotBlank() } ?: hit.name)
        if (episode != null && key.isNotEmpty() && RcloneNameParser.parse(hit.name).episode != null) {
            return CloudCard(
                id = RclonePlaylistRefs.seriesRef(hit.remote, key).encode(),
                kind = CloudCardKind.Series,
                remote = hit.remote,
                path = hit.path,
                title = hit.title?.takeIf { it.isNotBlank() } ?: hit.name,
                year = hit.year,
                episodes = listOf(CloudEpisode(hit.season ?: 1, episode, hit.remote, hit.path)),
                anchor = hit,
                rank = rank,
            )
        }
        return movieCard(hit, rank)
    }

    /**
     * The card of a folder of the browser: a Series card when [RcloneSeriesFolder.detect] says so (walks the index, capped
     * at [EPISODE_CAP] files and [RclonePlaylists.MAX_FOLDERS] folders), else a Folder card. Never null.
     */
    suspend fun cardForFolder(remote: String, folder: String): CloudCard =
        cardForFolder(remote, folder, { RcloneFolderSource.children(remote, it) }, RcloneBrowsePrefs.state.value)

    /** [cardForFolder] with the folder reader and the prefs given (tests, and callers that already hold a listing). */
    suspend fun cardForFolder(
        remote: String,
        folder: String,
        children: suspend (String) -> IndexChildren,
        prefs: RcloneBrowseState,
    ): CloudCard {
        val top = children(folder)
        val tree = RclonePlaylists.collectCapped(folder, EPISODE_CAP) { if (it == folder) top else children(it) }.hits
        val hints = prefs.hintsOf(remote)
        val why = RcloneSeriesFolder.detect(folder, top.folders, tree, RcloneHints.effective(hints, folder))
        val series = if (why != null) seriesFolderCard(remote, folder, tree, hints, 0) else null
        return series ?: folderCard(remote, folder, Int.MAX_VALUE, tree.size)
    }

    /** True when [id] is a cloud card id (every card id, folder ones included, is an "rclone:" id). */
    fun isCloudCardId(id: String?): Boolean = RcloneItemRef.parse(id) != null

    const val DEFAULT_MAX_FILES = 20_000
    private const val PAGE = 1000
    private const val ROOT_FOLDERS = 500
}

/**
 * The library entry of [this] card, the way a Downloaded entry is built ([com.nuvio.app.features.library.buildDownloadedSections]):
 * name, poster, year, genres from [meta] (the enriched metadata, null until it arrived). [LibraryItem.id] is [CloudCard.id],
 * [LibraryItem.type] is [CloudCardKind.libraryType]. No imdb/tmdb/trakt id is set, so the Trakt mirror skips it (see API-A.md).
 * [LibraryItem.savedAtEpochMs] is [CloudCard.addedAtEpochMs], else an order made from [CloudCard.rank] (newest sorts first).
 */
internal fun CloudCard.toLibraryItem(meta: StoredOfflineMeta? = null): LibraryItem = LibraryItem(
    id = id,
    type = kind.libraryType,
    name = meta?.title?.takeIf { it.isNotBlank() } ?: title,
    poster = meta?.poster,
    banner = meta?.background,
    logo = meta?.logo,
    description = meta?.description,
    releaseInfo = meta?.releaseInfo?.takeIf { it.isNotBlank() } ?: year?.toString(),
    imdbRating = meta?.imdbRating,
    genres = meta?.genres.orEmpty(),
    posterShape = PosterShape.Poster,
    savedAtEpochMs = addedAtEpochMs.takeIf { it > 0 } ?: (RANK_BASE_MS - rank.coerceAtMost(Int.MAX_VALUE - 1)),
)

/** Larger than any real timestamp, so a rank-made [LibraryItem.savedAtEpochMs] never collides with one. */
private const val RANK_BASE_MS = 4_000_000_000_000L
