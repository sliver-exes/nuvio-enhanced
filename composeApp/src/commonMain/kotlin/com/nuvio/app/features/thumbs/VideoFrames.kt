package com.nuvio.app.features.thumbs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path.Companion.toPath

/** Where the frame images are kept (a cache folder the system may clear); null when the platform has none. */
internal expect fun videoFrameCacheDir(): String?

/** The platform file system (okio exposes SYSTEM only on the JVM and native source sets, not in commonMain). */
internal expect fun videoFrameFileSystem(): FileSystem

/** The platform temporary directory, for tests. */
internal expect fun videoFrameTempDirectory(): okio.Path

/**
 * One JPEG of the video at [source] (a file path, a file or content address, or an http address read with [headers]),
 * at most [maxWidthPx] wide, taken [atMs] into it at most (a shorter video: a tenth of its length). Blocking; the
 * caller runs it off the main thread. Null when no frame could be read.
 */
internal expect suspend fun grabVideoFrameJpeg(source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long): ByteArray?

/**
 * A still taken from the video itself, for a card or a row that has no artwork (yet). Light by design: one frame per
 * video, 320 px wide, kept on disk so it is taken once; at most [concurrency] extractions run at a time, off the main
 * thread; a caller that leaves the screen stops waiting for its turn; a video that gave no frame is not asked again
 * in this session. Real artwork always wins: callers draw the frame underneath it.
 */
internal class VideoFrameStore(
    private val dir: () -> String?,
    private val grab: suspend (source: String, headers: Map<String, String>, maxWidthPx: Int, atMs: Long) -> ByteArray?,
    concurrency: Int = CONCURRENCY,
    private val keepFiles: Int = KEEP_FILES,
) {
    private val gate = Semaphore(concurrency)
    private val failed = HashSet<String>()
    private val failedLock = SynchronizedObject()
    private fun markFailed(key: String) = synchronized(failedLock) { failed += key }
    private fun hasFailed(key: String) = synchronized(failedLock) { key in failed }
    private var pruned = false

    private fun fileFor(key: String): String? = dir()?.let { "$it/${key.encodeUtf8().sha1().hex()}.jpg" }

    /** The address of the frame for [key] when it is already on disk; never reads a video. */
    fun cached(key: String): String? {
        val file = fileFor(key) ?: return null
        return if (videoFrameFileSystem().exists(file.toPath())) "file://$file" else null
    }

    /** Where a frame is read from; [headers] go with an http address. */
    class Source(val address: String, val headers: Map<String, String> = emptyMap())

    /**
     * The address (`file://...`) of the frame for [key], taken from [source] when it is not on disk yet.
     * [remote]: [source] is a network address, so the frame is taken from near the start (less to read).
     */
    suspend fun frameFor(key: String, source: String, headers: Map<String, String> = emptyMap(), remote: Boolean = false): String? =
        frameFrom(key, remote) { Source(source, headers) }

    /**
     * Like [frameFor], but the source is found by [open] only once this row has its turn (a permit) and [admit] says
     * yes: a long scroll of cancelled cards spends neither the lookups nor a per-launch budget. [admit] false leaves
     * the key untouched (asked again later); [open] null counts as a failed video.
     */
    suspend fun frameFrom(key: String, remote: Boolean, admit: () -> Boolean = { true }, open: suspend () -> Source?): String? {
        // The disk check runs off the main thread: a card entering the screen must not wait for the file system.
        val file = fileFor(key) ?: return null
        val path = file.toPath()
        if (withContext(Dispatchers.Default) { videoFrameFileSystem().exists(path) }) return "file://$file"
        if (hasFailed(key)) return null
        return try {
            gate.withPermit {
                withContext(Dispatchers.Default) {
                    if (videoFrameFileSystem().exists(path)) return@withContext "file://$file"
                    if (!admit()) return@withContext null
                    val source = open()
                    val bytes = source?.let {
                        // A server that stalls holds one of the few permits: give up after a while.
                        withTimeoutOrNull(GRAB_TIMEOUT_MS) { grab(it.address, it.headers, MAX_WIDTH_PX, if (remote) REMOTE_AT_MS else LOCAL_AT_MS) }
                    }
                    if (bytes == null || bytes.isEmpty()) {
                        markFailed(key)
                        return@withContext null
                    }
                    val tmp = "$file.tmp".toPath()
                    videoFrameFileSystem().write(tmp) { write(bytes) }
                    videoFrameFileSystem().atomicMove(tmp, path)
                    prune()
                    "file://$file"
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            markFailed(key)
            null
        }
    }

    /** Once per launch: the oldest frames go when more than [keepFiles] are kept (about 10 MB at 320 px for the default). */
    private fun prune() {
        if (pruned) return
        pruned = true
        try {
            val fs = videoFrameFileSystem()
            val files = fs.list((dir() ?: return).toPath()).filter { it.name.endsWith(".jpg") }
            if (files.size <= keepFiles) return
            files.sortedBy { fs.metadataOrNull(it)?.lastModifiedAtMillis ?: 0L }
                .take(files.size - keepFiles)
                .forEach { fs.delete(it) }
        } catch (e: Exception) {
            // A cache that cannot be trimmed is only bigger.
        }
    }

    companion object {
        const val CONCURRENCY = 2
        const val MAX_WIDTH_PX = 320
        const val KEEP_FILES = 600
        const val LOCAL_AT_MS = 60_000L
        const val REMOTE_AT_MS = 20_000L
        const val GRAB_TIMEOUT_MS = 30_000L
    }
}

/** The app's frame store: the platform's cache folder and extractor. */
internal object VideoFrames {
    private val store = VideoFrameStore(::videoFrameCacheDir, ::grabVideoFrameJpeg)

    fun cached(key: String): String? = store.cached(key)

    /** [cached], read off the main thread. */
    suspend fun cachedOffMain(key: String): String? = withContext(Dispatchers.Default) { store.cached(key) }

    suspend fun frameFrom(key: String, remote: Boolean, admit: () -> Boolean = { true }, open: suspend () -> VideoFrameStore.Source?): String? =
        store.frameFrom(key, remote, admit, open)

    suspend fun frameFor(key: String, source: String, headers: Map<String, String> = emptyMap(), remote: Boolean = false): String? =
        store.frameFor(key, source, headers, remote)
}

/**
 * The frame of the video at [source] once it is on disk, else null: the composable asks for it only while [enabled]
 * (the card has no artwork), and a card that leaves the screen stops asking. Stays while the artwork loads.
 */
@Composable
internal fun rememberVideoFrame(key: String?, source: String?, headers: Map<String, String>, enabled: Boolean, remote: Boolean = false): String? {
    var frame by remember(key) { mutableStateOf<String?>(null) }
    LaunchedEffect(key, source, enabled) {
        if (!enabled || key == null || source == null || frame != null) return@LaunchedEffect
        frame = VideoFrames.frameFor(key, source, headers, remote)
    }
    return frame
}
