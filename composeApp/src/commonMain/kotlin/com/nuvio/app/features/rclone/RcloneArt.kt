package com.nuvio.app.features.rclone

import co.touchlab.kermit.Logger
import com.nuvio.app.features.library.LibraryClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What the online lookup knows about a file's title. */
internal class RcloneMatchInfo(
    val title: String,
    val year: Int?,
    val media: ArtMedia,
    val posterUrl: String?,
    /** IMDb id ("tt..."), when the service knows it: the title page loads the full metadata with it. */
    val imdb: String?,
)

@Serializable
private data class StoredMatch(
    val source: String,
    val id: String,
    val media: String,
    val title: String,
    val year: Int? = null,
    val posterUrl: String? = null,
    val imdb: String? = null,
    /** The user picked this title in "Not this?"; it needs no confidence check and is never replaced by a lookup. */
    val confirmed: Boolean = false,
) {
    fun candidate() = ArtCandidate(
        source = source,
        id = id,
        media = runCatching { ArtMedia.valueOf(media) }.getOrDefault(ArtMedia.Movie),
        title = title,
        altTitles = emptyList(),
        year = year,
        posterUrl = posterUrl,
    )

    fun info() = RcloneMatchInfo(title, year, candidate().media, posterUrl, imdb)
}

/** One looked-up title, kept in the capped cache. [match] null is a remembered miss (tried again after a day). */
@Serializable
private data class StoredLookup(val at: Long, val match: StoredMatch? = null)

/**
 * The metadata of a file, looked up online ONLY when its title page opens (never for list rows): TMDB, or AniList for
 * anime-looking names. The answer is kept per title in [RcloneDiskCache], which has a size limit, so it is looked up
 * once and then served from disk until the oldest entries make room. The matched id also goes to the index, so the
 * title-page streams find the file by id later.
 */
internal object RcloneArt {
    private val log = Logger.withTag("RcloneArt")
    private val json = Json { ignoreUnknownKeys = true }
    private const val LOOKUP_TIMEOUT_MS = 15_000L
    private const val CORRECTION_RESULTS = 8
    // "No match" is remembered for 7 days so a title the services do not know is not asked about again.
    private const val MISS_TTL_MS = 7L * 24 * 60 * 60 * 1000
    // When every addon failed, the miss is remembered for one hour only.
    internal const val SHORT_MISS_TTL_MS = 60L * 60 * 1000

    private val lookupLock = Mutex()

    /** Test seam: where lookups are cached instead of [RcloneDiskCache]. Null in the app. */
    internal var testStore: RcloneTextStore? = null

    private val store: RcloneTextStore get() = testStore ?: RcloneDiskCache.store

    /** Null when the name is no title, the service knows nothing, or it cannot be reached in time. */
    suspend fun lookup(remote: String, path: String, name: String): RcloneMatchInfo? {
        val parsed = RcloneNameParser.parse(name)
        val query = RcloneLookupNames.query(path, parsed)
        if (RcloneLookupNames.isWeak(query.title)) return null
        if (!isLookupWorthy(path, parsed, query)) return null
        val file = fileFor(query)
        readStored(file)?.let { stored ->
            val match = stored.match
            if (match != null) {
                noteIndex(remote, path, query, match)
                return match.info()
            }
            if (LibraryClock.nowEpochMs() - stored.at < MISS_TTL_MS) return null
        }
        return lookupLock.withLock {
            // Another caller may have stored the answer while this one waited.
            readStored(file)?.match?.let { return@withLock it.info() }
            val found = try {
                withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { RcloneArtOnline.candidates(query) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AddonSearchFailed) {
                // Backdated so that the normal 7-day rule expires it after SHORT_MISS_TTL_MS.
                write(file, StoredLookup(LibraryClock.nowEpochMs() - (MISS_TTL_MS - SHORT_MISS_TTL_MS), null))
                null
            } catch (e: Exception) {
                log.w { "lookup failed: ${e.message?.take(120)}" }
                null
            } ?: return@withLock null
            val best = RcloneMatcher.best(query, found)
            if (best == null) {
                write(file, StoredLookup(LibraryClock.nowEpochMs(), null))
                return@withLock null
            }
            val c = best.candidate
            val imdb = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { runCatching { RcloneArtOnline.imdbIdFor(c) }.getOrNull() }
            val match = StoredMatch(c.source, c.id, c.media.name, c.title, c.year, c.posterUrl, imdb)
            log.i { "matched \"${query.title}\" to ${c.source}:${c.id} at ${(best.confidence * 100).toInt()}%" }
            write(file, StoredLookup(LibraryClock.nowEpochMs(), match))
            noteIndex(remote, path, query, match)
            match.info()
        }
    }

    /**
     * A plain name ("Recording 1.mp4") inside a folder named by a date or a number ("127--29-Mar") is a course or a
     * recording, not a film: it needs a year, an episode or release tags to be searched online ([RcloneMatcher.isTitleLike]).
     */
    internal fun isLookupWorthy(path: String, parsed: RcloneParsedName, query: ArtQuery): Boolean {
        val folder = RclonePaths.name(RclonePaths.parent(path))
        return !RcloneLookupNames.isDatedOrNumbered(folder) || RcloneMatcher.isTitleLike(parsed, query)
    }

    /** Titles for the "Not this?" search: the user's own title and year, best fit first. Empty when nothing is found. */
    suspend fun search(path: String, name: String, title: String, year: Int?): List<ArtCandidate> {
        val base = RcloneLookupNames.query(path, RcloneNameParser.parse(name))
        val query = ArtQuery(title.trim(), year, base.season, base.episode, base.anime)
        if (query.title.isEmpty()) return emptyList()
        val found = try {
            withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { RcloneArtOnline.candidates(query) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w { "correction search failed: ${e.message?.take(120)}" }
            null
        } ?: return emptyList()
        return found.sortedByDescending { RcloneMatcher.confidence(query, it) }.take(CORRECTION_RESULTS)
    }

    /**
     * Stores the title the user picked for this file: the cache answers with it from now on, and the index drops the
     * old id of the file (and of the files that shared its wrong match) for the new, confirmed one.
     */
    suspend fun correct(remote: String, path: String, name: String, candidate: ArtCandidate) {
        val query = RcloneLookupNames.query(path, RcloneNameParser.parse(name))
        val imdb = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { runCatching { RcloneArtOnline.imdbIdFor(candidate) }.getOrNull() }
        val match = StoredMatch(
            candidate.source, candidate.id, candidate.media.name, candidate.title, candidate.year, candidate.posterUrl, imdb,
            confirmed = true,
        )
        write(fileFor(query), StoredLookup(LibraryClock.nowEpochMs(), match))
        noteIndex(remote, path, query, match)
        log.i { "corrected \"${query.title}\" to ${candidate.source}:${candidate.id}" }
    }

    /**
     * What the cache already knows about this file's title: no request, never a lookup. Null for a file that was never
     * looked up (its title page was not opened) and for a remembered miss. Safe to call for a list of rows.
     */
    suspend fun cached(path: String, name: String): RcloneMatchInfo? {
        val query = RcloneLookupNames.query(path, RcloneNameParser.parse(name))
        if (RcloneLookupNames.isWeak(query.title)) return null
        return readStored(fileFor(query))?.match?.info()
    }

    private fun fileFor(query: ArtQuery): String = "rclone/meta/${RcloneListCache.fnv1a64(query.key)}.json"

    private suspend fun readStored(file: String): StoredLookup? = withContext(Dispatchers.Default) {
        store.read(file)?.let { runCatching { json.decodeFromString<StoredLookup>(it) }.getOrNull() }
    }

    private suspend fun write(file: String, value: StoredLookup) = withContext(Dispatchers.Default) {
        store.write(file, json.encodeToString(StoredLookup.serializer(), value))
    }

    /** Hands the matched id to the index so the title-page streams can use it. */
    private suspend fun noteIndex(remote: String, path: String, query: ArtQuery, match: StoredMatch) {
        if (remote.isEmpty()) return // fork:poster:artwork: a bare file name (browser download) has no index row
        RcloneIndexing.setMatch(
            remote = remote,
            path = path,
            normTitle = RcloneNameParser.normalizeTitle(query.title),
            year = query.year,
            matchId = RcloneMatchId.encode(match.candidate(), match.imdb).let { if (match.confirmed) RcloneMatchId.confirm(it) else it },
            replace = match.confirmed,
        )
    }
}
