package com.nuvio.app.features.thumbs

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.nuvio.app.features.player.seekpreview.SeekPreviewAndroid
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal actual fun videoFrameCacheDir(): String? {
    val context = SeekPreviewAndroid.appContext ?: return null
    val dir = File(context.cacheDir, "video_frames")
    return if (dir.isDirectory || dir.mkdirs()) dir.path else null
}

/**
 * Runs blocking jobs on at most [threads] threads. A job whose caller is cancelled before it started never runs; one that
 * already runs keeps its thread until it returns, so the number of live native readers never exceeds [threads], however
 * fast the caller starts and cancels work (a long fling over a big folder).
 */
internal class BoundedBlockingRunner(threads: Int, name: String) {
    private val pool: ExecutorService = Executors.newFixedThreadPool(threads) { task -> Thread(task, name).apply { isDaemon = true } }

    suspend fun <T> run(giveUpMs: Long, job: () -> T): T? =
        withTimeoutOrNull(giveUpMs) {
            suspendCancellableCoroutine { cont ->
                val future = pool.submit {
                    try {
                        val result = job()
                        if (cont.isActive) cont.resume(result)
                    } catch (e: Throwable) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }
                }
                cont.invokeOnCancellation { future.cancel(false) }
            }
        }
}

private val frameRunner = BoundedBlockingRunner(threads = 2, name = "video-frame")

/**
 * MediaMetadataRetriever has no timeout and its blocking read ignores coroutine cancellation, so the read runs on a small
 * fixed pool ([BoundedBlockingRunner]) and a stalled server is abandoned after [GRAB_GIVE_UP_MS]: the caller moves on,
 * while the pool still bounds how many reads exist.
 */
internal actual suspend fun grabVideoFrameJpeg(source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long): ByteArray? =
    frameRunner.run(GRAB_GIVE_UP_MS) { grabBlocking(source, headers, maxWidthPx, atMs) }

private const val GRAB_GIVE_UP_MS = 25_000L

private fun grabBlocking(source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long): ByteArray? {
    return run {
        val retriever = MediaMetadataRetriever()
        try {
            val context = SeekPreviewAndroid.appContext
            when {
                source.startsWith("http://") || source.startsWith("https://") -> retriever.setDataSource(source, headers)
                (source.startsWith("content://") || source.startsWith("file://")) && context != null ->
                    retriever.setDataSource(context, Uri.parse(source))
                else -> retriever.setDataSource(source)
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val at = if (durationMs > 0L) minOf(durationMs / 10, atMs) else 1_000L
            val frame = retriever.getFrameAtTime(at * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val scaled = if (frame.width > maxWidthPx) {
                Bitmap.createScaledBitmap(frame, maxWidthPx, (frame.height.toLong() * maxWidthPx / frame.width).toInt().coerceAtLeast(1), true)
            } else {
                frame
            }
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            if (scaled !== frame) scaled.recycle()
            frame.recycle()
            out.toByteArray()
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}

internal actual fun videoFrameFileSystem(): okio.FileSystem = okio.FileSystem.SYSTEM

internal actual fun videoFrameTempDirectory(): okio.Path = okio.FileSystem.SYSTEM_TEMPORARY_DIRECTORY
