package com.nuvio.app.features.rclone

import com.nuvio.app.features.streams.AddonStreamGroup
import com.nuvio.app.features.streams.RCLONE_ADDON_ID
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamProxyHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToLong

/** What a title page asks for: a movie, or one episode of a series. */
internal data class RcloneStreamQuery(
    val title: String,
    val year: Int?,
    val season: Int?,
    val episode: Int?,
    /** The catalogue id of the title (IMDb "tt...", "tmdb:..", "kitsu:.."), compared with the index's matched id. */
    val metaId: String? = null,
) {
    val isEpisode: Boolean get() = episode != null
}

/** One file that fits the query, with what ranks it. */
internal class RcloneStreamMatch(val hit: IndexHit, val yearScore: Int, val byId: Boolean)

/**
 * Decides which indexed files belong to a title page. Pure and local: the index query only narrows the rows by an
 * exact normalised title (or matched id), and this class makes the final call, so the rules are unit-tested.
 */
internal object RcloneStreamMatcher {
    private const val MAX_MATCHES = 12

    /**
     * The normalised spellings a title is searched under: as written, without a leading "the", and with "and" dropped
     * ("Tom & Jerry" normalises to "tom jerry", the file says "Tom and Jerry"). The same set is used on both sides.
     */
    fun titleKeys(title: String): Set<String> {
        val base = RcloneNameParser.normalizeTitle(title)
        if (base.isEmpty()) return emptySet()
        val out = LinkedHashSet<String>()
        fun add(value: String) {
            val v = value.trim()
            if (v.isNotEmpty()) out += v
        }
        val variants = LinkedHashSet<String>()
        variants += base
        variants += base.removePrefix("the ")
        if (!base.startsWith("the ")) variants += "the $base"
        for (v in variants) {
            add(v)
            add(v.replace(" and ", " "))
        }
        return out
    }

    /** Null when [hit] is not a file for [query]; otherwise how well it fits. */
    fun match(query: RcloneStreamQuery, hit: IndexHit): RcloneStreamMatch? {
        val keys = titleKeys(query.title)
        val hitKey = hit.title?.let(RcloneNameParser::normalizeTitle).orEmpty()
        if (hitKey.isEmpty() || hitKey !in keys) return null
        return if (query.isEpisode) matchEpisode(query, hit, false) else matchMovie(query, hit, false)
    }

    /** A file the index says is this title (matched id): only the season and episode (or nothing, for a movie) must agree. */
    fun matchById(query: RcloneStreamQuery, hit: IndexHit): RcloneStreamMatch? =
        if (query.isEpisode) matchEpisode(query, hit, true) else matchMovie(query, hit, true)

    private fun matchMovie(query: RcloneStreamQuery, hit: IndexHit, byId: Boolean): RcloneStreamMatch? {
        // A file named for an episode is not the film of the same name.
        if (hit.season != null || hit.episode != null) return null
        val wanted = query.year
        val found = hit.year
        val score = when {
            byId -> 3
            wanted == null || found == null -> 1
            found == wanted -> 3
            abs(found - wanted) <= 1 -> 2
            else -> return null
        }
        return RcloneStreamMatch(hit, score, byId)
    }

    private fun matchEpisode(query: RcloneStreamQuery, hit: IndexHit, byId: Boolean): RcloneStreamMatch? {
        if (hit.episode != query.episode) return null
        val wantedSeason = query.season
        val seasonFits = when {
            hit.season != null -> wantedSeason == null || hit.season == wantedSeason
            // "Show - 05" style names carry no season: they stand for season 1.
            else -> wantedSeason == null || wantedSeason == 1
        }
        if (!seasonFits) return null
        // A request without a season takes only season 1 or season-less files, never another season's episode.
        if (wantedSeason == null && hit.season != null && hit.season != 1) return null
        return RcloneStreamMatch(hit, if (byId) 3 else 2, byId)
    }

    /** The files that fit, best first: matched id, then year, then resolution, then size. Capped. */
    fun rank(query: RcloneStreamQuery, candidates: List<IndexHit>): List<RcloneStreamMatch> {
        return candidates
            .mapNotNull { hit -> match(query, hit) }
            .sortedWith(
                compareByDescending<RcloneStreamMatch> { it.yearScore }
                    .thenByDescending { resolutionRank(it.hit.badges) }
                    .thenByDescending { it.hit.size }
                    .thenBy { it.hit.path },
            )
            .take(MAX_MATCHES)
    }

    /** Candidates found through their matched id first, then the ones found by title that the id lookup did not return. */
    fun rankWithIds(query: RcloneStreamQuery, byIdCandidates: List<IndexHit>, byTitleCandidates: List<IndexHit>): List<RcloneStreamMatch> {
        val idMatches = byIdCandidates.mapNotNull { matchById(query, it) }
        val taken = idMatches.mapTo(HashSet()) { it.hit.remote + "\u0000" + it.hit.path }
        val titleMatches = rank(query, byTitleCandidates.filter { (it.remote + "\u0000" + it.path) !in taken })
        val ordered = idMatches.sortedWith(
            compareByDescending<RcloneStreamMatch> { resolutionRank(it.hit.badges) }
                .thenByDescending { it.hit.size }
                .thenBy { it.hit.path },
        )
        return (ordered + titleMatches).take(MAX_MATCHES)
    }

    private fun resolutionRank(badges: String): Int = when {
        "2160p" in badges -> 4
        "1080p" in badges -> 3
        "720p" in badges -> 2
        "576p" in badges || "480p" in badges -> 1
        else -> 0
    }

    /** "rclone · remote:path · 2160p HDR HEVC · 12.1 GB"; a part that is empty is left out. */
    fun label(hit: IndexHit): String =
        listOf("rclone", "${hit.remote}:${hit.path}", hit.badges.trim(), formatSize(hit.size))
            .filter { it.isNotEmpty() }
            .joinToString(" · ")

    /** "remote:path · 2160p HDR HEVC · 12.1 GB", the second line of a stream row. */
    fun detail(hit: IndexHit): String =
        listOf("${hit.remote}:${hit.path}", hit.badges.trim(), formatSize(hit.size))
            .filter { it.isNotEmpty() }
            .joinToString(" · ")

    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return ""
        val gb = 1024.0 * 1024 * 1024
        val mb = 1024.0 * 1024
        return if (bytes >= gb) "${oneDecimal(bytes / gb)} GB" else "${(bytes / mb).roundToLong().coerceAtLeast(1)} MB"
    }

    private fun oneDecimal(value: Double): String {
        val tenths = (value * 10).roundToLong()
        return "${tenths / 10}.${tenths % 10}"
    }
}

/**
 * The stream list's rclone source. It reads the local index only; the one thing that is not an index read is asking
 * the running read-only rclone server for the file's address, which is local too.
 */
internal object RcloneStreamSource {
    private const val CANDIDATE_LIMIT = 400

    /**
     * The group of matching files for a title page, or null when the setting is off, nothing is indexed, nothing matches
     * or rclone is not usable. Never throws: a broken index must not break the stream list.
     */
    suspend fun group(query: RcloneStreamQuery, streamType: String): AddonStreamGroup? {
        // No selected remote (no rclone config): return before the settings or the index are read.
        if (RcloneLibrary.activeRemotes.value.isEmpty() || query.title.isBlank() || !RcloneLibrary.showInStreams()) return null
        return try {
            val indexed = RcloneIndexing.indexedRemotes()
            if (indexed.isEmpty()) return null
            // rclone must be up for the playback address; this also gives the selected remotes.
            val selected = RcloneLibrary.selectedRemotesForIndex().filter { it in indexed }
            if (selected.isEmpty()) return null
            val keys = RcloneStreamMatcher.titleKeys(query.title)
            val (byId, byTitle) = withContext(Dispatchers.Default) {
                RcloneIndexing.candidatesFor(keys, query.metaId, selected, CANDIDATE_LIMIT)
            }
            val matches = RcloneStreamMatcher.rankWithIds(query, byId, byTitle)
            if (matches.isEmpty()) return null
            val streams = matches.mapNotNull { streamFor(it.hit, streamType) }
            if (streams.isEmpty()) null else AddonStreamGroup(addonName = RCLONE_ADDON_ID, addonId = RCLONE_ADDON_ID, streams = streams)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** The one stream of a file opened from Discover; null when the file is not in the index or rclone cannot serve it. */
    suspend fun groupForFile(ref: RcloneItemRef, streamType: String): AddonStreamGroup? = try {
        val indexed = RcloneIndexing.video(ref.remote, ref.path)
        // A file of a folder the index does not hold yet (Discover's live view) has no row: its name and the cached listing stand in.
        val hit = indexed ?: RcloneLive.hitFor(ref)
        val stream = streamFor(hit, streamType, live = indexed == null)
        stream?.let { AddonStreamGroup(addonName = RCLONE_ADDON_ID, addonId = RCLONE_ADDON_ID, streams = listOf(it)) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    internal suspend fun streamFor(hit: IndexHit, streamType: String, live: Boolean = false): StreamItem? {
        RcloneTracking.remember(hit)
        val folder = RclonePaths.parent(hit.path)
        val base = hit.name.substringBeforeLast('.')
        // Not indexed: null lets playback read the folder's sidecar names itself (the listing the live view just cached).
        val subtitleNames = if (live) null else RcloneIndexing.subtitleNames(hit.remote, folder, base)
        val playback = RcloneLibrary.playback(hit.remote, hit.path, subtitleNames) ?: return null
        return StreamItem(
            // Same layout as the downloaded copy: the file name on top, where it is and what it is under it.
            name = hit.name,
            description = RcloneStreamMatcher.detail(hit),
            url = playback.url,
            addonName = RCLONE_ADDON_ID,
            addonId = RCLONE_ADDON_ID,
            streamType = streamType,
            behaviorHints = StreamBehaviorHints(
                videoSize = hit.size.takeIf { it > 0 },
                filename = hit.name,
                proxyHeaders = StreamProxyHeaders(request = playback.headers),
            ),
            externalSubtitles = playback.subtitles,
        )
    }
}
