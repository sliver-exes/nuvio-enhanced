package com.nuvio.app.features.streams

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Matches stream badges after their group is on screen, so a large badge pack no longer holds
 * the list back: matching every stream against every filter can take seconds. Streams are
 * matched in the order they were queued, a batch at a time across the cores of [scope], and each
 * batch's badges go to [onMatched], keyed by [StreamBadgeMatcher.matchKey], to be merged into
 * what is shown.
 */
internal class DeferredStreamBadges(
    private val scope: CoroutineScope,
    private val rules: StreamBadgeRules,
    private val onMatched: (Map<String, List<StreamBadge>>) -> Unit,
) {
    private val lock = SynchronizedObject()
    private val pending = LinkedHashMap<String, StreamItem>()
    private var worker: Job? = null
    // Matched but not yet published (fork:perf:badge-coalesce); guarded by [lock].
    private val held = HashMap<String, List<StreamBadge>>()

    /**
     * Returns [group] with the badges already known. Streams that [matchNow] are matched here,
     * before the group is shown; the others are queued and get theirs through [onMatched].
     */
    fun present(
        group: AddonStreamGroup,
        matchNow: (StreamItem) -> Boolean = { false },
    ): AddonStreamGroup {
        if (group.streams.isEmpty() || !StreamBadgePresentation.hasFilters(rules)) return group
        val queued = LinkedHashMap<String, StreamItem>()
        val streams = group.streams.map { stream ->
            val key = StreamBadgeMatcher.matchKey(stream)
            val badges = StreamBadgePresentation.cachedBadges(key, rules)
                ?: if (matchNow(stream)) StreamBadgePresentation.match(stream, key, rules) else null
            if (badges == null) {
                queued.getOrPut(key) { stream }
                stream
            } else {
                StreamBadgePresentation.withBadges(stream, badges)
            }
        }
        if (queued.isNotEmpty()) {
            synchronized(lock) {
                queued.forEach { (key, stream) -> pending.getOrPut(key) { stream } }
            }
            resume()
        }
        return group.copy(streams = streams)
    }

    /** Stops matching until [resume]; the queued streams stay queued. */
    fun pause() {
        val flush = synchronized(lock) {
            worker?.cancel()
            worker = null
            takeHeld()
        }
        if (flush != null) onMatched(flush)
    }

    private fun takeHeld(): Map<String, List<StreamBadge>>? =
        if (held.isEmpty()) null else HashMap(held).also { held.clear() }

    /** Matches the queued streams, if it isn't already. */
    fun resume() {
        synchronized(lock) {
            if (worker?.isActive == true || pending.isEmpty()) return
            worker = scope.launch { drain() }
        }
    }

    /** Stops matching and forgets the queued streams. */
    fun cancel() {
        synchronized(lock) {
            worker?.cancel()
            worker = null
            pending.clear()
            held.clear()
        }
    }

    private suspend fun drain() {
        val self = currentCoroutineContext().job
        // fork:perf:badge-coalesce - the first batch shows at once; later ones are merged and published at most every FLUSH_MS.
        var lastFlush: TimeMark? = null
        while (true) {
            val batch = synchronized(lock) {
                val next = pending.entries.take(BATCH_SIZE).map { it.key to it.value }
                // Leaving here, under the lock, lets the next present() start a new worker.
                if (next.isEmpty() && worker === self) worker = null
                next
            }
            if (batch.isEmpty()) {
                synchronized(lock) { takeHeld() }?.let(onMatched)
                return
            }
            val matched = coroutineScope {
                batch.map { (key, stream) ->
                    async {
                        val job = currentCoroutineContext().job
                        // Queued again by a group that came back while it was matched: already known.
                        val badges = StreamBadgePresentation.cachedBadges(key, rules)
                            ?: StreamBadgePresentation.match(stream, key, rules) { job.ensureActive() }
                        key to badges
                    }
                }.awaitAll()
            }
            currentCoroutineContext().ensureActive()
            synchronized(lock) { batch.forEach { (key, _) -> pending.remove(key) } }
            val found = matched.filter { (_, badges) -> badges.isNotEmpty() }.toMap()
            val mark = lastFlush
            val flush = synchronized(lock) {
                held.putAll(found)
                if (mark == null || mark.elapsedNow() >= FLUSH_MS.milliseconds) takeHeld() else null
            }
            if (flush != null) {
                onMatched(flush)
                lastFlush = TimeSource.Monotonic.markNow()
            }
        }
    }

    private companion object {
        // Streams matched before the batch's badges are shown; the list shows its first ones first.
        const val BATCH_SIZE = 16
        const val FLUSH_MS = 150L
    }
}
