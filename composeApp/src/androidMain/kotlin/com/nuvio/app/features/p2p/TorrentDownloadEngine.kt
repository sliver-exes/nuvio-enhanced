package com.nuvio.app.features.p2p

import com.nuvio.app.fork.ForkTorrentHooks // fork:torrent:peers
import com.nuvio.engine.NuvioEngine
import com.nuvio.engine.NuvioEngineConfig
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * A second Nuvio Engine instance just for downloads, with its own state and cache folders, so
 * torrent downloads run next to playback (which owns [P2pStreamingEngine]) and next to each other.
 * It is created with the first download and shut down after the last one, and never uploads.
 *
 * A torrent is shared by every holder of its info hash (two episodes of one season pack, or a
 * download next to its prefetched metadata) and is only removed with the last one; removing it
 * under another download made that one's stream answer 404.
 */
internal object TorrentDownloadEngine {
    const val MAX_PARALLEL = 3

    private class Held(val id: String, var refs: Int)
    private class Prepared(val engine: NuvioEngine, val hash: String)

    private val slots = Semaphore(MAX_PARALLEL)
    private val lock = Mutex()
    private val held = HashMap<String, Held>()
    private val prepared = HashMap<String, Prepared>()
    private val lease = EngineLease(lock, create = ::create, shutdown = { it.shutdown() }, onIdle = { held.clear() })
    private val streaming = AtomicInteger(0)

    /** Downloads currently transferring, a hint for how many segments each may open. */
    val activeTorrents: Int get() = streaming.get()

    /**
     * Fetches the metadata of [request] ahead of its download and keeps the torrent until
     * [withStream] takes it over with the same [key] or [discard] drops it.
     */
    suspend fun prepare(key: String, request: P2pStreamRequest) {
        discard(key)
        val active = acquire()
        var hash: String? = null
        try {
            val torrentHash = retain(active, request)
            hash = torrentHash
            lock.withLock { prepared[key] = Prepared(active, torrentHash) }
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                hash?.let { releaseTorrent(active, it) }
                release(active)
            }
            throw error
        }
    }

    /** Drops what [prepare] kept for [key], if anything. */
    suspend fun discard(key: String) {
        val hold = lock.withLock { prepared.remove(key) } ?: return
        withContext(NonCancellable) {
            releaseTorrent(hold.engine, hold.hash)
            release(hold.engine)
        }
    }

    /**
     * Starts [request] on the download engine and runs [block] with its loopback URL, then releases it.
     * A torrent prepared under [preparedKey] skips the metadata wait.
     */
    suspend fun <T> withStream(
        request: P2pStreamRequest,
        preparedKey: String? = null,
        block: suspend (String) -> T,
    ): T = ForkTorrentHooks.withSlot(preparedKey, slots) { // fork:torrent:peers
        val active = acquire()
        streaming.incrementAndGet()
        var hash: String? = null
        var streamId: String? = null
        try {
            val torrentHash = retain(active, request)
            hash = torrentHash
            preparedKey?.let { discard(it) }
            val id = lock.withLock { checkNotNull(held[torrentHash]).id }
            val fileIndex = if (request.fileIdx == null && request.episode != null) {
                val files = active.files(id).map { P2pTorrentFile(it.index, it.path, it.size) }
                pickP2pTorrentFile(files, null, request.filename, request.season, request.episode)
                    ?: throw P2pStreamingException("No file in this torrent matches episode ${request.episode}")
            } else {
                request.fileIdx
            }
            val stream = active.prepareStream(torrentId = id, fileIndex = fileIndex, filenameHint = request.filename)
            streamId = stream.id
            ForkTorrentHooks.withStatsFeed(preparedKey, sample = { // fork:torrent:peers
                runCatching { active.currentStreamStats(stream.id) }.getOrNull()?.let {
                    P2pDownloadStreamStats(it.connectedPeers, it.connectedSeeds, it.downloadRateBytesPerSecond)
                }
            }) { block(stream.url) }
        } finally {
            withContext(NonCancellable) {
                streamId?.let { runCatching { active.stopStream(it) } }
                hash?.let { releaseTorrent(active, it) }
                streaming.decrementAndGet()
                release(active)
            }
        }
    }

    /** Adds the torrent (or joins the holders of an already added one) and returns its canonical hash. */
    private suspend fun retain(active: NuvioEngine, request: P2pStreamRequest): String {
        val hash = canonicalP2pInfoHash(request.infoHash)
        lock.withLock { held[hash]?.let { it.refs++; return hash } }
        val id = active.addMagnetRacingCache(hash, magnetForRequest(request), ForkTorrentHooks.allowPublicCaches(request)) // fork:torrent:private-caches
        val duplicate = lock.withLock {
            val existing = held[hash]
            if (existing == null) {
                held[hash] = Held(id, 1)
                false
            } else {
                existing.refs++
                existing.id != id
            }
        }
        if (duplicate) withContext(NonCancellable) { runCatching { active.removeTorrent(id) } }
        return hash
    }

    private suspend fun releaseTorrent(active: NuvioEngine, hash: String) {
        val id = lock.withLock {
            val current = held[hash] ?: return
            if (--current.refs > 0) return
            held.remove(hash)
            current.id
        }
        runCatching { active.removeTorrent(id) }
    }

    private suspend fun acquire(): NuvioEngine = lease.acquire()

    private suspend fun release(released: NuvioEngine) = lease.release(released)

    private suspend fun create(): NuvioEngine {
        val context = P2pStreamingEngine.requireContext()
        val state = File(context.noBackupFilesDir, "nuvio-engine-downloads/state")
        val cache = File(context.cacheDir, "nuvio-engine-downloads")
        check(state.mkdirs() || state.isDirectory) { "Could not create the download engine state directory" }
        check(cache.mkdirs() || cache.isDirectory) { "Could not create the download engine cache directory" }
        return NuvioEngine.create(
            downloadEngineConfig(
                state = state,
                cache = cache,
                memoryStorageCapacityBytes = P2pStreamingEngine.memoryStorageCapacityBytes(context),
            ),
        )
    }
}

/**
 * Downloads always use the Fast profile, whatever the playback profile is: the playback setting
 * (Soft or Balanced) holds peers and connections back, which made later parallel downloads crawl.
 * Disk storage, not the bounded memory store: the transfer reads several far-apart ranges at once
 * (one per segment), and each keeps its own piece window, which would overflow a memory budget.
 * The engine bounds the cache to 2 GB and drops it with the torrent.
 */
internal fun downloadEngineConfig(
    state: File,
    cache: File,
    memoryStorageCapacityBytes: Long,
): NuvioEngineConfig = buildNuvioEngineConfig(
    stateDirectory = state,
    cacheDirectory = cache,
    uploadEnabled = false,
    torrentProfile = P2pTorrentProfile.FAST,
    cacheSize = P2pCacheSize.GB_2,
    memoryStorageCapacityBytes = memoryStorageCapacityBytes,
)
