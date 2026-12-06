package com.nuvio.app.features.p2p

import com.nuvio.engine.NuvioEngine
import com.nuvio.engine.NuvioEngineConfig
import java.io.File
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
 */
internal object TorrentDownloadEngine {
    const val MAX_PARALLEL = 3

    private val slots = Semaphore(MAX_PARALLEL)
    private val lock = Mutex()
    private var engine: NuvioEngine? = null
    @Volatile private var users = 0

    /** Downloads currently holding the engine, a hint for how many segments each may open. */
    val activeTorrents: Int get() = users

    /** Starts [request] on the download engine and runs [block] with its loopback URL, then releases it. */
    suspend fun <T> withStream(request: P2pStreamRequest, block: suspend (String) -> T): T =
        slots.withPermit {
            val active = acquire()
            var torrentId: String? = null
            var streamId: String? = null
            try {
                val id = active.addMagnetRacingCache(request.infoHash, magnetForRequest(request))
                torrentId = id
                val fileIndex = if (request.fileIdx == null && request.episode != null) {
                    val files = active.files(id).map { P2pTorrentFile(it.index, it.path, it.size) }
                    pickP2pTorrentFile(files, null, request.filename, request.season, request.episode)
                        ?: throw P2pStreamingException("No file in this torrent matches episode ${request.episode}")
                } else {
                    request.fileIdx
                }
                val stream = active.prepareStream(torrentId = id, fileIndex = fileIndex, filenameHint = request.filename)
                streamId = stream.id
                block(stream.url)
            } finally {
                withContext(NonCancellable) {
                    streamId?.let { runCatching { active.stopStream(it) } }
                    torrentId?.let { runCatching { active.removeTorrent(it) } }
                    release(active)
                }
            }
        }

    private suspend fun acquire(): NuvioEngine = lock.withLock {
        val current = engine ?: create().also { engine = it }
        users++
        current
    }

    private suspend fun release(released: NuvioEngine) {
        val shutDown = lock.withLock {
            users--
            if (users == 0 && engine === released) {
                engine = null
                released
            } else {
                null
            }
        }
        shutDown?.let { runCatching { it.shutdown() } }
    }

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
