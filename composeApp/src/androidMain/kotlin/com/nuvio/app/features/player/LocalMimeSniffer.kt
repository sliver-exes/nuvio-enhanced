package com.nuvio.app.features.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the container type of a local file once per URL. Concurrent and repeated lookups join the
 * same read, and a failed read is remembered, so a slow provider is opened once instead of on every
 * media item built for the same file.
 */
internal class LocalMimeSniffer(
    private val scope: CoroutineScope,
    private val cacheLimit: Int,
    private val sniff: (String) -> String?,
) {
    private val results = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap<String, Deferred<String?>>()
    private val waited = ConcurrentHashMap.newKeySet<String>()

    /**
     * [waitMs] null waits for the read (background callers). Otherwise only the first lookup for a
     * url waits, and only that long; later ones return what is ready so the main thread never
     * stalls twice on the same file.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun lookup(url: String, waitMs: Long?): String? {
        results[url]?.let { return it.takeIf { value -> value != MISS } }
        val read = inFlight.computeIfAbsent(url) {
            scope.async {
                val detected = sniff(url)
                if (results.size >= cacheLimit) results.clear()
                results[url] = detected ?: MISS
                inFlight.remove(url)
                detected
            }
        }
        return when {
            waitMs == null -> runBlocking { read.await() }
            read.isCompleted -> read.getCompleted()
            waited.add(url) -> runBlocking { withTimeoutOrNull(waitMs) { read.await() } }
            else -> null
        }
    }

    private companion object {
        const val MISS = ""
    }
}
