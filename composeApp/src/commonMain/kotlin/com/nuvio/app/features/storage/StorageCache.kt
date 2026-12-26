package com.nuvio.app.features.storage

import co.touchlab.kermit.Logger
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.rclone.RCLONE_CONFIG_FILE
import com.nuvio.app.features.rclone.RcloneDiskCache
import com.nuvio.app.features.rclone.RcloneFiles
import com.nuvio.app.features.rclone.RcloneIndexing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** The image loader's disk cache, as the screen sees it. Null on a platform whose loader has none. */
internal class ArtDiskAccess(val size: () -> Long, val maxSize: () -> Long, val clear: () -> Unit)

internal data class StorageRow(
    val kind: CacheKind,
    val bytes: Long,
    /** The limit in MB, or null for a cache without one. */
    val capMb: Int? = null,
    /** Set on a per-remote row of the index. */
    val remote: String? = null,
    /** For art: the limit the image loader runs with now; it takes the saved one on the next start. */
    val inForceMb: Int? = null,
    val approximate: Boolean = false,
)

internal data class StorageCacheState(
    val rows: List<StorageRow> = emptyList(),
    val caps: StorageCaps = StorageCaps(),
    val loaded: Boolean = false,
    val busy: Boolean = false,
) {
    /** The caches, not the user's downloads; the index counts once, not again per remote. */
    val totalBytes: Long get() = rows.filter { it.remote == null && it.kind != CacheKind.Downloads }.sumOf { it.bytes }
}

/**
 * Sizes, limits and Clear for every cache. All of it runs off the main thread: the screen only reads [state].
 * Metadata and folder listings share one capped file store (see [RcloneDiskCache]); each kind has its own limit there,
 * so the least recently used files of the kind that is over go first.
 */
internal object StorageCache {
    private val log = Logger.withTag("StorageCache")
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Mutex()
    private const val CAPS_FILE = "storage-caps.json"

    private val _state = MutableStateFlow(StorageCacheState())
    val state: StateFlow<StorageCacheState> = _state.asStateFlow()

    /** The saved limits; the defaults when there is no file or it cannot be read. */
    fun loadCaps(): StorageCaps =
        RcloneFiles.read(CAPS_FILE)?.let { text ->
            runCatching { json.decodeFromString(StorageCaps.serializer(), text).sane() }.getOrNull()
        } ?: StorageCaps()

    /** Loads the saved limits and trims to them. Called when the rclone side starts, and when the screen opens. */
    fun applyCaps() {
        val caps = loadCaps()
        applyToStore(caps)
        _state.update { it.copy(caps = caps) }
    }

    private fun applyToStore(caps: StorageCaps) {
        RcloneDiskCache.store.setPrefixCap(RcloneDiskCache.META_PREFIX, caps.metadataMb * MB)
        RcloneDiskCache.store.setPrefixCap(RcloneDiskCache.LIST_PREFIX, caps.listingsMb * MB)
    }

    fun refresh(art: ArtDiskAccess?) {
        scope.launch { lock.withLock { read(art) } }
    }

    fun setCapMb(kind: CacheKind, mb: Int, art: ArtDiskAccess?) {
        scope.launch {
            lock.withLock {
                val caps = _state.value.caps.withCap(kind, mb)
                RcloneFiles.write(CAPS_FILE, json.encodeToString(StorageCaps.serializer(), caps))
                applyToStore(caps)
                _state.update { it.copy(caps = caps) }
                read(art)
            }
        }
    }

    fun clear(kind: CacheKind, art: ArtDiskAccess?, remote: String? = null) {
        scope.launch {
            lock.withLock {
                _state.update { it.copy(busy = true) }
                try {
                    clearKind(kind, art, remote)
                } finally {
                    read(art)
                }
            }
        }
    }

    /** "Clear all caches": the index and downloads only when ticked. */
    fun clearAll(includeIndex: Boolean, includeDownloads: Boolean, art: ArtDiskAccess?) {
        scope.launch {
            lock.withLock {
                _state.update { it.copy(busy = true) }
                try {
                    for (kind in StorageCachePlan.kindsToClear(includeIndex, includeDownloads)) clearKind(kind, art, null)
                } finally {
                    read(art)
                }
            }
        }
    }

    private suspend fun clearKind(kind: CacheKind, art: ArtDiskAccess?, remote: String?) {
        try {
            withContext(Dispatchers.Default) {
                when (kind) {
                    CacheKind.Metadata -> RcloneDiskCache.store.clearUnder(RcloneDiskCache.META_PREFIX)
                    CacheKind.Listings -> RcloneDiskCache.store.clearUnder(RcloneDiskCache.LIST_PREFIX)
                    CacheKind.Art -> art?.clear?.invoke()
                    CacheKind.Index -> {
                        val remotes = if (remote != null) listOf(remote) else RcloneIndexing.remoteFileCounts().keys.toList()
                        for (name in remotes) RcloneIndexing.clearRemote(name)
                    }
                    CacheKind.Downloads -> Unit
                }
            }
            if (kind == CacheKind.Downloads) {
                // The downloads state is owned by the main thread.
                withContext(Dispatchers.Main) {
                    val ids = DownloadsRepository.uiState.value.items.map { it.id }
                    if (ids.isNotEmpty()) DownloadsRepository.cancelDownloads(ids)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w { "clear $kind failed: ${e.message?.take(120)}" }
        }
    }

    private suspend fun read(art: ArtDiskAccess?) {
        val caps = _state.value.caps
        val rows = withContext(Dispatchers.Default) {
            buildList {
                add(StorageRow(CacheKind.Metadata, RcloneDiskCache.store.bytesUnder(RcloneDiskCache.META_PREFIX), caps.metadataMb))
                if (art != null) {
                    val inForce = (art.maxSize() / MB).toInt().takeIf { it > 0 }
                    add(StorageRow(CacheKind.Art, art.size(), caps.artMb, inForceMb = inForce))
                }
                add(StorageRow(CacheKind.Listings, RcloneDiskCache.store.bytesUnder(RcloneDiskCache.LIST_PREFIX), caps.listingsMb))
                // Asking the index opens (and so creates) its database: only when a cloud config exists.
                if (RcloneFiles.read(RCLONE_CONFIG_FILE) != null) {
                    val counts = RcloneIndexing.remoteFileCounts()
                    val total = RcloneIndexing.sizeBytes()
                    val allFiles = counts.values.sum()
                    add(StorageRow(CacheKind.Index, total))
                    for ((name, files) in counts.entries.sortedBy { it.key }) {
                        add(StorageRow(CacheKind.Index, StorageCachePlan.indexShare(total, files, allFiles), remote = name, approximate = true))
                    }
                }
                add(StorageRow(CacheKind.Downloads, DownloadsRepository.uiState.value.items.sumOf { it.downloadedBytes }))
            }
        }
        _state.update { it.copy(rows = rows, loaded = true, busy = false) }
    }

    private const val MB = 1024L * 1024L
}
