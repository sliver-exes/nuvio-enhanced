package com.nuvio.app.features.archive

import java.io.IOException
import java.io.InputStream
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Reads a remote file by HTTP Range, one small request per cold read and one open body per sequential run.
 * A source serves one thread at a time; give each connection its own.
 */
internal class HttpRangeSource private constructor(
    private val client: OkHttpClient,
    private val url: String,
    private val headers: Map<String, String>,
    override val length: Long,
) : ArchiveByteSource {
    private var body: InputStream? = null
    private var call: Call? = null
    private var position = -1L
    private var sequentialReads = 0

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= length) return -1
        if (body == null || position != offset) {
            sequentialReads = if (position == offset) sequentialReads + 1 else 0
            openAt(offset, count)
        }
        val read = body!!.read(buffer, bufferOffset, minOf(count.toLong(), length - offset).toInt())
        if (read < 0) {
            // This request ended; the next read opens another from where it stopped.
            closeBody()
            return readAt(offset, buffer, bufferOffset, count)
        }
        position = offset + read
        return read
    }

    private fun openAt(offset: Long, count: Int) {
        closeBody()
        val chunk = if (sequentialReads >= 2) SEQUENTIAL_CHUNK else COLD_CHUNK
        val end = minOf(length - 1, offset + maxOf(count.toLong(), chunk) - 1)
        val request = Request.Builder().url(url).apply {
            headers.forEach { (key, value) ->
                if (!key.equals("Range", true) && !key.equals("If-Range", true) && !key.equals("Accept-Encoding", true)) {
                    header(key, value)
                }
            }
            header("Accept-Encoding", "identity")
            header("Range", "bytes=$offset-$end")
        }.build()
        val newCall = client.newCall(request)
        call = newCall
        val response = newCall.execute()
        val started = parseContentRangeStart(response.header("Content-Range"))
        if (response.code != 206 || started != offset) {
            response.close()
            throw IOException("Server did not return the requested range (HTTP ${response.code})")
        }
        body = response.body?.byteStream() ?: run {
            response.close()
            throw IOException("Empty range response")
        }
        position = offset
    }

    private fun closeBody() {
        runCatching { body?.close() }
        runCatching { call?.cancel() }
        body = null
        call = null
    }

    override fun close() = closeBody()

    companion object {
        private const val COLD_CHUNK = 1L shl 20
        private const val SEQUENTIAL_CHUNK = 8L shl 20

        /** Opens [url], learning its size from a one-byte range request; null when ranges are not honoured. */
        fun open(client: OkHttpClient, url: String, headers: Map<String, String>): HttpRangeSource? = try {
            val request = Request.Builder().url(url).apply {
                headers.forEach { (key, value) ->
                    if (!key.equals("Range", true) && !key.equals("If-Range", true) && !key.equals("Accept-Encoding", true)) {
                        header(key, value)
                    }
                }
                header("Accept-Encoding", "identity")
                header("Range", "bytes=0-0")
            }.build()
            client.newCall(request).execute().use { response ->
                val total = parseContentRangeTotal(response.header("Content-Range"))
                if (response.code == 206 && total != null && total > 0L) {
                    HttpRangeSource(client, url, headers, total)
                } else {
                    null
                }
            }
        } catch (_: IOException) {
            null
        }

        private val RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)")

        internal fun parseContentRangeStart(value: String?): Long? =
            value?.let { RANGE.matchEntire(it.trim())?.groupValues?.get(1)?.toLongOrNull() }

        internal fun parseContentRangeTotal(value: String?): Long? =
            value?.let { RANGE.matchEntire(it.trim())?.groupValues?.get(3)?.toLongOrNull() }
    }
}
