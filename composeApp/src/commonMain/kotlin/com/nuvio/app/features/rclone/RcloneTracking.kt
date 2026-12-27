package com.nuvio.app.features.rclone

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.tracking.TrackingCatalogReference
import com.nuvio.app.features.tracking.TrackingEpisode
import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingMediaKind
import com.nuvio.app.features.tracking.TrackingMediaReference
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** The catalogue title a cloud file was matched to, in the forms the library and the trackers use. */
internal class RcloneIdentity(
    /** "tt0133093", "tmdb:603" or "anilist:21": what a title page and the library call this title. */
    val catalogId: String,
    /** "movie" or "series". */
    val type: String,
    val ids: TrackingExternalIds,
    val kind: TrackingMediaKind,
)

/** What is known of one matched file at play time. */
internal class RcloneKnownFile(
    val identity: RcloneIdentity,
    val title: String?,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
)

/**
 * Save and Trakt for cloud files. Only a file whose on-the-fly lookup found a title (a matched id in the index) has an
 * identity; a file without one is never scrobbled and is saved under its own cloud id. The player and the external-player
 * hand-off ask [mediaFor] for the tracking reference, so there is one rule for both.
 */
internal object RcloneTracking {
    private val lock = SynchronizedObject()
    private val known = HashMap<String, RcloneKnownFile>()

    /** The identity a stored match id stands for (see [RcloneMatchId]); null when it names no usable title. */
    fun identityOf(matchId: String?, episode: Int?): RcloneIdentity? {
        if (matchId.isNullOrBlank()) return null
        val parts = RcloneMatchId.parse(matchId)
        val imdb = parts["imdb"]?.takeIf { it.startsWith("tt") }
        val tmdb = parts["tmdb"]
        val tmdbMedia = tmdb?.substringBefore(':', "")
        val tmdbId = tmdb?.substringAfter(':', "")?.toLongOrNull()
        val anilist = parts["anilist"]?.toLongOrNull()
        val kind = when {
            anilist != null && tmdbId == null -> TrackingMediaKind.ANIME
            tmdbMedia == "tv" -> TrackingMediaKind.SHOW
            tmdbMedia == "movie" -> TrackingMediaKind.MOVIE
            episode != null -> TrackingMediaKind.SHOW
            else -> TrackingMediaKind.MOVIE
        }
        val catalogId = imdb ?: tmdbId?.let { "tmdb:$it" } ?: anilist?.let { "anilist:$it" } ?: return null
        return RcloneIdentity(
            catalogId = catalogId,
            type = if (kind == TrackingMediaKind.MOVIE) "movie" else "series",
            ids = TrackingExternalIds(imdb = imdb, tmdb = tmdbId, anilist = anilist.takeIf { imdb == null && tmdbId == null }),
            kind = kind,
        )
    }

    /** The reference the trackers get: the matched title's ids, plus the episode for a series file. */
    fun reference(file: RcloneKnownFile, parentMetaId: String, videoId: String?, contentType: String): TrackingMediaReference {
        val isEpisode = file.identity.kind != TrackingMediaKind.MOVIE && file.episode != null
        return TrackingMediaReference(
            kind = file.identity.kind,
            title = file.title?.trim()?.takeIf { it.isNotBlank() },
            year = file.year,
            ids = file.identity.ids,
            episode = if (isEpisode) TrackingEpisode(season = file.season ?: 1, number = checkNotNull(file.episode)) else null,
            catalog = TrackingCatalogReference(contentId = parentMetaId.trim(), contentType = contentType.trim(), videoId = videoId),
        )
    }

    /** A reference no tracker can resolve: no ids and no title, so nothing is sent. */
    fun unresolved(parentMetaId: String, videoId: String?, contentType: String): TrackingMediaReference =
        TrackingMediaReference(
            kind = TrackingMediaKind.MOVIE,
            catalog = TrackingCatalogReference(contentId = parentMetaId.trim(), contentType = contentType.trim(), videoId = videoId),
        )

    /** The canonical file key ("rclone:remote:path") of either id form a cloud file plays under, or null for any other id. */
    fun fileKey(id: String?): String? {
        if (id == null) return null
        RcloneItemRef.parse(id)?.let { return it.encode() }
        RclonePaths.parseVideoId(id)?.let { (remote, path) -> return RcloneItemRef(remote, path).encode() }
        return null
    }

    /** Remembers what the index says about [hit] so the player can name the title without a suspend call. */
    fun remember(hit: IndexHit) {
        val key = RcloneItemRef(hit.remote, hit.path).encode()
        val identity = identityOf(hit.matchId, hit.episode)
        synchronized(lock) {
            if (identity == null) {
                known.remove(key)
            } else {
                known[key] = RcloneKnownFile(identity, hit.title, hit.year, hit.season, hit.episode)
            }
        }
    }

    /** Reads the file's row from the local index and remembers it. */
    suspend fun remember(remote: String, path: String) {
        RcloneIndexing.video(remote, path)?.let { remember(it) }
    }

    fun knownFile(key: String): RcloneKnownFile? = synchronized(lock) { known[key] }

    /**
     * The tracking reference for a playback whose ids are cloud ids; null when neither id is one (the caller builds the
     * reference as for any title). A cloud file that was never matched gets [unresolved].
     */
    fun mediaFor(parentMetaId: String, videoId: String?, contentType: String): TrackingMediaReference? {
        // A download of a matched file is stored under the real catalogue id (parentMetaId) with the cloud id only as its
        // video id: it is scrobbled as that title through the normal path, not taken over as a cloud file.
        val key = fileKey(parentMetaId) ?: fileKey(videoId)?.takeIf { RcloneItemRef.isRcloneId(parentMetaId) } ?: return null
        val file = knownFile(key) ?: return unresolved(parentMetaId, videoId, contentType)
        return reference(file, parentMetaId, videoId, contentType)
    }

    /** The page's title as the library should save it: the matched catalogue title for a matched file, else the page itself. */
    fun saveTarget(meta: MetaDetails): MetaDetails {
        val file = fileKey(meta.id)?.let(::knownFile) ?: return meta
        return meta.copy(id = file.identity.catalogId, type = file.identity.type)
    }

    /** For tests. */
    internal fun forget() = synchronized(lock) { known.clear() }
}
