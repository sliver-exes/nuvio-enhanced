package com.nuvio.app.features.downloads

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** The key a server's range support is remembered under: `scheme://host:port`, lower case, default ports spelled out. */
internal fun rangeOrigin(url: String): String? {
    val schemeEnd = url.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = url.substring(0, schemeEnd).lowercase()
    val defaultPort = when (scheme) {
        "http" -> 80
        "https" -> 443
        else -> return null
    }
    val authority = url.substring(schemeEnd + 3).takeWhile { it != '/' && it != '?' && it != '#' }.substringAfterLast('@')
    if (authority.isEmpty()) return null
    val hostEnd = if (authority.startsWith("[")) authority.indexOf(']') + 1 else authority.indexOf(':').let { if (it < 0) authority.length else it }
    if (hostEnd <= 0) return null
    val host = authority.substring(0, hostEnd).lowercase()
    val port = authority.substring(hostEnd).removePrefix(":").toIntOrNull() ?: defaultPort
    return "$scheme://$host:$port"
}

/**
 * What a response to a request for the start of a file says about its server: true when it serves byte
 * ranges (206, `Content-Range` or `Accept-Ranges: bytes`), false for a plain 200 without any of those,
 * null when the status says nothing (an error, a redirect).
 */
internal fun rangeVerdict(statusCode: Int, acceptRanges: String?, contentRange: String?): Boolean? = when {
    responseSupportsRanges(statusCode, acceptRanges, contentRange) -> true
    statusCode == 200 -> false
    else -> null
}

/** Where the remembered origins are kept between runs. */
internal interface RangeOriginsStorage {
    fun load(): String?
    fun save(value: String)
}

/**
 * Which origins serve byte ranges, so a source on a known range-capable origin starts playing without the
 * seek-cache probe. Entries expire after [ttlMs] and the oldest-used ones go once there are more than
 * [capacity]. In memory, with a text copy in [storage] (one `R|N <epoch ms> <origin>` line per origin,
 * least recently used first) that is rewritten only when an answer changes or goes stale.
 */
internal class RangeOrigins(
    private val storage: RangeOriginsStorage,
    private val now: () -> Long,
    private val ttlMs: Long = TTL_MS,
    private val capacity: Int = CAPACITY,
) {
    private class Entry(val rangeCapable: Boolean, val seenAt: Long)

    private val lock = SynchronizedObject()
    private val entries = LinkedHashMap<String, Entry>()
    private var loaded = false

    /** True only for an origin recorded as range-capable within the time limit. Reading counts as use. */
    fun isRangeCapable(url: String): Boolean {
        val origin = rangeOrigin(url) ?: return false
        return synchronized(lock) {
            ensureLoaded()
            val entry = entries[origin] ?: return@synchronized false
            if (now() - entry.seenAt > ttlMs) {
                entries.remove(origin)
                save()
                return@synchronized false
            }
            entries.remove(origin)
            entries[origin] = entry
            entry.rangeCapable
        }
    }

    fun record(url: String, rangeCapable: Boolean) {
        val origin = rangeOrigin(url) ?: return
        synchronized(lock) {
            ensureLoaded()
            val time = now()
            val previous = entries.remove(origin)
            val repeated = previous != null && previous.rangeCapable == rangeCapable && time - previous.seenAt < REFRESH_MS
            entries[origin] = if (repeated) previous!! else Entry(rangeCapable, time)
            while (entries.size > capacity) entries.remove(entries.keys.first())
            if (!repeated) save()
        }
    }

    /** Forgets [url]'s origin: the next source on it is probed again. */
    fun invalidate(url: String) {
        val origin = rangeOrigin(url) ?: return
        synchronized(lock) {
            ensureLoaded()
            if (entries.remove(origin) != null) save()
        }
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        storage.load()?.lineSequence()?.forEach { line ->
            val parts = line.split(' ', limit = 3)
            if (parts.size != 3) return@forEach
            val flag = when (parts[0]) { "R" -> true; "N" -> false; else -> return@forEach }
            val seenAt = parts[1].toLongOrNull() ?: return@forEach
            if (now() - seenAt <= ttlMs) entries[parts[2]] = Entry(flag, seenAt)
        }
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    private fun save() {
        storage.save(entries.entries.joinToString("\n") { (origin, entry) ->
            "${if (entry.rangeCapable) "R" else "N"} ${entry.seenAt} $origin"
        })
    }

    companion object {
        const val TTL_MS = 7L * 24 * 60 * 60 * 1000
        const val CAPACITY = 200
        /** A repeated answer rewrites the stored copy only this often, so playing does not write every time. */
        const val REFRESH_MS = 24L * 60 * 60 * 1000
    }
}

private object SettingsRangeOriginsStorage : RangeOriginsStorage {
    private const val KEY = "seek_cache_range_origins"
    override fun load(): String? = DownloadsSettingsStorage.loadString(KEY)
    override fun save(value: String) = DownloadsSettingsStorage.saveString(KEY, value)
}

/** The app-wide memory of which origins serve ranges. */
internal val rangeOrigins = RangeOrigins(SettingsRangeOriginsStorage, DownloadsClock::nowEpochMs)

/**
 * Feeds what ExoPlayer's first response says into [rangeOrigins]. Range support (`Accept-Ranges: bytes`,
 * `Content-Range`) is recorded. A reply without it forgets a range-capable entry instead of recording
 * "no range": Exo asks for the start of the file without a Range header, so a 200 alone does not prove the
 * server ignores one, and the probe settles it on the next play.
 */
internal fun observePlayerResponse(url: String, acceptRanges: String?, contentRange: String?) {
    if (responseSupportsRanges(statusCode = 200, acceptRanges = acceptRanges, contentRange = contentRange)) {
        rangeOrigins.record(url, rangeCapable = true)
    } else if (rangeOrigins.isRangeCapable(url)) {
        rangeOrigins.invalidate(url)
    }
}
