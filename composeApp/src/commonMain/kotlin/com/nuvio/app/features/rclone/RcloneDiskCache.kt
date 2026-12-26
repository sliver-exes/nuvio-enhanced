package com.nuvio.app.features.rclone

import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.library.LibraryClock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * A [RcloneTextStore] with a size limit. Every file written through it is remembered with its size and the time it was
 * last read or written; once the total is over [capBytes] the least recently used files go first ([RcloneLru]).
 * A removed file is overwritten with nothing, which every reader here takes as a miss. The usage list is kept in
 * [INDEX_FILE] so the limit holds across restarts.
 */
internal class RcloneCappedStore(
    private val base: RcloneTextStore,
    private val now: () -> Long,
    capBytes: Long,
) : RcloneTextStore {
    private val lock = SynchronizedObject()
    private var entries: LinkedHashMap<String, ArtFileInfo>? = null
    private var unsaved = 0
    private var cap = capBytes
    private val prefixCaps = HashMap<String, Long>()

    override fun read(path: String): String? {
        val text = base.read(path)?.takeIf { it.isNotEmpty() } ?: return null
        val due = synchronized(lock) {
            loaded()[path] = ArtFileInfo(path, text.length.toLong(), now())
            noteChange()
        }
        if (due) save()
        return text
    }

    override fun write(path: String, text: String) {
        base.write(path, text)
        val due = synchronized(lock) {
            val map = loaded()
            map[path] = ArtFileInfo(path, text.length.toLong(), now())
            val evicted = trim(map)
            noteChange() || evicted
        }
        if (due) save()
    }

    fun setCap(capBytes: Long) {
        val due = synchronized(lock) {
            cap = capBytes
            trim(loaded())
        }
        if (due) save()
    }

    /**
     * A cap for the files under [prefix] alone (one kind of cache), next to the cap of the whole store. Applied at
     * once and on every write after.
     */
    fun setPrefixCap(prefix: String, capBytes: Long) {
        val due = synchronized(lock) {
            prefixCaps[prefix] = capBytes
            trim(loaded())
        }
        if (due) save()
    }

    fun totalBytes(): Long = synchronized(lock) { loaded().values.sumOf { it.size } }

    fun bytesUnder(prefix: String): Long = synchronized(lock) { loaded().values.filter { it.name.startsWith(prefix) }.sumOf { it.size } }

    /** Removes every file under [prefix], leaving the other kinds alone. */
    fun clearUnder(prefix: String) {
        synchronized(lock) {
            val map = loaded()
            val names = map.keys.filter { it.startsWith(prefix) }
            for (name in names) {
                base.write(name, "")
                map.remove(name)
            }
        }
        save()
    }

    /** Evicts least recently used files until each prefix cap and the store cap hold. True when something went. */
    private fun trim(map: LinkedHashMap<String, ArtFileInfo>): Boolean {
        var any = false
        for ((prefix, capBytes) in prefixCaps) {
            val group = map.values.filter { it.name.startsWith(prefix) }
            for (name in RcloneLru.evictions(group, capBytes)) {
                map.remove(name)
                base.write(name, "")
                any = true
            }
        }
        for (name in RcloneLru.evictions(map.values.toList(), cap)) {
            map.remove(name)
            base.write(name, "")
            any = true
        }
        return any
    }

    /** Removes every file this store knows. */
    fun clear() {
        synchronized(lock) {
            val map = loaded()
            for (name in map.keys) base.write(name, "")
            map.clear()
            unsaved = 0
        }
        save()
    }

    fun save() {
        val text = synchronized(lock) {
            val map = entries ?: return
            unsaved = 0
            map.values.joinToString("\n") { "${it.name},${it.size},${it.lastUsed}" }
        }
        base.write(INDEX_FILE, text)
    }

    private fun loaded(): LinkedHashMap<String, ArtFileInfo> {
        entries?.let { return it }
        val map = LinkedHashMap<String, ArtFileInfo>()
        base.read(INDEX_FILE)?.lineSequence()?.forEach { line ->
            // Paths hold no commas (they are rclone/<kind>/<hash>.json); the size and time are the last two parts.
            val parts = line.split(',')
            if (parts.size == 3) {
                val size = parts[1].toLongOrNull()
                val used = parts[2].toLongOrNull()
                if (size != null && used != null) map[parts[0]] = ArtFileInfo(parts[0], size, used)
            }
        }
        entries = map
        return map
    }

    private fun noteChange(): Boolean {
        unsaved++
        return unsaved >= SAVE_EVERY
    }

    companion object {
        const val INDEX_FILE = "rclone/cache-usage.txt"
        private const val SAVE_EVERY = 8
    }
}

/** The one capped cache for folder listings and looked-up metadata, on the app's file cache. */
internal object RcloneDiskCache {
    const val DEFAULT_CAP_MB = 50
    const val MIN_CAP_MB = 5
    const val MAX_CAP_MB = 500

    private const val OLD_ART_INDEX = "rclone/art/usage.txt"

    val store: RcloneCappedStore = RcloneCappedStore(
        base = object : RcloneTextStore {
            override fun read(path: String): String? = AppFileCache.read(path)
            override fun write(path: String, text: String) = AppFileCache.write(path, text)
        },
        now = { LibraryClock.nowEpochMs() },
        capBytes = DEFAULT_CAP_MB * 1024L * 1024L,
    )

    /** The folders the kinds of cache live in; the Storage & cache screen sizes, caps and clears them separately. */
    const val META_PREFIX = "rclone/meta/"
    const val LIST_PREFIX = "rclone/list/"

    fun setCapMb(mb: Int) = store.setCap(mb.coerceIn(MIN_CAP_MB, MAX_CAP_MB) * 1024L * 1024L)

    fun totalBytes(): Long = store.totalBytes()

    fun clear() = store.clear()

    /**
     * 3.8.0 kept thumbnails and posters under rclone/art up to 200 MB, with no setting. Nothing reads them any more:
     * the files its usage list names are emptied once.
     */
    fun dropOldArt() {
        RcloneFiles.delete("art-state.json")
        val list = AppFileCache.read(OLD_ART_INDEX)?.takeIf { it.isNotEmpty() } ?: return
        list.lineSequence().map { it.substringBefore(',') }.filter { it.isNotEmpty() }.forEach { AppFileCache.write(it, "") }
        AppFileCache.write(OLD_ART_INDEX, "")
    }
}
