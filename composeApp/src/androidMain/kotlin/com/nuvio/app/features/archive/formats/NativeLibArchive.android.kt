package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry as NativeHeader
import java.nio.ByteBuffer
import me.zhanghai.android.libarchive.ArchiveException as NativeException

internal actual fun sleepMillis(millis: Long) = Thread.sleep(millis)

/**
 * libarchive through zhanghai/libarchive-android 1.1.7 (Apache-2.0, libarchive 3.8.12). The Java class
 * [Archive] loads `libarchive-jni.so` in its static initialiser, so nothing loads until the first [open].
 */
internal actual object NativeLibArchive {
    @Volatile
    private var available: Boolean? = null

    actual fun isAvailable(): Boolean = available ?: try {
        Archive.versionNumber()
        true
    } catch (_: LinkageError) {
        false
    }.also { available = it }

    actual fun open(volumes: ArchiveVolumes, passwords: PasswordTracker, cancel: ArchiveCancel, consume: Boolean): NativeArchive {
        if (!isAvailable()) throw NativeArchiveUnavailable("libarchive could not be loaded")
        return AndroidNativeArchive(volumes, passwords, cancel, consume)
    }
}

/** One volume as libarchive's client data: where the reader stands inside it. */
private class VolumeCursor(val index: Int) {
    var source: ArchiveByteSource? = null
    var position = 0L
}

private class AndroidNativeArchive(
    private val volumes: ArchiveVolumes,
    private val passwords: PasswordTracker,
    private val cancel: ArchiveCancel,
    private val consume: Boolean,
) : NativeArchive {
    private var handle = 0L
    private var entry = 0L
    private val cursors = Array(volumes.count) { VolumeCursor(it) }
    private val direct: ByteBuffer = ByteBuffer.allocateDirect(READ_BLOCK)
    private val staging = ByteArray(READ_BLOCK)
    private val dataBuffer: ByteBuffer = ByteBuffer.allocateDirect(READ_BLOCK)
    private var lastRead: VolumeCursor? = null
    private var reachedEnd = false

    override var formatName: String = ""
        private set

    init {
        try {
            handle = Archive.readNew()
            Archive.setCharset(handle, "UTF-8".toByteArray())
            Archive.readSupportFilterAll(handle)
            Archive.readSupportFormatAll(handle)
            Archive.readSetReadCallback<VolumeCursor>(handle, ::onRead)
            Archive.readSetSkipCallback<VolumeCursor>(handle, ::onSkip)
            Archive.readSetSwitchCallback<VolumeCursor>(handle, ::onSwitch)
            // A forward seek must also work backwards, so only a single, complete file offers seeking (7z needs it).
            if (cursors.size == 1) Archive.readSetSeekCallback<VolumeCursor>(handle, ::onSeek)
            cursors.forEach { Archive.readAppendCallbackData(handle, it) }
            Archive.readSetPassphraseCallback<VolumeCursor?>(handle, null) { _, _ -> passwords.next()?.toByteArray() }
            Archive.readOpen1(handle)
        } catch (e: NativeException) {
            freeQuietly()
            throw translate(e)
        } catch (e: Throwable) {
            freeQuietly()
            throw e
        }
    }

    override fun nextEntry(): NativeEntry? {
        try {
            entry = Archive.readNextHeader(handle)
            if (formatName.isEmpty()) {
                formatName = Archive.formatName(handle)?.toString(Charsets.UTF_8).orEmpty()
            }
            if (entry == 0L) {
                reachedEnd = true
                // The last part is never "switched away from": it is finished when the archive ends cleanly.
                if (consume) lastRead?.let { finish(it) }
                return null
            }
            val type = NativeHeader.filetype(entry)
            val sizeKnown = NativeHeader.sizeIsSet(entry)
            return NativeEntry(
                path = NativeHeader.pathnameUtf8(entry) ?: NativeHeader.pathname(entry)?.toString(Charsets.UTF_8).orEmpty(),
                isDirectory = type == AE_IFDIR,
                isRegularFile = type == AE_IFREG,
                size = if (sizeKnown) NativeHeader.size(entry) else -1L,
                modifiedEpochMs = if (NativeHeader.mtimeIsSet(entry)) NativeHeader.mtime(entry) * 1000L else 0L,
                isEncrypted = NativeHeader.isEncrypted(entry),
            )
        } catch (e: NativeException) {
            throw translate(e)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
        try {
            dataBuffer.clear()
            dataBuffer.limit(minOf(count, dataBuffer.capacity()))
            Archive.readData(handle, dataBuffer)
            val n = dataBuffer.position()
            dataBuffer.flip()
            dataBuffer.get(buffer, offset, n)
            return n
        } catch (e: NativeException) {
            throw translate(e)
        }
    }

    override fun close() {
        if (handle == 0L) return
        val h = handle
        handle = 0L
        try {
            Archive.readClose(h)
        } catch (_: NativeException) {
        } finally {
            try {
                Archive.readFree(h)
            } catch (_: NativeException) {
            }
            cursors.forEach { closeSource(it) }
        }
    }

    private fun freeQuietly() {
        if (handle != 0L) {
            try {
                Archive.readFree(handle)
            } catch (_: Throwable) {
            }
            handle = 0L
        }
    }

    // ---- callbacks (called by libarchive on the reading thread) ----

    private fun ensureOpen(cursor: VolumeCursor): ArchiveByteSource =
        cursor.source ?: wrap { volumes.open(cursor.index) }.also { cursor.source = it }

    private fun onRead(archive: Long, cursor: VolumeCursor): ByteBuffer? {
        lastRead = cursor
        if (cancel.isCancelled()) throw NativeException(Archive.ERRNO_FATAL, "Cancelled")
        val source = ensureOpen(cursor)
        val n = wrap { source.readAt(cursor.position, staging, 0, staging.size) }
        if (n <= 0) return null
        cursor.position += n
        direct.clear()
        direct.put(staging, 0, n)
        direct.flip()
        return direct
    }

    private fun onSkip(archive: Long, cursor: VolumeCursor, request: Long): Long {
        lastRead = cursor
        val length = ensureOpen(cursor).length
        val skipped = minOf(request, length - cursor.position).coerceAtLeast(0L)
        cursor.position += skipped
        return skipped
    }

    private fun onSeek(archive: Long, cursor: VolumeCursor, offset: Long, whence: Int): Long {
        val length = ensureOpen(cursor).length
        val target = when (whence) {
            SEEK_SET -> offset
            SEEK_CUR -> cursor.position + offset
            SEEK_END -> length + offset
            else -> throw NativeException(Archive.ERRNO_FATAL, "Bad seek mode $whence")
        }
        if (target < 0) throw NativeException(Archive.ERRNO_FATAL, "Seek before the start")
        cursor.position = target
        return target
    }

    /** The reader ran out of part [from] and moves to [to]. Everything of [from] is in libarchive's buffers now. */
    private fun onSwitch(archive: Long, from: VolumeCursor, to: VolumeCursor) {
        closeSource(from)
        if (consume) finish(from)
        // Download the next part now, so the failure surfaces here and not as a short read later.
        ensureOpen(to)
    }

    private fun finish(cursor: VolumeCursor) {
        closeSource(cursor)
        wrap { volumes.finished(cursor.index) }
    }

    private fun closeSource(cursor: VolumeCursor) {
        val source = cursor.source ?: return
        cursor.source = null
        try {
            source.close()
        } catch (_: Exception) {
        }
    }

    private inline fun <T> wrap(block: () -> T): T = try {
        block()
    } catch (e: com.nuvio.app.features.archive.ArchiveException) {
        throw NativeException(Archive.ERRNO_FATAL, e.message ?: "Archive read failed", e)
    } catch (e: java.io.IOException) {
        throw NativeException(Archive.ERRNO_FATAL, e.message ?: "I/O error", e)
    }

    private fun translate(e: NativeException): com.nuvio.app.features.archive.ArchiveException {
        // A failure thrown by our own callbacks is carried as the cause: hand the original back.
        (e.cause as? com.nuvio.app.features.archive.ArchiveException)?.let { return it }
        return com.nuvio.app.features.archive.ArchiveException(e.message ?: "libarchive error ${e.code}", e)
    }

    private companion object {
        const val READ_BLOCK = 256 * 1024
        const val AE_IFREG = 0x8000
        const val AE_IFDIR = 0x4000
        const val SEEK_SET = 0
        const val SEEK_CUR = 1
        const val SEEK_END = 2
    }
}
