package com.nuvio.app.features.anilist

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Finds the AniList media behind a content id (`kitsu:`, `mal:`, `anidb:`, `anilist:` or any alias of
 * a library entry). Library entries are answered from the synced projection without a request; other
 * anime ids use anonymous AniList queries. Results, including misses, are cached for the session.
 */
internal class AniListMediaLookup(
    private val api: AniListApiClient,
    private val resolver: AniListIdResolver,
    private val projection: () -> AniListProjection,
) {
    private val lock = Mutex()
    private val cache = mutableMapOf<String, AniListMedia?>()

    suspend fun find(contentIds: List<String>): AniListMedia? =
        contentIds.asSequence().map(String::trim).filter(String::isNotEmpty).distinct().firstNotNullOfOrNull { findOne(it) }

    private suspend fun findOne(contentId: String): AniListMedia? {
        val key = contentId.lowercase()
        val current = projection()
        current.mediaIdFor(key)?.let(current.entryByMediaId::get)?.media?.let { return it }
        val animeId = parseAniListAnimeVideoId(contentId) ?: return null
        lock.withLock { if (cache.containsKey(key)) return cache[key] }
        val media = try {
            val mediaId = resolver.animeIdToAniList(animeId.prefix, animeId.id, snapshot = null)
            mediaId?.let { api.mediaById(null, it)?.first }
        } catch (error: CancellationException) {
            throw error
        } catch (_: AniListNotFoundException) {
            null
        } catch (_: Exception) {
            return null // transient failure: do not cache, retry on the next visit
        }
        lock.withLock {
            if (cache.size >= CACHE_SIZE) cache.clear()
            cache[key] = media
        }
        return media
    }

    private companion object {
        const val CACHE_SIZE = 64
    }
}
