package com.nuvio.app.features.p2p

import android.util.Log
import com.nuvio.app.core.network.DnsProvider
import com.nuvio.app.core.network.DohClient
import com.nuvio.app.core.network.DohEndpoint
import com.nuvio.app.core.network.NuvioDns
import com.nuvio.app.core.network.SharedOkHttpClient
import com.nuvio.app.fork.ForkTorrentHooks // fork:torrent:trackers
import com.nuvio.engine.NuvioEngine
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.Request
import okio.BufferedSource

private const val TAG = "P2pMetadata"

internal const val METADATA_TIMEOUT_MS = 40_000L
internal const val METADATA_ATTEMPTS = 2
private const val CACHE_FETCH_TIMEOUT_MS = 10_000L
// The engine refuses a .torrent above this, so a larger mirror body is no use to it.
internal const val MAX_TORRENT_BYTES = 4L * 1024 * 1024

/** Magnet for [request]: the stream's own trackers first, then the public list. */
internal fun magnetForRequest(request: P2pStreamRequest): String = buildP2pMagnetUri(
    request.infoHash,
    ForkTorrentHooks.magnetTrackers(request), // fork:torrent:trackers
)

/** Adds the torrent to this engine, racing the BEP 9 metadata exchange against a `.torrent` cache. */
internal suspend fun NuvioEngine.addMagnetRacingCache(
    infoHash: String,
    magnetUri: String,
    allowCaches: Boolean = true, // fork:torrent:private-caches
): String =
    addTorrentWithMetadataRace(
        infoHash = infoHash,
        magnetUri = magnetUri,
        addMagnet = { addMagnet(it) },
        addTorrent = { addTorrent(it) },
        remove = { removeTorrent(it) },
        fetchCached = if (allowCaches) ::fetchCachedTorrent else { _ -> null }, // fork:torrent:private-caches
        log = { Log.w(TAG, it) },
    )

/**
 * Magnets without metadata used to wait forever. Each attempt now races the swarm against the
 * caches and takes whichever answers first; a stalled attempt is dropped and retried once, then
 * fails with a clear message.
 */
internal suspend fun addTorrentWithMetadataRace(
    infoHash: String,
    magnetUri: String,
    addMagnet: suspend (String) -> String,
    addTorrent: suspend (ByteArray) -> String,
    remove: suspend (String) -> Unit,
    fetchCached: suspend (String) -> ByteArray?,
    timeoutMs: Long = METADATA_TIMEOUT_MS,
    attempts: Int = METADATA_ATTEMPTS,
    log: (String) -> Unit = {},
): String {
    val hash = canonicalP2pInfoHash(infoHash)
    var lastError: Throwable? = null
    repeat(attempts) { attempt ->
        val outcome = runCatching {
            withTimeoutOrNull(timeoutMs) { raceOnce(magnetUri, addMagnet, addTorrent, fetchCached, hash) }
        }
        outcome.exceptionOrNull()?.let { error ->
            if (error is CancellationException) throw error
            lastError = error
        }
        outcome.getOrNull()?.let { return it }
        log("metadata attempt ${attempt + 1}/$attempts failed for ${hash.take(12)}: ${lastError?.message ?: "timeout"}")
        withContext(NonCancellable) { runCatching { remove(hash) } }
    }
    val reason = lastError?.message?.let { " ($it)" }.orEmpty()
    throw P2pStreamingException(
        "Could not get the torrent's metadata. No peer answered in ${attempts * timeoutMs / 1000} s$reason. " +
            "The torrent may be dead; try another source.",
    )
}

private suspend fun raceOnce(
    magnetUri: String,
    addMagnet: suspend (String) -> String,
    addTorrent: suspend (ByteArray) -> String,
    fetchCached: suspend (String) -> ByteArray?,
    hash: String,
): String = coroutineScope {
    val result = CompletableDeferred<String>()
    val failures = AtomicInteger(0)
    fun failed(error: Throwable) {
        if (failures.incrementAndGet() >= 2) result.completeExceptionally(error)
    }
    launch {
        try {
            result.complete(addMagnet(magnetUri))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failed(error)
        }
    }
    launch {
        try {
            val bytes = fetchCached(hash)
            if (bytes == null) failed(IOException("no cached .torrent")) else result.complete(addTorrent(bytes))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failed(error)
        }
    }
    val id = result.await()
    coroutineContext.cancelChildren()
    id
}

/**
 * Public `.torrent` caches. Most come and go, so every one is tried at once; a body only counts
 * when its info hash matches (see [torrentMatchesInfoHash]), so a dead or hostile mirror costs nothing.
 */
internal val CACHE_URLS = listOf(
    "https://itorrents.org/torrent/%s.torrent",
    "https://torrage.info/torrent.php?h=%s",
    "https://btcache.me/torrent/%s",
    "https://watercache.nanobytes.org/get/%s",
    "https://thetorrent.org/%s.torrent",
    "http://reflektor.karmorra.info/torrent/%s.torrent",
    "https://zoink.ch/torrent/%s.torrent",
    "http://itorrents.org/torrent/%s.torrent",
)

/**
 * System DNS first (the user's own provider choice included); when that fails to resolve a host,
 * asks Cloudflare, Google and Quad9 over HTTPS in turn. Cache hosts get blocked or poisoned by
 * some ISPs, which made every cache lookup fail while the swarm was still gathering metadata.
 */
internal class DohFallbackDns(
    private val primary: Dns,
    private val resolvers: List<(String) -> List<InetAddress>> = DEFAULT_RESOLVERS,
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val failure = try {
            return primary.lookup(hostname).ifEmpty { throw UnknownHostException(hostname) }
        } catch (error: IOException) {
            error
        }
        for (resolve in resolvers) {
            val found = runCatching { resolve(hostname) }.getOrNull().orEmpty()
            if (found.isNotEmpty()) return found
        }
        throw failure
    }

    companion object {
        private val DEFAULT_RESOLVERS: List<(String) -> List<InetAddress>> = listOf(
            DnsProvider.CLOUDFLARE, DnsProvider.GOOGLE, DnsProvider.QUAD9,
        ).mapNotNull { DohEndpoint.forProvider(it) }
            .map { endpoint -> { host: String -> DohClient.resolve(endpoint, host).addresses } }
    }
}

private val cacheClient by lazy {
    SharedOkHttpClient.base.newBuilder()
        .dns(DohFallbackDns(NuvioDns))
        .callTimeout(CACHE_FETCH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
}

/** The first valid `.torrent` any cache has for [infoHash] (v1 hashes only), or null. */
internal suspend fun fetchCachedTorrent(infoHash: String): ByteArray? {
    if (infoHash.length != 40) return null
    val client = cacheClient
    return coroutineScope {
        val lookups = CACHE_URLS.map { template ->
            async(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val request = Request.Builder().url(template.format(infoHash)).build()
                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use null
                        val body = response.body ?: return@use null
                        if (body.contentLength() > MAX_TORRENT_BYTES) return@use null
                        // A chunked body has no length up front: never buffer more than the cap.
                        readCapped(body.source(), MAX_TORRENT_BYTES)?.takeIf { torrentMatchesInfoHash(it, infoHash) }
                    }
                }.getOrNull()
            }
        }
        val pending = lookups.toMutableList()
        var found: ByteArray? = null
        while (found == null && pending.isNotEmpty()) {
            val (done, bytes) = select<Pair<kotlinx.coroutines.Deferred<ByteArray?>, ByteArray?>> {
                pending.forEach { lookup -> lookup.onAwait { lookup to it } }
            }
            pending.remove(done)
            found = bytes
        }
        lookups.forEach { it.cancel() }
        found
    }
}

/** All of [source], or null when it holds more than [maxBytes]; reads at most one byte past the cap. */
internal fun readCapped(source: BufferedSource, maxBytes: Long): ByteArray? {
    source.request(maxBytes + 1)
    return if (source.buffer.size > maxBytes) null else source.readByteArray()
}

/** True when the SHA-1 of the bencoded `info` dictionary in [torrent] equals [infoHash]. */
internal fun torrentMatchesInfoHash(torrent: ByteArray, infoHash: String): Boolean {
    val range = bencodeInfoRange(torrent) ?: return false
    val digest = MessageDigest.getInstance("SHA-1").digest(torrent.copyOfRange(range.first, range.last + 1))
    return digest.joinToString("") { "%02x".format(it) }.equals(infoHash, ignoreCase = true)
}

/** Byte range of the value under the top-level `info` key, or null for anything not a torrent. */
internal fun bencodeInfoRange(data: ByteArray): IntRange? {
    if (data.isEmpty() || data[0] != 'd'.code.toByte()) return null
    return try {
        var i = 1
        while (i < data.size && data[i] != 'e'.code.toByte()) {
            val keyEnd = bencodeSkip(data, i)
            val key = bencodeString(data, i)
            val valueEnd = bencodeSkip(data, keyEnd)
            if (key == "info") return keyEnd until valueEnd
            i = valueEnd
        }
        null
    } catch (_: RuntimeException) {
        null
    }
}

private fun bencodeString(data: ByteArray, start: Int): String {
    var colon = start
    while (data[colon] != ':'.code.toByte()) colon++
    val length = String(data, start, colon - start, Charsets.US_ASCII).toInt()
    return String(data, colon + 1, length, Charsets.ISO_8859_1)
}

/** Index just past the bencoded value starting at [start]; throws on malformed data. */
private fun bencodeSkip(data: ByteArray, start: Int): Int {
    var i = start
    when (data[i].toInt().toChar()) {
        'i' -> {
            while (data[i] != 'e'.code.toByte()) i++
            return i + 1
        }
        'l', 'd' -> {
            i++
            while (data[i] != 'e'.code.toByte()) i = bencodeSkip(data, i)
            return i + 1
        }
        else -> {
            var colon = i
            while (data[colon] != ':'.code.toByte()) colon++
            val length = String(data, i, colon - i, Charsets.US_ASCII).toInt()
            require(length >= 0 && colon + 1 + length <= data.size)
            return colon + 1 + length
        }
    }
}
