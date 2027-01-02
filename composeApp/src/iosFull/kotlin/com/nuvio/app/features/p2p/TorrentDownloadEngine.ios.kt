@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.nuvio.app.features.p2p

import cnames.structs.nuvio_engine
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_EVENT_STREAM_PREPARED
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_EVENT_STREAM_STOPPED
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_EVENT_TORRENT_ERROR
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_EVENT_TORRENT_METADATA_READY
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_EVENT_TORRENT_REMOVED
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_STATUS_NO_EVENT
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_STATUS_OK
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_STORAGE_DISK
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_TORRENT_PROFILE_FAST
import com.nuvio.app.features.p2p.native.NUVIO_ENGINE_UPLOAD_DISABLED
import com.nuvio.app.features.p2p.native.nuvio_engine_add_torrent
import com.nuvio.app.features.p2p.native.nuvio_engine_config
import com.nuvio.app.features.p2p.native.nuvio_engine_config_init_sized
import com.nuvio.app.features.p2p.native.nuvio_engine_create
import com.nuvio.app.features.p2p.native.nuvio_engine_destroy
import com.nuvio.app.features.p2p.native.nuvio_engine_event
import com.nuvio.app.features.p2p.native.nuvio_engine_event_init_sized
import com.nuvio.app.features.p2p.native.nuvio_engine_file
import com.nuvio.app.features.p2p.native.nuvio_engine_file_init_sized
import com.nuvio.app.features.p2p.native.nuvio_engine_get_file
import com.nuvio.app.features.p2p.native.nuvio_engine_get_stream_stats
import com.nuvio.app.features.p2p.native.nuvio_engine_stream_stats
import com.nuvio.app.features.p2p.native.nuvio_engine_stream_stats_init_sized
import com.nuvio.app.features.p2p.native.nuvio_engine_get_file_count
import com.nuvio.app.features.p2p.native.nuvio_engine_poll_event
import com.nuvio.app.features.p2p.native.nuvio_engine_prepare_stream
import com.nuvio.app.features.p2p.native.nuvio_engine_remove_torrent
import com.nuvio.app.features.p2p.native.nuvio_engine_status_message
import com.nuvio.app.features.p2p.native.nuvio_engine_stop_stream
import com.nuvio.app.features.p2p.native.nuvio_engine_stream_request
import com.nuvio.app.features.p2p.native.nuvio_engine_stream_request_init_sized
import com.nuvio.app.features.p2p.native.nuvio_engine_torrent_request
import com.nuvio.app.features.p2p.native.nuvio_engine_torrent_request_init_sized
import com.nuvio.app.fork.ForkTorrentHooks // fork:torrent:peers
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ULongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSLog
import platform.Foundation.NSProcessInfo

private const val MetadataTimeoutMs = 60_000L
private const val CommandTimeoutMs = 10_000L
private const val EventPollIntervalMs = 20L
private const val MaxUnclaimedEvents = 256
private const val MemoryCacheCapacityBytes = 64L * 1024L * 1024L

private data class DownloadEvent(
    val type: UInt,
    val requestId: ULong,
    val torrentId: String?,
    val message: String?,
    val streamId: String?,
    val streamUrl: String?,
)

private class DownloadStream(val id: String, val url: String)

/**
 * One native engine handle. Several coroutines issue commands at once (a download, a metadata
 * prefetch, a cleanup), so a single poller drains the engine's event queue and each command
 * picks its own reply by request id. Every native call runs under [nativeLock], which also keeps
 * [close] from destroying the handle under a call.
 */
private class DownloadEngineHandle(private val handle: CPointer<nuvio_engine>) {
    private val nativeLock = Mutex()
    private val eventLock = Mutex()
    private val events = ArrayList<DownloadEvent>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var closed = false
    private val poller: Job = scope.launch {
        while (isActive) {
            val event = runCatching { native { pollEvent() } }.getOrNull()
            if (event == null) {
                delay(EventPollIntervalMs)
            } else {
                eventLock.withLock {
                    events += event
                    // Replies nobody waits for (for example "torrent added") must not pile up.
                    while (events.size > MaxUnclaimedEvents) events.removeAt(0)
                }
            }
        }
    }

    suspend fun close() {
        poller.cancelAndJoin()
        nativeLock.withLock {
            if (closed) return
            closed = true
            nuvio_engine_destroy(handle)
        }
    }

    /** Adds the magnet and waits for its metadata; returns the engine's id for the torrent. */
    suspend fun addMagnet(magnet: String): String {
        val requestId = native {
            memScoped {
                val request = alloc<nuvio_engine_torrent_request>()
                nuvio_engine_torrent_request_init_sized(
                    request.ptr,
                    sizeOf<nuvio_engine_torrent_request>().toUInt(),
                )
                request.magnet_uri = magnet.cstr.getPointer(this)
                request.source_type = 0u
                val output = alloc<ULongVar>()
                checkStatus(nuvio_engine_add_torrent(handle, request.ptr, output.ptr))
                output.value
            }
        }
        return awaitEvent(requestId, NUVIO_ENGINE_EVENT_TORRENT_METADATA_READY, MetadataTimeoutMs).torrentId
            ?: throw P2pStreamingException("Torrent metadata event omitted its identifier")
    }

    suspend fun files(torrentId: String): List<P2pTorrentFile> = native {
        memScoped {
            val count = alloc<ULongVar>()
            checkStatus(nuvio_engine_get_file_count(handle, torrentId, count.ptr))
            val file = alloc<nuvio_engine_file>()
            (0 until count.value.toInt()).map { position ->
                nuvio_engine_file_init_sized(file.ptr, sizeOf<nuvio_engine_file>().toUInt())
                checkStatus(nuvio_engine_get_file(handle, torrentId, position.convert(), file.ptr))
                P2pTorrentFile(file.index.toInt(), file.path.toKString(), file.size.toLong())
            }
        }
    }

    suspend fun prepareStream(torrentId: String, fileIndex: Int?, filename: String?): DownloadStream {
        val requestId = native {
            memScoped {
                val request = alloc<nuvio_engine_stream_request>()
                nuvio_engine_stream_request_init_sized(
                    request.ptr,
                    sizeOf<nuvio_engine_stream_request>().toUInt(),
                )
                request.torrent_id = torrentId.cstr.getPointer(this)
                request.file_index = fileIndex?.toUInt() ?: UInt.MAX_VALUE
                request.filename_hint = filename?.cstr?.getPointer(this)
                val output = alloc<ULongVar>()
                checkStatus(nuvio_engine_prepare_stream(handle, request.ptr, output.ptr))
                output.value
            }
        }
        val event = awaitEvent(requestId, NUVIO_ENGINE_EVENT_STREAM_PREPARED, MetadataTimeoutMs)
        return DownloadStream(
            id = event.streamId ?: throw P2pStreamingException("Stream event omitted its identifier"),
            url = event.streamUrl ?: throw P2pStreamingException("Stream event omitted its URL"),
        )
    }

    /** Peers, seeds and rate of a running stream, for the download row. */
    suspend fun streamStats(streamId: String): P2pDownloadStreamStats = native {
        memScoped {
            val stats = alloc<nuvio_engine_stream_stats>()
            nuvio_engine_stream_stats_init_sized(stats.ptr, sizeOf<nuvio_engine_stream_stats>().toUInt())
            checkStatus(nuvio_engine_get_stream_stats(handle, streamId, stats.ptr))
            P2pDownloadStreamStats(
                connectedPeers = stats.connected_peers.toInt(),
                connectedSeeds = stats.connected_seeds.toInt(),
                downloadRateBytesPerSecond = stats.download_rate_bytes_per_second.toLong(),
            )
        }
    }

    suspend fun stopStream(streamId: String) {
        val requestId = native {
            memScoped {
                val output = alloc<ULongVar>()
                checkStatus(nuvio_engine_stop_stream(handle, streamId, output.ptr))
                output.value
            }
        }
        awaitEvent(requestId, NUVIO_ENGINE_EVENT_STREAM_STOPPED, CommandTimeoutMs)
    }

    suspend fun removeTorrent(torrentId: String) {
        val requestId = native {
            memScoped {
                val output = alloc<ULongVar>()
                checkStatus(nuvio_engine_remove_torrent(handle, torrentId, output.ptr))
                output.value
            }
        }
        awaitEvent(requestId, NUVIO_ENGINE_EVENT_TORRENT_REMOVED, CommandTimeoutMs)
    }

    private suspend fun <R> native(block: () -> R): R = nativeLock.withLock {
        if (closed) throw P2pStreamingException("The download engine is closed")
        block()
    }

    private suspend fun awaitEvent(requestId: ULong, expectedType: UInt, timeoutMs: Long): DownloadEvent {
        val reply = withTimeoutOrNull(timeoutMs) {
            var found: DownloadEvent? = null
            while (found == null) {
                found = takeReply(requestId, expectedType)
                if (found == null) delay(EventPollIntervalMs)
            }
            found
        } ?: throw P2pStreamingException("The torrent engine did not answer in time")
        if (reply.type == NUVIO_ENGINE_EVENT_TORRENT_ERROR) {
            throw P2pStreamingException(reply.message ?: "Torrent engine command failed")
        }
        return reply
    }

    private suspend fun takeReply(requestId: ULong, expectedType: UInt): DownloadEvent? = eventLock.withLock {
        val reply = events.firstOrNull {
            it.requestId == requestId &&
                (it.type == expectedType || it.type == NUVIO_ENGINE_EVENT_TORRENT_ERROR)
        }
        if (reply != null) events.removeAll { it.requestId == requestId }
        reply
    }

    private fun pollEvent(): DownloadEvent? = memScoped {
        val event = alloc<nuvio_engine_event>()
        nuvio_engine_event_init_sized(event.ptr, sizeOf<nuvio_engine_event>().toUInt())
        val status = nuvio_engine_poll_event(handle, event.ptr)
        if (status == NUVIO_ENGINE_STATUS_NO_EVENT) return@memScoped null
        checkStatus(status)
        DownloadEvent(
            type = event.type,
            requestId = event.request_id,
            torrentId = event.torrent_id.toKString().ifBlank { null },
            message = event.message.toKString().ifBlank { null },
            streamId = event.stream_id.toKString().ifBlank { null },
            streamUrl = event.stream_url.toKString().ifBlank { null },
        )
    }

    private fun checkStatus(status: UInt) {
        if (status == NUVIO_ENGINE_STATUS_OK) return
        val message = nuvio_engine_status_message(status)?.toKString() ?: "Nuvio Engine status $status"
        throw P2pStreamingException(message)
    }
}

/**
 * A second Nuvio Engine instance just for downloads, with its own state and cache folders, so
 * torrent downloads run next to playback (which owns [P2pStreamingEngine]). It is created with
 * the first download and shut down after the last one, and never uploads.
 *
 * A torrent is shared by every holder of its info hash (two episodes of one season pack, or a
 * download next to its prefetched metadata) and is only removed with the last one.
 *
 * A second handle is safe next to playback's: the engine binds its peer port to an ephemeral
 * one (listen_interfaces "0.0.0.0:0" in libtorrent_backend.cpp) and its loopback HTTP server to
 * its own bound port, and holds no process-wide state; Android already runs two instances.
 */
internal actual object IosTorrentDownloadEngine {
    actual val isAvailable: Boolean = true

    // iOS jetsam limits and the shared memory budget with playback: one transfer at a time.
    actual val maxParallel: Int = 1

    private class Held(val id: String, var refs: Int)
    private class Prepared(val engine: DownloadEngineHandle, val hash: String)

    private val slots = Semaphore(maxParallel)
    private val lock = Mutex()
    private val addLock = Mutex()
    private var engine: DownloadEngineHandle? = null
    private val held = HashMap<String, Held>()
    private val prepared = HashMap<String, Prepared>()
    private var users = 0

    actual suspend fun prepare(key: String, request: P2pStreamRequest) {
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

    actual suspend fun discard(key: String) {
        val hold = lock.withLock { prepared.remove(key) } ?: return
        withContext(NonCancellable) {
            releaseTorrent(hold.engine, hold.hash)
            release(hold.engine)
        }
    }

    actual suspend fun <T> withStream(
        request: P2pStreamRequest,
        preparedKey: String?,
        block: suspend (String) -> T,
    ): T = ForkTorrentHooks.withSlot(preparedKey, slots) { // fork:torrent:peers
        val active = acquire()
        var hash: String? = null
        var streamId: String? = null
        try {
            val torrentHash = retain(active, request)
            hash = torrentHash
            preparedKey?.let { discard(it) }
            val id = lock.withLock { checkNotNull(held[torrentHash]).id }
            val fileIndex = if (request.fileIdx == null && request.episode != null) {
                pickP2pTorrentFile(active.files(id), null, request.filename, request.season, request.episode)
                    ?: throw P2pStreamingException("No file in this torrent matches episode ${request.episode}")
            } else {
                request.fileIdx
            }
            val stream = active.prepareStream(id, fileIndex, request.filename)
            streamId = stream.id
            ForkTorrentHooks.withStatsFeed(preparedKey, sample = { // fork:torrent:peers
                runCatching { active.streamStats(stream.id) }.getOrNull()
            }) { block(stream.url) }
        } finally {
            withContext(NonCancellable) {
                streamId?.let { runCatching { active.stopStream(it) } }
                hash?.let { releaseTorrent(active, it) }
                release(active)
            }
        }
    }

    /** Adds the torrent (or joins the holders of an already added one) and returns its canonical hash. */
    private suspend fun retain(active: DownloadEngineHandle, request: P2pStreamRequest): String {
        val hash = canonicalP2pInfoHash(request.infoHash)
        if (join(hash)) return hash
        // One add at a time: adding a magnet the engine already holds may be refused.
        addLock.withLock {
            if (join(hash)) return hash
            val magnet = buildP2pMagnetUri(
                request.infoHash,
                ForkTorrentHooks.magnetTrackers(request), // fork:torrent:trackers
            )
            val id = try {
                active.addMagnet(magnet)
            } catch (error: Throwable) {
                // The torrent's id is its hash; drop the half-added one so it does not keep fetching.
                withContext(NonCancellable) { runCatching { active.removeTorrent(hash) } }
                throw error
            }
            lock.withLock { held[hash] = Held(id, 1) }
        }
        return hash
    }

    private suspend fun join(hash: String): Boolean = lock.withLock {
        val existing = held[hash] ?: return@withLock false
        existing.refs++
        true
    }

    private suspend fun releaseTorrent(active: DownloadEngineHandle, hash: String) {
        val id = lock.withLock {
            val current = held[hash] ?: return
            if (--current.refs > 0) return
            held.remove(hash)
            current.id
        }
        runCatching { active.removeTorrent(id) }
    }

    private suspend fun acquire(): DownloadEngineHandle = lock.withLock {
        val current = engine ?: create().also { engine = it }
        users++
        current
    }

    private suspend fun release(released: DownloadEngineHandle) {
        val shutDown = lock.withLock {
            users--
            if (users == 0 && engine === released) {
                engine = null
                held.clear()
                released
            } else {
                null
            }
        }
        shutDown?.let { runCatching { it.close() } }
    }

    private fun create(): DownloadEngineHandle {
        val root = "${NSHomeDirectory()}/Library/Caches/NuvioEngineDownloads"
        // Nothing here outlives the app run: downloads re-add their torrent by magnet, so what a
        // killed run left behind is dropped instead of being picked up and kept downloading.
        NSFileManager.defaultManager.removeItemAtPath(root, error = null)
        val state = "$root/state"
        val cache = "$root/cache"
        createDirectory(state)
        createDirectory(cache)
        val created = memScoped {
            val config = alloc<nuvio_engine_config>()
            nuvio_engine_config_init_sized(config.ptr, sizeOf<nuvio_engine_config>().toUInt())
            config.data_directory = state.cstr.getPointer(this)
            config.cache_directory = cache.cstr.getPointer(this)
            config.memory_cache_capacity_bytes = MemoryCacheCapacityBytes.toULong()
            // Disk storage, not the bounded memory store: the transfer reads far-apart ranges at
            // once and each keeps its own piece window. The engine drops it with the torrent.
            config.disk_cache_capacity_bytes = P2pCacheSize.GB_2.bytes.toULong()
            config.storage_mode = NUVIO_ENGINE_STORAGE_DISK
            config.memory_storage_capacity_bytes = p2pMemoryStorageCapacityBytes(
                totalMemoryBytes = NSProcessInfo.processInfo.physicalMemory.toLong(),
                lowRamDevice = false,
            ).toULong()
            config.upload_mode = NUVIO_ENGINE_UPLOAD_DISABLED
            config.upload_limit_bytes_per_second = 0uL
            config.stream_inactivity_timeout_milliseconds = 0u
            config.warm_torrent_timeout_milliseconds = 60_000u
            config.tls_ca_bundle_path = null
            // Always the Fast profile, whatever the playback profile is (it holds peers back).
            config.torrent_profile = NUVIO_ENGINE_TORRENT_PROFILE_FAST
            val output = alloc<CPointerVar<nuvio_engine>>()
            val status = nuvio_engine_create(config.ptr, output.ptr)
            if (status != NUVIO_ENGINE_STATUS_OK) {
                throw P2pStreamingException(
                    nuvio_engine_status_message(status)?.toKString() ?: "Nuvio Engine status $status",
                )
            }
            output.value ?: throw P2pStreamingException("Nuvio Engine returned an empty handle")
        }
        NSLog("NuvioP2PDiag: download engine created")
        return DownloadEngineHandle(created)
    }

    private fun createDirectory(path: String) {
        check(
            NSFileManager.defaultManager.createDirectoryAtPath(
                path,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            ),
        ) { "Could not create the download engine directory" }
    }
}
