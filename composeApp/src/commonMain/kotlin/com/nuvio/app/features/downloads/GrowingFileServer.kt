package com.nuvio.app.features.downloads

import kotlin.math.min
import kotlin.random.Random
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/** Positional reads of a download's file while it grows; one reader serves one connection. */
internal interface GrowingFileReader {
    /** Reads up to [length] bytes at [offset]; -1 when there is nothing at that offset. */
    fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int

    fun close()
}

/** One accepted loopback connection. */
internal interface GrowingConnection {
    /** The request line and headers up to the blank line; null when the peer closed or sent garbage. */
    fun readHead(): String?

    /** Throws when the peer is gone. */
    fun write(buffer: ByteArray, offset: Int, length: Int)

    fun close()
}

internal sealed interface HttpRange {
    /** No usable Range header: the whole body. */
    data object Whole : HttpRange

    data class Part(val start: Long, val endInclusive: Long) : HttpRange

    data object Unsatisfiable : HttpRange
}

/**
 * Parses a single `bytes=` range against [total]. A malformed or multi-range header is ignored
 * (the whole body is served), as RFC 9110 allows; a start at or past the end is unsatisfiable.
 */
internal fun parseHttpRange(header: String?, total: Long): HttpRange {
    val value = header?.trim()?.takeIf { it.startsWith("bytes=", ignoreCase = true) } ?: return HttpRange.Whole
    val spec = value.substring("bytes=".length).trim()
    if (spec.isEmpty() || ',' in spec) return HttpRange.Whole
    val dash = spec.indexOf('-')
    if (dash < 0) return HttpRange.Whole
    val first = spec.substring(0, dash).trim()
    val last = spec.substring(dash + 1).trim()
    if (first.isEmpty()) {
        val suffix = last.toLongOrNull()?.takeIf { it >= 0L } ?: return HttpRange.Whole
        if (suffix == 0L || total <= 0L) return HttpRange.Unsatisfiable
        return HttpRange.Part(maxOf(0L, total - suffix), total - 1)
    }
    val start = first.toLongOrNull()?.takeIf { it >= 0L } ?: return HttpRange.Whole
    val end = if (last.isEmpty()) total - 1 else last.toLongOrNull()?.takeIf { it >= start } ?: return HttpRange.Whole
    if (start >= total) return HttpRange.Unsatisfiable
    return HttpRange.Part(start, min(end, total - 1))
}

internal class HttpRequestHead(val method: String, val path: String, private val headers: Map<String, String>) {
    fun header(name: String): String? = headers[name.lowercase()]
}

internal fun parseHttpRequestHead(head: String): HttpRequestHead? {
    val lines = head.split("\r\n", "\n")
    val request = lines.firstOrNull()?.split(' ')?.filter { it.isNotEmpty() } ?: return null
    if (request.size < 3) return null
    val headers = HashMap<String, String>()
    for (line in lines.drop(1)) {
        val colon = line.indexOf(':')
        if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
    }
    // The query string, if any, plays no part in the lookup.
    return HttpRequestHead(request[0].uppercase(), request[1].substringBefore('?'), headers)
}

/**
 * Answers one HTTP request for a growing file. The body is bounded by the download's safe prefix
 * and never by the file length; past it the response waits (blocks) while the download runs, so the
 * player sees a slow network, not an end of file. Once the download has been stopped for
 * [stoppedGraceMs] without reaching the requested offset the connection is cut.
 */
internal class GrowingFileResponder(
    private val file: GrowingLocalFile,
    private val path: String,
    /** Sleeps one poll interval; returns false once the server was closed. */
    private val pause: () -> Boolean,
    private val pollMs: Long = POLL_MS,
    private val stoppedGraceMs: Long = STOPPED_GRACE_MS,
    private val maxStallMs: Long = MAX_STALL_MS,
) {
    fun respond(connection: GrowingConnection) {
        val head = connection.readHead()?.let(::parseHttpRequestHead) ?: return
        val total = file.totalBytes
        if (head.path != path || total == null || total <= 0L) {
            return sendStatus(connection, "404 Not Found")
        }
        if (head.method != "GET" && head.method != "HEAD") return sendStatus(connection, "405 Method Not Allowed")
        val range = parseHttpRange(head.header("range"), total)
        val (start, end) = when (range) {
            HttpRange.Whole -> 0L to total - 1
            is HttpRange.Part -> range.start to range.endInclusive
            HttpRange.Unsatisfiable -> {
                return sendStatus(connection, "416 Range Not Satisfiable", "Content-Range: bytes */$total\r\n")
            }
        }
        val partial = range is HttpRange.Part
        val status = if (partial) "206 Partial Content" else "200 OK"
        val extra = if (partial) "Content-Range: bytes $start-$end/$total\r\n" else ""
        sendHead(connection, status, end - start + 1, extra)
        if (head.method == "HEAD") return
        stream(connection, start, end)
    }

    private fun stream(connection: GrowingConnection, start: Long, endInclusive: Long) {
        val reader = file.openReaderOrSourceOnly() ?: return // fork:hotfix451
        val remote = GrowingRemoteReads(file) // fork:dl:partial-remote
        try {
            val buffer = ByteArray(CHUNK_BYTES)
            var position = start
            var stalledMs = 0L
            var watch = file.opened(start)
            while (position <= endInclusive) {
                // Read the flag before the prefix: bytes landing in between are seen on the next turn.
                val running = file.isRunning()
                val available = file.readableAt(position) // fork:dl:partial-remote
                if (available > 0L) {
                    val wanted = min(min(buffer.size.toLong(), available), endInclusive - position + 1).toInt()
                    val read = reader.readAt(position, buffer, 0, wanted)
                    if (read > 0) {
                        connection.write(buffer, 0, read)
                        position += read
                        file.readTo(position)
                        watch?.firstByte("loopback server")
                        watch = null
                        stalledMs = 0L
                        continue
                    }
                }
                // Not on disk: fetch it from the source when there is one (a seek past what downloaded).
                val fetched = remote.read(position, running, buffer, 0, minOf(buffer.size.toLong(), endInclusive - position + 1).toInt()) // fork:dl:partial-remote
                if (fetched > 0) {
                    connection.write(buffer, 0, fetched)
                    position += fetched
                    file.readTo(position)
                    watch?.firstByte("loopback server")
                    watch = null
                    stalledMs = 0L
                    continue
                }
                // Nothing safe to send yet: the player buffers until the download catches up.
                if (!running && stalledMs >= stoppedGraceMs) return
                if (stalledMs >= maxStallMs) return
                if (!pause()) return
                stalledMs += pollMs
            }
        } finally {
            remote.close() // fork:dl:partial-remote
            reader.close()
        }
    }

    private fun sendStatus(connection: GrowingConnection, status: String, extra: String = "") =
        sendHead(connection, status, 0L, extra)

    private fun sendHead(connection: GrowingConnection, status: String, length: Long, extra: String) {
        val text = "HTTP/1.1 $status\r\nContent-Type: application/octet-stream\r\nAccept-Ranges: bytes\r\n" +
            "Content-Length: $length\r\n$extra" + "Connection: close\r\n\r\n"
        val bytes = text.encodeToByteArray()
        connection.write(bytes, 0, bytes.size)
    }

    companion object {
        const val POLL_MS = 100L
        const val CHUNK_BYTES = 64 * 1024

        /** A download that stays stopped this long behind the player ends the stream (the player then errors). */
        const val STOPPED_GRACE_MS = 10L * 60 * 1000

        /** Upper bound for a player that went away without closing its socket. */
        const val MAX_STALL_MS = 60L * 60 * 1000
    }
}

/** Platform loopback listener: calls [onConnection] on its own thread for every accepted socket. */
internal interface LoopbackListener {
    val port: Int

    fun close()
}

internal expect fun startLoopbackListener(onConnection: (GrowingConnection) -> Unit): LoopbackListener?

/** Sleeps [ms] on the calling (connection) thread. */
internal expect fun growingServerSleep(ms: Long)

/**
 * Serves one growing local file over HTTP on 127.0.0.1 for libmpv, with Range support and the final
 * size as total length. The URL carries a random token and the final file name.
 */
internal class GrowingFileServer private constructor(
    private val listener: LoopbackListener,
    val url: String,
) {
    @kotlin.concurrent.Volatile
    private var closed = false

    fun close() {
        closed = true
        listener.close()
    }

    companion object {
        fun start(file: GrowingLocalFile, fileName: String): GrowingFileServer? {
            val safeName = fileName.map { if (it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') it else '_' }
                .joinToString("").ifEmpty { "video" }
            val token = Random.nextBytes(12).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            val path = "/$LOOPBACK_PATH_PREFIX/$token/$safeName"
            var server: GrowingFileServer? = null
            val responder = GrowingFileResponder(
                file = file,
                path = path,
                pause = {
                    growingServerSleep(GrowingFileResponder.POLL_MS)
                    server?.closed != true
                },
            )
            val listener = startLoopbackListener { connection ->
                try {
                    responder.respond(connection)
                } catch (_: Throwable) {
                    // The player closed its end or the file went away; the connection ends either way.
                } finally {
                    connection.close()
                }
            } ?: return null
            return GrowingFileServer(listener, "http://127.0.0.1:${listener.port}$path").also { server = it }
        }
    }
}

/** URL path segment the iOS player bridge keys on to raise libmpv's network timeout. */
internal const val LOOPBACK_PATH_PREFIX = "nuvio-growing"

/** Servers for the growing files libmpv plays, by the URL the player was given; closed with the player. */
internal object GrowingFileServers {
    private val lock = SynchronizedObject()
    private val servers = HashMap<String, GrowingFileServer>()

    /** The loopback URL libmpv should open for [url], starting its server on first use. */
    fun mpvUrl(url: String, file: GrowingLocalFile): String? = synchronized(lock) {
        servers[url]?.let { return it.url }
        val name = file.finalPath.substringAfterLast('/')
        GrowingFileServer.start(file, name)?.also { servers[url] = it }?.url
    }

    fun close(url: String) {
        val server = synchronized(lock) { servers.remove(url) }
        server?.close()
    }
}
