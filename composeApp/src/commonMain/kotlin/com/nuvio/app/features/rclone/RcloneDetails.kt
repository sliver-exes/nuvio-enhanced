package com.nuvio.app.features.rclone

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import kotlinx.coroutines.CancellationException

/**
 * The title page of a cloud file opened from Discover. The page appears at once from what the index knows (parsed name,
 * year, where the file is). Only then is the metadata looked up online ([RcloneArt.lookup], cached, size-limited), and
 * when the service gives an IMDb id the full metadata of that title is loaded the way any title page does it. Rows in
 * lists never trigger this: it runs when a video's page is opened.
 */
internal object RcloneDetails {
    /** Instant, local: the page without any lookup. */
    suspend fun baseMeta(ref: RcloneItemRef): MetaDetails {
        if (RclonePlaylistRefs.isPlaylist(ref)) {
            // A series group or a folder queue: a series page whose episodes are the files, in order.
            val playlist = RclonePlaylist.load(ref)
            return if (playlist != null) RclonePlaylist.meta(ref, playlist) else MetaDetails(id = ref.encode(), type = "series", name = ref.remote)
        }
        val hit = RcloneIndexing.video(ref.remote, ref.path) ?: RcloneLive.hitFor(ref)
        val name = hit?.name ?: RclonePaths.name(ref.path)
        val parsed = RcloneNameParser.parse(name)
        val where = "${ref.remote}:${ref.path}"
        return MetaDetails(
            id = ref.encode(),
            type = "movie",
            name = hit?.let(::cloudDisplayName) ?: parsed.title.ifBlank { name },
            releaseInfo = parsed.year?.toString(),
            description = where,
        )
    }

    /** The page with the looked-up title, poster and (when known) the full metadata; [base] when nothing is found. */
    suspend fun enrich(base: MetaDetails, ref: RcloneItemRef): MetaDetails {
        if (RclonePlaylistRefs.isPlaylist(ref)) return enrichPlaylist(base, ref)
        val name = RclonePaths.name(ref.path)
        val match = RcloneArt.lookup(ref.remote, ref.path, name) ?: return base
        // The lookup wrote the matched id to the index; Save and Trakt read the title from there.
        RcloneTracking.remember(ref.remote, ref.path)
        val full = match.imdb?.let { imdb ->
            try {
                MetaDetailsRepository.fetch(
                    type = if (match.media == ArtMedia.Movie) "movie" else "series",
                    id = imdb,
                    cacheResult = false,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        val title = match.title
        val year = match.year?.toString() ?: base.releaseInfo
        return (full ?: base).copy(
            // Always the file's own id and a single playable item: the page plays this file, whatever the title is.
            id = base.id,
            type = "movie",
            name = title,
            poster = full?.poster ?: match.posterUrl ?: base.poster,
            releaseInfo = full?.releaseInfo ?: year,
            imdbId = match.imdb ?: full?.imdbId,
            description = listOfNotNull(full?.description, base.description).joinToString("\n\n").ifEmpty { null },
            videos = emptyList(),
            hasScheduledVideos = false,
            defaultVideoId = null,
            seasonPosters = emptyMap(),
        )
    }

    /**
     * A series group is looked up by its first file, like any file; a folder queue is not a title and stays as it is.
     * The episodes of [base] are kept: the page still plays the index's own list.
     */
    private suspend fun enrichPlaylist(base: MetaDetails, ref: RcloneItemRef): MetaDetails {
        if (RclonePlaylistRefs.parse(ref) !is RclonePlaylistRef.Series) return base
        val anchor = RclonePlaylist.load(ref)?.entries?.firstOrNull()?.hit ?: return base
        val match = RcloneArt.lookup(ref.remote, anchor.path, anchor.name) ?: return base
        val full = match.imdb?.let { imdb ->
            try {
                MetaDetailsRepository.fetch(type = "series", id = imdb, cacheResult = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
        return base.copy(
            name = match.title,
            poster = full?.poster ?: match.posterUrl ?: base.poster,
            background = full?.background ?: base.background,
            logo = full?.logo ?: base.logo,
            releaseInfo = full?.releaseInfo ?: match.year?.toString() ?: base.releaseInfo,
            imdbId = match.imdb ?: full?.imdbId,
            genres = full?.genres ?: base.genres,
            description = listOfNotNull(full?.description, base.description).joinToString("\n\n").ifEmpty { null },
        )
    }
}
