package com.nuvio.app.features.rclone

import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaLookupOutcome
import com.nuvio.app.features.downloads.OfflineMetadataStore
import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.library.LibraryClock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Background metadata for cloud cards, the same two stages the title page uses, never blocking browsing.
 * Stage 0 is the card itself (parsed name, [RcloneArt.cached]); this object is stage 1: [RcloneArt.lookup] for the
 * anchor file, then [MetaDetailsRepository.fetchLightweight] by IMDb id, merged into [RcloneMetaStore]. Results appear in
 * [RcloneMetaStore.all]. At most [CONCURRENCY] cards are in flight, cards start at least [minGapMs] apart, one request per
 * distinct title (the art cache is keyed by title, not by file, and a fetched IMDb id is reused), and a throttled
 * provider (429/503) makes every card wait out its backoff.
 */
internal object RcloneCloudMeta {
    const val CONCURRENCY = 2
    const val DEFAULT_MIN_GAP_MS = 250L

    // Test seams: the online lookup, the metadata fetch, the clock and the gap between card starts.
    internal var lookup: suspend (remote: String, path: String, name: String) -> RcloneMatchInfo? =
        { remote, path, name -> RcloneArt.lookup(remote, path, name) }
    internal var fetch: suspend (type: String, id: String) -> MetaLookupOutcome =
        { type, id -> MetaDetailsRepository.fetchLightweight(type, id) }
    internal var now: () -> Long = { LibraryClock.nowEpochMs() }
    internal var minGapMs: Long = DEFAULT_MIN_GAP_MS

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = SynchronizedObject()
    private val queued = LinkedHashMap<String, CloudCard>()
    private val running = HashSet<String>()
    private var peak = 0
    private var lastStart = 0L
    private var throttledUntil = 0L
    private val startGate = Mutex()
    private val fetchGate = Mutex()

    /** The most cards that were in flight at once since [resetForTests]. */
    internal val peakInFlight: Int get() = synchronized(lock) { peak }

    /**
     * Asks for the metadata of [card] (a visible card, or one of the first few of the grid). Returns at once: queued,
     * deduplicated by [CloudCard.id], skipped when [RcloneMetaStore] has a fresh record or the card is a Folder.
     */
    fun request(card: CloudCard) {
        if (card.kind == CloudCardKind.Folder) return
        synchronized(lock) {
            if (card.id in queued || card.id in running) return
            queued[card.id] = card
        }
        pump()
    }

    /** The card left the screen: drops it from the queue if it has not started. */
    fun cancel(cardId: String) {
        synchronized(lock) { queued.remove(cardId) }
    }

    private fun pump() {
        while (true) {
            val next = synchronized(lock) {
                if (running.size >= CONCURRENCY || queued.isEmpty()) return
                val first = queued.entries.first()
                queued.remove(first.key)
                running += first.key
                peak = maxOf(peak, running.size)
                first.value
            }
            scope.launch {
                try {
                    startGap()
                    enrich(next)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A failed card stays plain; nothing is cached for it, so it is tried again when it is seen again.
                } finally {
                    synchronized(lock) { running -= next.id }
                    pump()
                }
            }
        }
    }

    private suspend fun startGap() = startGate.withLock {
        val wait = lastStart + minGapMs - now()
        if (wait > 0) delay(wait)
        lastStart = now()
    }

    /** One card, now, suspending (for tests and for a title opened from the grid). Null when nothing matched. */
    suspend fun enrich(card: CloudCard): StoredOfflineMeta? {
        val type = card.pageType ?: return null
        RcloneMetaStore.fresh(card.id)?.let { return it }
        var title: String? = null
        var year: Int? = null
        var poster: String? = null
        var imdb: String? = null
        val fetchId: String?
        val named = RcloneCloudMatch.idOfCard(card)
        if (named != null && named.source != "anidb") {
            // An id in the name beats any search.
            imdb = named.value.takeIf { named.source == "imdb" }
            fetchId = imdb ?: "tmdb:${named.value}"
        } else {
            val anchor = RcloneCloudMatch.anchor(card) ?: return null
            val match = lookup(anchor.remote, anchor.path, anchor.name) ?: return null
            title = match.title
            year = match.year
            poster = match.posterUrl
            imdb = match.imdb
            fetchId = match.imdb
        }
        val full = fetchId?.let { id -> fetchOnce(type, id, imdb) }
        val existing = RcloneMetaStore[card.id]
        full?.reuse?.let { held ->
            val copy = held.copy(showId = card.id)
            RcloneMetaStore.put(card.id, copy, imdb)
            return copy
        }
        val details = full?.details
        val stored = when {
            details != null -> {
                val store = OfflineMetadataStore()
                if (existing != null) store.replaceAll(mapOf(card.id to existing))
                store.merge(details.copy(id = card.id, type = type, name = details.name.ifBlank { title ?: card.title }))
                store[card.id]
            }
            title != null -> StoredOfflineMeta(
                showId = card.id,
                title = title,
                type = type,
                poster = poster ?: existing?.poster,
                releaseInfo = year?.toString() ?: existing?.releaseInfo,
                genres = existing?.genres.orEmpty(),
            )
            else -> null
        } ?: return null
        RcloneMetaStore.put(card.id, stored, imdb)
        return stored
    }

    /** Details fetched a moment ago, by IMDb id; only read and written inside [fetchGate]. */
    private val recent = HashMap<String, com.nuvio.app.features.details.MetaDetails>()
    private const val RECENT_CAP = 64

    /** The outcome of the one fetch of a title: either a copy of a record already held, or the fetched details. */
    private class Fetched(val reuse: StoredOfflineMeta?, val details: com.nuvio.app.features.details.MetaDetails?)

    /**
     * One provider fetch at a time, so a 429 is seen before another card asks. A title fetched already (any card) is
     * reused. A throttled answer sets the backoff every card waits out; the fetch is tried once more after it.
     */
    private suspend fun fetchOnce(type: String, id: String, imdb: String?): Fetched? = fetchGate.withLock {
        repeat(2) {
            imdb?.let { recent[it] }?.let { return@withLock Fetched(null, it) }
            imdb?.let { RcloneMetaStore.freshByImdb(it) }?.let { return@withLock Fetched(it, null) }
            val wait = throttledUntil - now()
            if (wait > 0) delay(wait)
            when (val outcome = fetch(type, id)) {
                is MetaLookupOutcome.Loaded -> {
                    // The store is written by the caller after the gate opens; this covers the cards that get in first.
                    if (imdb != null) {
                        if (recent.size >= RECENT_CAP) recent.clear()
                        recent[imdb] = outcome.meta
                    }
                    return@withLock Fetched(null, outcome.meta)
                }
                is MetaLookupOutcome.Throttled -> throttledUntil = maxOf(throttledUntil, outcome.retryAtEpochMs)
                else -> return@withLock null
            }
            Unit
        }
        null
    }

    /** For tests: forgets the queue, the backoff and the peak. */
    internal fun resetForTests() {
        synchronized(lock) {
            queued.clear()
            running.clear()
            peak = 0
        }
        lastStart = 0L
        throttledUntil = 0L
        recent.clear()
    }

    /** For tests: suspends until nothing is queued or running. */
    internal suspend fun awaitIdle() {
        while (synchronized(lock) { queued.isNotEmpty() || running.isNotEmpty() }) delay(10)
    }
}
