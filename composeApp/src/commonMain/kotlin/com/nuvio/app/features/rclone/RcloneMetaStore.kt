package com.nuvio.app.features.rclone

import com.nuvio.app.features.downloads.StoredOfflineMeta
import com.nuvio.app.features.library.LibraryClock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
private class CloudMetaRecord(
    val id: String,
    val at: Long,
    /** The IMDb id the metadata was fetched by, so a second file of the same title reuses it. */
    val imdb: String? = null,
    val meta: StoredOfflineMeta,
)

/**
 * Enriched metadata per [CloudCard.id], the same [StoredOfflineMeta] a Downloaded title uses. One small file per card in
 * [RcloneDiskCache] under "rclone/meta/" (so it falls under that cache's size cap and its LRU); a record older than
 * [TTL_MS] is fetched again. What was read or written is also held in memory and published in [all].
 */
internal object RcloneMetaStore {
    const val TTL_MS = 30L * 24 * 60 * 60 * 1000

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Test seams: where the files go instead of [RcloneDiskCache], and the clock. */
    internal var testStore: RcloneTextStore? = null
    internal var clock: () -> Long = { LibraryClock.nowEpochMs() }

    private val store: RcloneTextStore get() = testStore ?: RcloneDiskCache.store
    // fork:perf:rclone-meta-index - records live in a locked map with an imdb index: a put no longer copies
    // two maps and freshByImdb is a lookup instead of a scan of every record.
    private val lock = SynchronizedObject()
    private val records = HashMap<String, CloudMetaRecord>()
    private val byImdb = HashMap<String, CloudMetaRecord>()
    private val metas = MutableStateFlow<Map<String, StoredOfflineMeta>>(emptyMap())

    /** Everything known now; the grid maps cards to this and recomposes as it grows. */
    val all: StateFlow<Map<String, StoredOfflineMeta>> get() = metas.asStateFlow()

    private fun fileFor(cardId: String) = "rclone/meta/cloud-${RcloneListCache.fnv1a64(cardId)}.json"

    private fun record(cardId: String): CloudMetaRecord? {
        synchronized(lock) { records[cardId] }?.let { return it }
        val text = store.read(fileFor(cardId)) ?: return null
        val found = runCatching { json.decodeFromString<CloudMetaRecord>(text) }.getOrNull()?.takeIf { it.id == cardId } ?: return null
        remember(found)
        return found
    }

    private fun remember(record: CloudMetaRecord) {
        synchronized(lock) {
            records[record.id]?.imdb?.let { old -> if (byImdb[old]?.id == record.id) byImdb.remove(old) }
            records[record.id] = record
            record.imdb?.let { if ((byImdb[it]?.at ?: Long.MIN_VALUE) <= record.at) byImdb[it] = record }
        }
        metas.update { it + (record.id to record.meta) }
    }

    operator fun get(cardId: String): StoredOfflineMeta? = record(cardId)?.meta

    fun put(cardId: String, meta: StoredOfflineMeta) = put(cardId, meta, null)

    internal fun put(cardId: String, meta: StoredOfflineMeta, imdb: String?) {
        val record = CloudMetaRecord(cardId, clock(), imdb ?: synchronized(lock) { records[cardId]?.imdb }, meta)
        remember(record)
        store.write(fileFor(cardId), json.encodeToString(CloudMetaRecord.serializer(), record))
    }

    /** The metadata of [cardId] when it is younger than [TTL_MS]; null when none or stale (it is fetched again). */
    internal fun fresh(cardId: String): StoredOfflineMeta? =
        record(cardId)?.takeIf { clock() - it.at < TTL_MS }?.meta

    /** A fresh record fetched by [imdb] for any card (a second file of the same title). */
    internal fun freshByImdb(imdb: String): StoredOfflineMeta? =
        synchronized(lock) { byImdb[imdb] }?.takeIf { clock() - it.at < TTL_MS }?.meta

    /** For tests: forgets what is held in memory (the files stay), as a restart would. */
    internal fun forgetMemory() {
        synchronized(lock) { records.clear(); byImdb.clear() }
        metas.value = emptyMap()
    }
}
