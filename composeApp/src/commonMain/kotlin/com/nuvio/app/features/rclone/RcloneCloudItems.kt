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
) {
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

    /**
     * Series if (a) [hint] is Series or Anime, or (b) some child folder of [folder] is a season folder (the season regex
     * of [RcloneLookupNames.seriesFolder]) and [tree] holds videos that parse as episodes, or (c) at least
     * [MIN_EPISODE_FILES] videos directly in [folder] parse as episodes of one title. [tree] is every video found by the
     * capped walk below [folder] ([RclonePlaylists.collectCapped]). Null when none holds.
     */
    fun detect(folder: String, childFolders: List<String>, tree: List<IndexHit>, hint: FolderHint?): Why? {
        TODO("step 2")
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
     * ([RcloneIndexDedupe.byNameAndSize] with [remotes] as the order). Sorted by [CloudCard.rank].
     */
    fun build(
        hits: List<IndexHit>,
        folders: List<Pair<String, String>>,
        remotes: List<String>,
        prefs: RcloneBrowseState = RcloneBrowsePrefs.state.value,
    ): List<CloudCard> {
        TODO("step 2")
    }

    /**
     * Reads the index of [remotes] (the remotes the user has switched ON; the code has no per-remote "hidden" flag, see
     * API-A.md) and builds the cards: pages [RcloneIndexing.recentVideos] until [maxFiles] rows, plus the root folders of
     * each remote as Folder candidates. Index only, no rclone call; empty when [remotes] is empty.
     */
    suspend fun load(remotes: List<String>, maxFiles: Int = DEFAULT_MAX_FILES): List<CloudCard> {
        TODO("step 2")
    }

    /** The card of one video file (the folder browser opens a file as a Movie, or as an episode: see [IndexHit.toMetaPreview]). */
    fun cardForFile(hit: IndexHit, rank: Int = Int.MAX_VALUE): CloudCard {
        TODO("step 2")
    }

    /**
     * The card of a folder of the browser: a Series card when [RcloneSeriesFolder.detect] says so (walks the index, capped
     * at [EPISODE_CAP] files and [RclonePlaylists.MAX_FOLDERS] folders), else a Folder card. Never null.
     */
    suspend fun cardForFolder(remote: String, folder: String): CloudCard {
        TODO("step 2")
    }

    /** True when [id] is a cloud card id (every card id, folder ones included, is an "rclone:" id). */
    fun isCloudCardId(id: String?): Boolean = RcloneItemRef.parse(id) != null

    const val DEFAULT_MAX_FILES = 20_000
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
