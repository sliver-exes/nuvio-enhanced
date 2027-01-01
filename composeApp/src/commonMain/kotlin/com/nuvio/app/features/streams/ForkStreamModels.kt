package com.nuvio.app.features.streams


// Fork-only stream model helpers; the hooks in StreamModels.kt (fork:streams:models) lean on them.

const val DOWNLOADED_ADDON_ID = "downloaded"

/** The built-in source that lists indexed rclone files of the title. */
const val RCLONE_ADDON_ID = "rclone"

/** Something to fetch: a URL, torrent, NZB or resolver. Notice rows ("Donation needed.", "Join the Discord") have none. */
fun StreamItem.hasDownloadSource(): Boolean =
    !url.isNullOrBlank() || !infoHash.isNullOrBlank() || isUsenet || clientResolve != null || serverTarget != null

/** Failed, timed out or answered with nothing: worth asking the addon again. */
val AddonStreamGroup.needsRetry: Boolean
    get() = !isLoading && (error != null || streams.isEmpty())

val StreamItem.isLocalDownload: Boolean
    get() = addonId == DOWNLOADED_ADDON_ID

val AddonStreamGroup.isLocalDownload: Boolean
    get() = addonId == DOWNLOADED_ADDON_ID

val StreamItem.isRcloneSource: Boolean
    get() = addonId == RCLONE_ADDON_ID

val AddonStreamGroup.isRcloneSource: Boolean
    get() = addonId == RCLONE_ADDON_ID

/** Sources that sit above every addon: the downloaded copy first, then the user's own rclone files. */
internal fun List<AddonStreamGroup>.splitOwnSources(): Pair<List<AddonStreamGroup>, List<AddonStreamGroup>> {
    val (own, others) = partition { it.isLocalDownload || it.isRcloneSource }
    return own.sortedBy { if (it.isLocalDownload) 0 else 1 } to others
}

/** Groups without the streams that name another season, unless [showOtherSeasons]. */
internal fun seasonScopedGroups(groups: List<AddonStreamGroup>, showOtherSeasons: Boolean): List<AddonStreamGroup> =
    if (showOtherSeasons) groups else groups.map { group ->
        if (group.streams.any { it.otherSeason }) group.copy(streams = group.streams.filterNot { it.otherSeason }) else group
    }

/** Streams of the shown addon filter that name another season, whether or not they are shown. */
val StreamsUiState.otherSeasonCount: Int
    get() = groups
        .filter { selectedFilter == null || it.addonId == selectedFilter }
        .sumOf { group -> group.streams.count { it.otherSeason } }

/** Every stream that is not of another season: what auto-play and fallbacks may pick from. */
val StreamsUiState.inSeasonStreams: List<StreamItem>
    get() = groups.flatMap { it.streams }.filterNot { it.otherSeason }

data class SmartAutoPlaySearch(
    val loadedSources: Int,
    val totalSources: Int,
    val candidateSummary: String?,
)
