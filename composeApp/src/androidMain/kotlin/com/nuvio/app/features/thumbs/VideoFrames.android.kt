package com.nuvio.app.features.thumbs

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.nuvio.app.features.player.seekpreview.SeekPreviewAndroid
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal actual fun videoFrameCacheDir(): String? {
    val context = SeekPreviewAndroid.appContext ?: return null
    val dir = File(context.cacheDir, "video_frames")
    return if (dir.isDirectory || dir.mkdirs()) dir.path else null
}

/**
 * MediaMetadataRetriever has no timeout and its blocking read ignores coroutine cancellation, so the read runs on its
 * own thread and a stalled server is abandoned after [GRAB_GIVE_UP_MS]: the caller (and its permit) moves on.
 */
internal actual suspend fun grabVideoFrameJpeg(source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long): ByteArray? =
    withTimeoutOrNull(GRAB_GIVE_UP_MS) {
        suspendCancellableCoroutine { cont ->
            thread(isDaemon = true, name = "video-frame") {
                val bytes = grabBlocking(source, headers, maxWidthPx, atMs)
                if (cont.isActive) cont.resume(bytes)
            }
        }
    }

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
