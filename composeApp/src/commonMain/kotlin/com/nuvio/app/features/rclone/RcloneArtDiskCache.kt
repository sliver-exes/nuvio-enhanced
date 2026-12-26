package com.nuvio.app.features.rclone

import kotlin.io.encoding.Base64
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Small binary files (thumbnails, sidecar posters) on top of the text file cache, stored as base64 so no new
 * platform file code is needed. A bounded least-recently-used set: after a write the oldest entries go until the
 * total is under [capBytes]. An empty value is a remembered "nothing to show" for that key.
 *
 * Reads and writes are blocking and made off the main thread.
 */
internal class RcloneArtDiskCache(
    private val store: RcloneTextStore,
    private val now: () -> Long,
    private val capBytes: Long = RcloneThumbPlan.CACHE_CAP_BYTES,
    private val namespace: String = "",
    private val deleteFile: (String) -> Unit = { store.write(it, "") },
) {
    private val lock = SynchronizedObject()
    private var entries: LinkedHashMap<String, ArtFileInfo>? = null
    private var unsaved = 0

    /** Null for a miss, an empty array for a remembered empty result. */
    fun read(key: String): ByteArray? {
        val file = fileFor(key)
        // An evicted file is overwritten with nothing, which reads as a miss.
        val text = store.read(file)?.takeIf { it.isNotEmpty() } ?: return null
        val bytes = try {
            if (text == EMPTY_MARK) ByteArray(0) else Base64.decode(text)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val due = synchronized(lock) {
            loaded()[file] = ArtFileInfo(file, text.length.toLong(), now())
            noteChange()
        }
        if (due) save()
        return bytes
    }

    fun write(key: String, bytes: ByteArray) {
        val file = fileFor(key)
        val text = if (bytes.isEmpty()) EMPTY_MARK else Base64.encode(bytes)
        store.write(file, text)
        val due = synchronized(lock) {
            val map = loaded()
            map[file] = ArtFileInfo(file, text.length.toLong(), now())
            val evicted = RcloneLru.evictions(map.values.toList(), capBytes)
            for (name in evicted) {
                map.remove(name)
                deleteFile(name)
            }
            noteChange() || evicted.isNotEmpty()
        }
        if (due) save()
    }

    /** Remembers that nothing could be made for [key], so a scroll does not try again. */
    fun writeEmpty(key: String) = write(key, ByteArray(0))

    internal fun fileFor(key: String): String = "rclone/art/${RcloneListCache.fnv1a64("$namespace|$key")}.b64"

    private fun loaded(): LinkedHashMap<String, ArtFileInfo> {
        entries?.let { return it }
        val map = LinkedHashMap<String, ArtFileInfo>()
        store.read(INDEX_FILE)?.lineSequence()?.forEach { line ->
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

    /** Writes the usage list; also called when the app stops using the cache for a while. */
    fun save() {
        val text = synchronized(lock) {
            val map = entries ?: return
            unsaved = 0
            map.values.joinToString("\n") { "${it.name},${it.size},${it.lastUsed}" }
        }
        store.write(INDEX_FILE, text)
    }

    companion object {
        const val INDEX_FILE = "rclone/art/usage.txt"
        const val EMPTY_MARK = "-"
        private const val SAVE_EVERY = 8
    }
}
