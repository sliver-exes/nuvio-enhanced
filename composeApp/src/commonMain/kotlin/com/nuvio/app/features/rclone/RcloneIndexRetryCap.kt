package com.nuvio.app.features.rclone

/**
 * How often a background chunk may fail for one remote before it is left alone. A remote that always fails (a lost
 * login, a folder that is gone) would otherwise ask WorkManager or iOS for a retry again and again, many times a day.
 * After [MAX_FAILED_CHUNKS] failed chunks in a row the remote is skipped by background chunks until [WINDOW_MS] after
 * its last failure (the normal daily recheck), or until the user taps Index now.
 */
internal object IndexChunkRetryCap {
    const val MAX_FAILED_CHUNKS = 3
    const val WINDOW_MS = 24L * 60 * 60 * 1000

    data class Entry(val count: Int, val lastMs: Long)

    fun capped(entries: Map<String, Entry>, remote: String, nowMs: Long): Boolean {
        val entry = entries[remote] ?: return false
        return entry.count >= MAX_FAILED_CHUNKS && nowMs - entry.lastMs < WINDOW_MS
    }

    /** One more failed chunk for each of [remotes]; a count whose last failure is older than the window starts again at one. */
    fun recordFailure(entries: Map<String, Entry>, remotes: Collection<String>, nowMs: Long): Map<String, Entry> {
        val next = entries.toMutableMap()
        for (remote in remotes) {
            val old = entries[remote]
            val count = if (old == null || nowMs - old.lastMs >= WINDOW_MS) 1 else old.count + 1
            next[remote] = Entry(count, nowMs)
        }
        return next
    }

    fun clear(entries: Map<String, Entry>, remotes: Collection<String>): Map<String, Entry> = entries - remotes.toSet()

    /** One line per remote: count, last failure, remote name (last, so it may hold any character but a line break). */
    fun encode(entries: Map<String, Entry>): String =
        entries.entries.joinToString("\n") { (remote, e) -> "${e.count}\t${e.lastMs}\t$remote" }

    fun parse(text: String?): Map<String, Entry> {
        if (text.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, Entry>()
        for (line in text.lineSequence()) {
            val parts = line.split('\t', limit = 3)
            if (parts.size != 3) continue
            val count = parts[0].toIntOrNull() ?: continue
            val last = parts[1].toLongOrNull() ?: continue
            if (parts[2].isNotEmpty()) out[parts[2]] = Entry(count, last)
        }
        return out
    }
}
