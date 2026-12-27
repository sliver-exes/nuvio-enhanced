package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.archive.zip.archiveOffsetOf
import com.nuvio.app.features.archive.zip.contiguousRawBytes
import com.nuvio.app.features.archive.zip.isRandomAccess
import com.nuvio.app.features.archive.zip.size
import com.nuvio.app.features.downloads.GrowingConnection
import com.nuvio.app.features.downloads.HttpRange
import com.nuvio.app.features.downloads.LOOPBACK_PATH_PREFIX
import com.nuvio.app.features.downloads.LoopbackListener
import com.nuvio.app.features.downloads.parseHttpRange
import com.nuvio.app.features.downloads.parseHttpRequestHead
import com.nuvio.app.features.downloads.startLoopbackListener
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.random.Random

/** One read of the archive that serves a span of the video: [archiveOffset] for [length] bytes. */
internal data class ArchiveSpan(val archiveOffset: Long, val length: Int)

/**
 * Range math of "Play without extracting": the next read that serves video byte [raw] when the response
 * ends at [endInclusive], at most [maxBytes] long and never across a stored-block header.
 */
internal fun nextArchiveSpan(mapping: ZipEntryMapping, raw: Long, endInclusive: Long, maxBytes: Int): ArchiveSpan {
    val wanted = minOf(maxBytes.toLong(), endInclusive - raw + 1, mapping.contiguousRawBytes(raw))
    return ArchiveSpan(mapping.archiveOffsetOf(raw), wanted.toInt())
}

/** Content type for the saved video's extension, so the player picks the right demuxer. */
internal fun videoMimeType(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
    "mkv" -> "video/x-matroska"
    "webm" -> "video/webm"
    "mp4", "m4v" -> "video/mp4"
    "mov" -> "video/quicktime"
    "avi" -> "video/x-msvideo"
    "ts", "m2ts", "mts" -> "video/mp2t"
    "flv" -> "video/x-flv"
    "mpg", "mpeg" -> "video/mpeg"
    "ogv" -> "video/ogg"
    "wmv" -> "video/x-ms-wmv"
    else -> "application/octet-stream"
}

/**
 * Answers HTTP requests for the video inside a zip. Every connection gets its own source from
 * [openSource] (a file handle, or an HTTP connection to the remote archive), so the player's parallel
 * and seeking reads do not disturb each other.
 */
internal class ArchiveRangeResponder(
    private val mapping: ZipEntryMapping,
    private val path: String,
    private val fileName: String,
    private val openSource: () -> ArchiveByteSource?,
    private val isClosed: () -> Boolean = { false },
) {
    init {
        require(mapping.isRandomAccess) { "Only stored entries can be served without extracting" }
    }

    fun respond(connection: GrowingConnection) {
        val head = connection.readHead()?.let(::parseHttpRequestHead) ?: return
        val total = mapping.size
        if (head.path != path || total <= 0L) return sendStatus(connection, "404 Not Found")
        if (head.method != "GET" && head.method != "HEAD") return sendStatus(connection, "405 Method Not Allowed")
        val range = parseHttpRange(head.header("range"), total)
        val (start, end) = when (range) {
            HttpRange.Whole -> 0L to total - 1
            is HttpRange.Part -> range.start to range.endInclusive
            HttpRange.Unsatisfiable ->
                return sendStatus(connection, "416 Range Not Satisfiable", "Content-Range: bytes */$total\r\n")
        }
        val partial = range is HttpRange.Part
        val extra = if (partial) "Content-Range: bytes $start-$end/$total\r\n" else ""
        sendHead(connection, if (partial) "206 Partial Content" else "200 OK", end - start + 1, extra)
        if (head.method == "HEAD") return
        val source = openSource() ?: return
        try {
            val buffer = ByteArray(CHUNK_BYTES)
            var raw = start
            while (raw <= end && !isClosed()) {
                val span = nextArchiveSpan(mapping, raw, end, buffer.size)
                var filled = 0
                while (filled < span.length) {
                    val read = source.readAt(span.archiveOffset + filled, buffer, filled, span.length - filled)
                    if (read <= 0) return
                    filled += read
                }
                connection.write(buffer, 0, span.length)
                raw += span.length
            }
        } finally {
            source.close()
        }
    }

    private fun sendStatus(connection: GrowingConnection, status: String, extra: String = "") =
        sendHead(connection, status, 0L, extra)

    private fun sendHead(connection: GrowingConnection, status: String, length: Long, extra: String) {
        val text = "HTTP/1.1 $status\r\nContent-Type: ${videoMimeType(fileName)}\r\nAccept-Ranges: bytes\r\n" +
            "Content-Length: $length\r\n$extra" + "Connection: close\r\n\r\n"
        val bytes = text.encodeToByteArray()
        connection.write(bytes, 0, bytes.size)
    }

    companion object {
        const val CHUNK_BYTES = 64 * 1024
    }
}

/** A running loopback server for one archive video. */
internal class ArchiveRangeServer private constructor(
    private val listener: LoopbackListener,
    val url: String,
) {
    @kotlin.concurrent.Volatile
    var closed = false
        private set

    fun close() {
        closed = true
        listener.close()
    }

    companion object {
        /**
         * Starts a server for the video described by [mapping]. The path uses the growing-file prefix so the
         * iOS player bridge raises libmpv's network timeout (it keys on that segment).
         */
        fun start(mapping: ZipEntryMapping, fileName: String, openSource: () -> ArchiveByteSource?): ArchiveRangeServer? {
            val safeName = fileName.map { if (it.isLetterOrDigit() || it == '.' || it == '-' || it == '_') it else '_' }
                .joinToString("").ifEmpty { "video" }
            val token = Random.nextBytes(12).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            val path = "/$LOOPBACK_PATH_PREFIX/$token/$safeName"
            var server: ArchiveRangeServer? = null
            val responder = ArchiveRangeResponder(mapping, path, safeName, openSource, isClosed = { server?.closed == true })
            val listener = startLoopbackListener { connection ->
                try {
                    responder.respond(connection)
                } catch (_: Throwable) {
                    // The player closed its end; the connection ends either way.
                } finally {
                    connection.close()
                }
            } ?: return null
            return ArchiveRangeServer(listener, "http://127.0.0.1:${listener.port}$path").also { server = it }
        }
    }
}

/** Servers running for players, by the URL the player was given; closed when the player is. */
internal object ArchiveServers {
    private val lock = SynchronizedObject()
    private val servers = HashMap<String, ArchiveRangeServer>()

    /** Starts a server and returns the URL to hand to the player; null when no loopback port could be opened. */
    fun serve(mapping: ZipEntryMapping, fileName: String, openSource: () -> ArchiveByteSource?): String? {
        val server = ArchiveRangeServer.start(mapping, fileName, openSource) ?: return null
        synchronized(lock) { servers[server.url] = server }
        return server.url
    }

    /** Stops the server that handed out [url]. Safe for any URL. */
    fun release(url: String) {
        val server = synchronized(lock) { servers.remove(url) }
        server?.close()
    }
}
