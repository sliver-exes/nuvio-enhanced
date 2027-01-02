package com.nuvio.app.features.watchprogress

import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.features.tracking.WatchProgressSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CachedNextUpItem(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
    val videoId: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val pauseDescription: String? = null,
    val released: String? = null,
    val hasAired: Boolean = true,
    val lastWatched: Long,
    val sortTimestamp: Long,
    val seedSeason: Int? = null,
    val seedEpisode: Int? = null,
    val isReleaseAlert: Boolean = false,
    val isNewSeasonRelease: Boolean = false,
)

@Serializable
data class CachedInProgressItem(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
    val videoId: String,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
    val pauseDescription: String? = null,
    val position: Long,
    val duration: Long,
    val lastWatched: Long,
    val progressPercent: Float? = null,
    val progressKey: String? = null,
)

internal fun CachedInProgressItem.resolvedProgressKey(): String =
    progressKey?.takeIf(String::isNotBlank)
        ?: buildWatchProgressKey(
            contentId = contentId,
            seasonNumber = season,
            episodeNumber = episode,
        )

@Serializable
private data class CachedEnrichmentPayload(
    val nextUp: List<CachedNextUpItem> = emptyList(),
    val inProgress: List<CachedInProgressItem> = emptyList(),
)

internal object ContinueWatchingEnrichmentCache {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private const val storageKey = "cw_enrichment_cache"
    private val cacheLock = SynchronizedObject()
    private val cachedPayloads = mutableMapOf<CacheScope, CachedEnrichmentPayload?>()
    private val _generation = MutableStateFlow(0)
    val generation: StateFlow<Int> = _generation.asStateFlow()
    private val _savedVersion = MutableStateFlow(0)
    val savedVersion: StateFlow<Int> = _savedVersion.asStateFlow()

    fun getNextUpSnapshot(
        profileId: Int,
        source: WatchProgressSource,
    ): List<CachedNextUpItem> =
        loadPayload(profileId = profileId, source = source)?.nextUp ?: emptyList()

    fun getInProgressSnapshot(
        profileId: Int,
        source: WatchProgressSource,
    ): List<CachedInProgressItem> =
        loadPayload(profileId = profileId, source = source)?.inProgress ?: emptyList()

    fun getSnapshots(
        profileId: Int,
        source: WatchProgressSource,
    ): Pair<List<CachedNextUpItem>, List<CachedInProgressItem>> {
        val payload = loadPayload(profileId = profileId, source = source)
        val nextUp = payload?.nextUp ?: emptyList()
        val inProgress = payload?.inProgress ?: emptyList()
        return nextUp to inProgress
    }

    fun saveSnapshots(
        profileId: Int,
        source: WatchProgressSource,
        generation: Int,
        nextUp: List<CachedNextUpItem>,
        inProgress: List<CachedInProgressItem>,
        force: Boolean = false,
    ): Boolean = synchronized(cacheLock) {
        if (generation != _generation.value) return@synchronized false

        val payload = CachedEnrichmentPayload(nextUp = nextUp.toList(), inProgress = inProgress.toList())
        val scope = CacheScope(profileId = profileId, source = source)
        if (!force && cachedPayloads[scope] == payload) {
            return@synchronized true
        }

        // fork:perf:cw-cache-save - the encode and the preferences write run on a debounced worker, not the caller.
        pendingWrites[scope] = payload
        scheduleFlush()
        cachedPayloads[scope] = payload
        _savedVersion.value += 1
        true
    }

    fun invalidate(
        profileId: Int,
        source: WatchProgressSource,
    ) = synchronized(cacheLock) {
        ContinueWatchingEnrichmentStorage.removePayload(
            continueWatchingEnrichmentStorageKey(profileId = profileId, source = source),
        )
        removeLegacyPayload(profileId)
        cachedPayloads.remove(CacheScope(profileId = profileId, source = source))
        pendingWrites.remove(CacheScope(profileId = profileId, source = source))
        removalEpoch += 1
        advanceGeneration()
    }

    fun clearAll(profileId: Int) = synchronized(cacheLock) {
        WatchProgressSource.entries.forEach { source ->
            ContinueWatchingEnrichmentStorage.removePayload(
                continueWatchingEnrichmentStorageKey(profileId = profileId, source = source),
            )
            cachedPayloads.remove(CacheScope(profileId = profileId, source = source))
            pendingWrites.remove(CacheScope(profileId = profileId, source = source))
        }
        removeLegacyPayload(profileId)
        removalEpoch += 1
        advanceGeneration()
    }

    fun clearLocalState() = synchronized(cacheLock) {
        writePendingNow()
        cachedPayloads.clear()
        advanceGeneration()
    }

    fun onProfileChanged() = synchronized(cacheLock) {
        writePendingNow()
        cachedPayloads.clear()
        advanceGeneration()
    }

    private fun loadPayload(
        profileId: Int,
        source: WatchProgressSource,
    ): CachedEnrichmentPayload? = synchronized(cacheLock) {
        val scope = CacheScope(profileId = profileId, source = source)
        if (cachedPayloads.containsKey(scope)) return@synchronized cachedPayloads[scope]
        removeLegacyPayload(profileId)
        val raw = ContinueWatchingEnrichmentStorage.loadPayload(
            continueWatchingEnrichmentStorageKey(profileId = profileId, source = source),
        ) ?: run {
            cachedPayloads[scope] = null
            return@synchronized null
        }
        runCatching {
            json.decodeFromString<CachedEnrichmentPayload>(raw)
        }.getOrNull()?.also { payload ->
            cachedPayloads[scope] = payload
        } ?: run {
            cachedPayloads[scope] = null
            ContinueWatchingEnrichmentStorage.removePayload(
                continueWatchingEnrichmentStorageKey(profileId = profileId, source = source),
            )
            null
        }
    }

    private val pendingWrites = mutableMapOf<CacheScope, CachedEnrichmentPayload>()
    private var removalEpoch = 0
    private var flushJob: Job? = null
    private val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Called under cacheLock.
    private fun scheduleFlush() {
        if (flushJob?.isActive == true) return
        flushJob = flushScope.launch {
            delay(FLUSH_DELAY_MS)
            try {
                flushPending()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // A cache that cannot be written is only a slower next start; storage errors never reach the thread's handler.
                synchronized(cacheLock) { flushJob = null }
            }
        }
    }

    /** Writes what the debounce still holds; for tests and shutdown paths. */
    internal fun flushNow() = synchronized(cacheLock) { writePendingNow() }

    // Called under cacheLock: memory is about to be dropped, so what was accepted must reach storage first.
    private fun writePendingNow() {
        val batch = pendingWrites.toMap()
        pendingWrites.clear()
        batch.forEach { (scope, payload) ->
            val encoded = runCatching { json.encodeToString(payload) }.getOrNull() ?: return@forEach
            writePayload(scope, encoded)
        }
    }

    private fun flushPending() {
        val (batch, epoch) = synchronized(cacheLock) {
            flushJob = null
            pendingWrites.toMap().also { pendingWrites.clear() } to removalEpoch
        }
        batch.forEach { (scope, payload) ->
            val encoded = runCatching { json.encodeToString(payload) }.getOrNull() ?: return@forEach
            synchronized(cacheLock) {
                // An invalidate or clear since the batch was taken: its removal must stand.
                if (epoch != removalEpoch) return@synchronized
                writePayload(scope, encoded)
            }
        }
    }

    private fun writePayload(scope: CacheScope, encoded: String) {
        removeLegacyPayload(scope.profileId)
        ContinueWatchingEnrichmentStorage.savePayload(
            continueWatchingEnrichmentStorageKey(profileId = scope.profileId, source = scope.source),
            encoded,
        )
    }

    private const val FLUSH_DELAY_MS = 1_500L

    private fun removeLegacyPayload(profileId: Int) {
        ContinueWatchingEnrichmentStorage.removePayload(legacyStorageKey(profileId))
    }

    private fun advanceGeneration() {
        _generation.value += 1
    }

    private data class CacheScope(
        val profileId: Int,
        val source: WatchProgressSource,
    )

    internal fun continueWatchingEnrichmentStorageKey(
        profileId: Int,
        source: WatchProgressSource,
    ): String = ProfileScopedKey.of(
        baseKey = "${storageKey}_${source.name.lowercase()}",
        profileId = profileId,
    )

    internal fun legacyStorageKey(profileId: Int): String =
        ProfileScopedKey.of(storageKey, profileId)
}
