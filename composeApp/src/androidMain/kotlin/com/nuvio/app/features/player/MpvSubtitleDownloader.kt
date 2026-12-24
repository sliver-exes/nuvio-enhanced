package com.nuvio.app.features.player

import android.content.Context
import com.nuvio.app.core.logging.InAppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * libmpv's sub-add cannot carry per-subtitle request headers, so a subtitle that needs its own
 * headers is fetched here with them and handed to mpv as a local file (ExoPlayer applies the same
 * headers in SubtitleRequestHeaderDataSource).
 */
internal object MpvSubtitleDownloader {
    private const val TAG = "MPV/Subtitle"
    private const val DIRECTORY = "mpv-subtitles"
    private const val TIMEOUT_SECONDS = 15L
    private const val MAX_BYTES = 8L * 1024 * 1024
    private const val STALE_AFTER_MS = 24L * 60 * 60 * 1000

    private val client by lazy {
        PlayerPlaybackNetworking.playbackHttpClient.newBuilder()
            .callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    fun needsLocalCopy(url: String, headers: Map<String, String>?): Boolean =
        !headers.isNullOrEmpty() &&
            (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true))

    /** Downloads [url] with [headers] into the app cache; null when it fails, is too large or is empty. */
    suspend fun download(context: Context, url: String, headers: Map<String, String>): File? =
        withContext(Dispatchers.IO) {
            try {
                val directory = File(context.cacheDir, DIRECTORY).apply { mkdirs() }
                removeStale(directory)
                val target = File(directory, cacheName(url, headers))
                if (target.isFile && target.length() > 0L) return@withContext target

                val builder = Request.Builder().url(url)
                headers.forEach { (key, value) ->
                    if (key.isNotBlank() && value.isNotBlank()) builder.header(key.trim(), value.trim())
                }
                if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
                    builder.header("User-Agent", PlayerPlaybackNetworking.DEFAULT_USER_AGENT)
                }
                client.newCall(builder.build()).execute().use { response ->
                    val body = response.body
                    if (!response.isSuccessful || body == null) {
                        InAppLogger.warn(TAG, "subtitle download failed status=${response.code}")
                        return@withContext null
                    }
                    if (body.contentLength() > MAX_BYTES) {
                        InAppLogger.warn(TAG, "subtitle download skipped, larger than $MAX_BYTES bytes")
                        return@withContext null
                    }
                    val partial = File(directory, "${target.name}.part")
                    var total = 0L
                    var tooLarge = false
                    body.byteStream().use { input ->
                        partial.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > MAX_BYTES) {
                                    tooLarge = true
                                    break
                                }
                                output.write(buffer, 0, read)
                            }
                        }
                    }
                    if (tooLarge || total == 0L || !partial.renameTo(target)) {
                        partial.delete()
                        if (tooLarge) InAppLogger.warn(TAG, "subtitle download aborted, larger than $MAX_BYTES bytes")
                        return@withContext null
                    }
                    target
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                InAppLogger.warn(TAG, "subtitle download failed error=${InAppLogger.throwableSummary(error)}")
                null
            }
        }

    private fun cacheName(url: String, headers: Map<String, String>): String {
        val key = buildString {
            append(url)
            headers.toSortedMap(String.CASE_INSENSITIVE_ORDER).forEach { (name, value) -> append('\n').append(name).append(':').append(value) }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(32)
        val extension = url.substringBefore('#').substringBefore('?').substringAfterLast('/', "")
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it.length in 2..5 && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }
            ?: "sub"
        return "$digest.$extension"
    }

    private fun removeStale(directory: File) {
        val cutoff = System.currentTimeMillis() - STALE_AFTER_MS
        directory.listFiles()?.forEach { file -> if (file.lastModified() < cutoff) file.delete() }
    }
}
