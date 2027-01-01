package com.nuvio.app.features.rclone

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.RCLONE_ADDON_ID
import kotlinx.coroutines.CancellationException

/** A playlist of cloud files (a series in index order, or a folder, in order or shuffled), read from the index. */
internal class ResolvedPlaylist(val title: String, val year: Int?, val entries: List<PlaylistEntry>)

/**
 * Title page and streams of a playlist id (see [RclonePlaylistRefs]). The page is a series page whose episodes are the
 * playlist entries, so the player's next-episode logic plays the list in order and its Next button works. The stream
 * of an entry is the file's own serve address. Index reads only.
 */
internal object RclonePlaylist {
    private const val SERIES_CANDIDATES = 2000
    private const val FOLDER_LIMIT = 1000

    suspend fun load(ref: RcloneItemRef): ResolvedPlaylist? = try {
        when (val list = RclonePlaylistRefs.parse(ref)) {
            null -> null
            is RclonePlaylistRef.Series -> loadSeries(list)
            is RclonePlaylistRef.Folder -> loadFolder(list)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private suspend fun loadSeries(list: RclonePlaylistRef.Series): ResolvedPlaylist? {
        val keys = RcloneStreamMatcher.titleKeys(list.key)
        val (_, byTitle) = RcloneIndexing.candidatesFor(keys, null, listOf(list.remote), SERIES_CANDIDATES)
        val excluded = RcloneBrowsePrefs.excluded(list.remote)
        val hits = byTitle.filter {
            RcloneNameParser.normalizeTitle(it.title.orEmpty()) in keys && !RcloneExclude.isExcluded(it.path, excluded)
        }
        val entries = RclonePlaylists.seriesEntries(list.key, hits)
        if (entries.isEmpty()) return null
        val first = entries.first().hit
        return ResolvedPlaylist(first.title?.takeIf { it.isNotBlank() } ?: first.name, hits.mapNotNull { it.year }.minOrNull(), entries)
    }

    private suspend fun loadFolder(list: RclonePlaylistRef.Folder): ResolvedPlaylist? {
        val excluded = RcloneBrowsePrefs.excluded(list.remote)
        val hits = (if (list.flat) RcloneSiblings.direct(list.folder, FOLDER_LIMIT) { RcloneFolderSource.children(list.remote, it) } // fork:cloud:siblings
            else RclonePlaylists.collect(list.folder, FOLDER_LIMIT) { RcloneFolderSource.children(list.remote, it) })
            .filterNot { RcloneExclude.isExcluded(it.path, excluded) }
        if (hits.isEmpty()) return null
        val name = RclonePaths.name(list.folder).ifEmpty { list.remote }
        if (list.hinted) {
            // A folder marked Series or Anime: one show, numbered as the hint reads the names.
            val hints = RcloneBrowsePrefs.state.value.hintsOf(list.remote)
            val adjusted = hits.map {
                // A hinted ref made by cloud detection has no stored hint: it still reads as a Series folder.
                RcloneHints.adjust(it, RcloneHints.effective(hints, RclonePaths.parent(it.path)) ?: FolderHint.Series)
            }
            val entries = RclonePlaylists.seriesEntries("", adjusted)
            if (entries.isNotEmpty()) return ResolvedPlaylist(name, null, entries)
        }
        return ResolvedPlaylist(name, null, RclonePlaylists.folderEntries(hits, list.seed))
    }

    /** The series page for [ref]: every entry is an episode, so the page offers Play and the player offers Next. */
    fun meta(ref: RcloneItemRef, playlist: ResolvedPlaylist): MetaDetails {
        val id = ref.encode()
        val videos = playlist.entries.map { entry ->
            MetaVideo(
                id = "$id:${entry.season}:${entry.episode}",
                title = cloudDisplayName(entry.hit),
                season = entry.season,
                episode = entry.episode,
            )
        }
        return MetaDetails(
            id = id,
            type = "series",
            name = playlist.title,
            releaseInfo = playlist.year?.toString(),
            description = playlist.entries.firstOrNull()?.hit?.let { "${it.remote}:${RclonePaths.parent(it.path)}" },
            videos = videos,
            defaultVideoId = (RclonePlaylistRefs.parse(ref)?.focus?.let { (season, episode) -> "$id:$season:$episode" }
                ?.takeIf { wanted -> videos.any { it.id == wanted } }) ?: videos.firstOrNull()?.id,
        )
    }

    /** The one stream of playlist entry [season]/[episode]; null when the list or the entry is gone. */
    suspend fun streamGroup(ref: RcloneItemRef, season: Int, episode: Int, streamType: String): AddonStreamGroup? {
        val playlist = load(ref) ?: return null
        val entry = RclonePlaylists.entryFor(playlist.entries, season, episode) ?: return null
        val stream = (
            try {
                RcloneStreamSource.streamFor(entry.hit, streamType)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            ) ?: return null
        // The file that follows is read a little in the background, so the next episode starts quickly.
        RclonePlaylists.next(playlist.entries, season, episode)?.let { RclonePreload.warmInBackground(it.hit.remote, it.hit.path) }
        return AddonStreamGroup(addonName = RCLONE_ADDON_ID, addonId = RCLONE_ADDON_ID, streams = listOf(stream))
    }
}
