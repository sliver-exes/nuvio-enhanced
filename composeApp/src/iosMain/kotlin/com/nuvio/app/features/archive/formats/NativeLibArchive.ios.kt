@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveException
import com.nuvio.app.features.archive.libarchive.ARCHIVE_EOF
import com.nuvio.app.features.archive.libarchive.ARCHIVE_OK
import com.nuvio.app.features.archive.libarchive.archive
import com.nuvio.app.features.archive.libarchive.archive_entry
import com.nuvio.app.features.archive.libarchive.archive_entry_filetype
import com.nuvio.app.features.archive.libarchive.archive_entry_is_encrypted
import com.nuvio.app.features.archive.libarchive.archive_entry_mtime
import com.nuvio.app.features.archive.libarchive.archive_entry_mtime_is_set
import com.nuvio.app.features.archive.libarchive.archive_entry_pathname_utf8
import com.nuvio.app.features.archive.libarchive.archive_entry_size
import com.nuvio.app.features.archive.libarchive.archive_entry_size_is_set
import com.nuvio.app.features.archive.libarchive.archive_error_string
import com.nuvio.app.features.archive.libarchive.archive_format_name
import com.nuvio.app.features.archive.libarchive.archive_read_append_callback_data
import com.nuvio.app.features.archive.libarchive.archive_read_close
import com.nuvio.app.features.archive.libarchive.archive_read_data
import com.nuvio.app.features.archive.libarchive.archive_read_free
import com.nuvio.app.features.archive.libarchive.archive_read_new
import com.nuvio.app.features.archive.libarchive.archive_read_next_header
import com.nuvio.app.features.archive.libarchive.archive_read_open1
import com.nuvio.app.features.archive.libarchive.archive_read_set_options
import com.nuvio.app.features.archive.libarchive.archive_read_set_passphrase_callback
import com.nuvio.app.features.archive.libarchive.archive_read_set_read_callback
import com.nuvio.app.features.archive.libarchive.archive_read_set_seek_callback
import com.nuvio.app.features.archive.libarchive.archive_read_set_skip_callback
import com.nuvio.app.features.archive.libarchive.archive_read_set_switch_callback
import com.nuvio.app.features.archive.libarchive.archive_read_support_filter_all
import com.nuvio.app.features.archive.libarchive.archive_read_support_format_all
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.COpaquePointerVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.free
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import platform.posix.free as cFree
import platform.posix.memcpy
import platform.posix.strdup
import platform.posix.usleep

internal actual fun sleepMillis(millis: Long) {
    usleep((millis * 1000L).convert())
}

/**
 * libarchive 3.8.12 as a static library built by scripts/build-ios-libarchive.sh (with xz 5.8.5 and zstd 1.5.7),
 * linked into the framework by the "libarchive" cinterop. Linking adds the code to the binary but nothing runs
 * until the first [open].
 */
internal actual object NativeLibArchive {
    actual fun isAvailable(): Boolean = true

    actual fun open(volumes: ArchiveVolumes, passwords: PasswordTracker, cancel: ArchiveCancel, consume: Boolean): NativeArchive =
        IosNativeArchive(volumes, passwords, cancel, consume)
}

private class IosVolumeCursor(val index: Int) {
    var source: ArchiveByteSource? = null
    var position = 0L
}

/** What the C callbacks reach through a [StableRef]. Callbacks must not throw, so a failure is parked in [error]. */
private class IosReaderState(
    val volumes: ArchiveVolumes,
    val passwords: PasswordTracker,
    val cancel: ArchiveCancel,
    val consume: Boolean,
) {
    val cursors = Array(volumes.count) { IosVolumeCursor(it) }
    val staging = ByteArray(READ_BLOCK)
    val block: CPointer<ByteVar> = nativeHeap.allocArray<ByteVar>(READ_BLOCK)
    var passphrase: CPointer<ByteVar>? = null
    var lastRead: IosVolumeCursor? = null
    var error: Throwable? = null

    fun ensureOpen(cursor: IosVolumeCursor): ArchiveByteSource =
        cursor.source ?: volumes.open(cursor.index).also { cursor.source = it }

    fun closeSource(cursor: IosVolumeCursor) {
        val source = cursor.source ?: return
        cursor.source = null
        runCatching { source.close() }
    }

    fun finish(cursor: IosVolumeCursor) {
        closeSource(cursor)
        volumes.finished(cursor.index)
    }

    fun release() {
        passphrase?.let { cFree(it) }
        passphrase = null
        nativeHeap.free(block)
    }

    companion object {
        const val READ_BLOCK = 256 * 1024
    }
}

private val readCallback = staticCFunction { _: CPointer<archive>?, data: COpaquePointer?, out: CPointer<COpaquePointerVar>? ->
    val reader = data!!.asStableRef<IosCallbackData>().get()
    reader.read(out!!)
}

private val skipCallback = staticCFunction { _: CPointer<archive>?, data: COpaquePointer?, request: Long ->
    data!!.asStableRef<IosCallbackData>().get().skip(request)
}

private val seekCallback = staticCFunction { _: CPointer<archive>?, data: COpaquePointer?, offset: Long, whence: Int ->
    data!!.asStableRef<IosCallbackData>().get().seek(offset, whence)
}

private val switchCallback = staticCFunction { _: CPointer<archive>?, from: COpaquePointer?, to: COpaquePointer? ->
    val a = from!!.asStableRef<IosCallbackData>().get()
    val b = to!!.asStableRef<IosCallbackData>().get()
    a.switchTo(b)
}

private val passphraseCallback = staticCFunction { _: CPointer<archive>?, data: COpaquePointer? ->
    data!!.asStableRef<IosReaderState>().get().let { state ->
        runCatching {
            val answer = state.passwords.next()
            state.passphrase?.let { cFree(it) }
            state.passphrase = answer?.let { strdup(it) }
            state.passphrase
        }.getOrElse {
            state.error = it
            null
        }
    }
}

/** Client data of one volume: its cursor and the shared state. */
private class IosCallbackData(val state: IosReaderState, val cursor: IosVolumeCursor) {
    fun read(out: CPointer<COpaquePointerVar>): Long {
        try {
            state.lastRead = cursor
            if (state.cancel.isCancelled()) throw ArchiveException("Cancelled")
            val source = state.ensureOpen(cursor)
            val n = source.readAt(cursor.position, state.staging, 0, state.staging.size)
            if (n <= 0) {
                out.putPointer(null)
                return 0
            }
            state.staging.usePinned { memcpy(state.block, it.addressOf(0), n.convert()) }
            cursor.position += n
            out.putPointer(state.block)
            return n.toLong()
        } catch (e: Throwable) {
            state.error = e
            out.putPointer(null)
            return -1
        }
    }

    fun skip(request: Long): Long = try {
        state.lastRead = cursor
        val length = state.ensureOpen(cursor).length
        val skipped = minOf(request, length - cursor.position).coerceAtLeast(0L)
        cursor.position += skipped
        skipped
    } catch (e: Throwable) {
        state.error = e
        0L
    }

    fun seek(offset: Long, whence: Int): Long = try {
        val length = state.ensureOpen(cursor).length
        val target = when (whence) {
            0 -> offset
            1 -> cursor.position + offset
            2 -> length + offset
            else -> throw ArchiveException("Bad seek mode $whence")
        }
        if (target < 0) throw ArchiveException("Seek before the start")
        cursor.position = target
        target
    } catch (e: Throwable) {
        state.error = e
        -1L
    }

    fun switchTo(next: IosCallbackData): Int = try {
        state.closeSource(cursor)
        if (state.consume) state.finish(cursor)
        state.ensureOpen(next.cursor)
        ARCHIVE_OK
    } catch (e: Throwable) {
        state.error = e
        -30 // ARCHIVE_FATAL
    }
}

private fun CPointer<COpaquePointerVar>.putPointer(value: COpaquePointer?) {
    this[0] = value
}

private class IosNativeArchive(
    volumes: ArchiveVolumes,
    passwords: PasswordTracker,
    cancel: ArchiveCancel,
    private val consume: Boolean,
) : NativeArchive {
    private val state = IosReaderState(volumes, passwords, cancel, consume)
    private val stateRef = StableRef.create(state)
    private val dataRefs = state.cursors.map { StableRef.create(IosCallbackData(state, it)) }
    private var handle: CPointer<archive>? = null
    private var entry: CPointer<archive_entry>? = null

    override var formatName: String = ""
        private set

    init {
        val h = archive_read_new() ?: throw ArchiveException("libarchive could not allocate a reader")
        handle = h
        try {
            archive_read_support_filter_all(h)
            archive_read_support_format_all(h)
            archive_read_set_options(h, "hdrcharset=UTF-8")
            archive_read_set_read_callback(h, readCallback)
            archive_read_set_skip_callback(h, skipCallback)
            archive_read_set_switch_callback(h, switchCallback)
            if (state.cursors.size == 1) archive_read_set_seek_callback(h, seekCallback)
            dataRefs.forEach { archive_read_append_callback_data(h, it.asCPointer()) }
            archive_read_set_passphrase_callback(h, stateRef.asCPointer(), passphraseCallback)
            check(h, archive_read_open1(h))
        } catch (e: Throwable) {
            dispose()
            throw e
        }
    }

    override fun nextEntry(): NativeEntry? {
        val h = handle ?: throw ArchiveException("The archive is closed")
        memScoped {
            val out = alloc<CPointerVar<archive_entry>>()
            val code = archive_read_next_header(h, out.ptr)
            if (code == ARCHIVE_EOF) {
                entry = null
                if (consume) state.lastRead?.let { runCatching { state.finish(it) }.onFailure { e -> state.error = e } }
                state.error?.let { throw wrapped(it) }
                return null
            }
            check(h, code)
            entry = out.value
        }
        val e = entry ?: return null
        if (formatName.isEmpty()) formatName = archive_format_name(h)?.toKString().orEmpty()
        val type = archive_entry_filetype(e).toInt() and 0xF000
        return NativeEntry(
            path = archive_entry_pathname_utf8(e)?.toKString().orEmpty(),
            isDirectory = type == 0x4000,
            isRegularFile = type == 0x8000,
            size = if (archive_entry_size_is_set(e) != 0) archive_entry_size(e) else -1L,
            modifiedEpochMs = if (archive_entry_mtime_is_set(e) != 0) archive_entry_mtime(e) * 1000L else 0L,
            isEncrypted = archive_entry_is_encrypted(e) != 0,
        )
    }

    override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
        val h = handle ?: throw ArchiveException("The archive is closed")
        if (count == 0) return 0
        val n = buffer.usePinned { archive_read_data(h, it.addressOf(offset), count.convert()) }
        if (n < 0) {
            state.error?.let { throw wrapped(it) }
            throw ArchiveException(archive_error_string(h)?.toKString() ?: "libarchive read error $n")
        }
        return n.toInt()
    }

    override fun close() = dispose()

    private fun dispose() {
        val h = handle ?: return
        handle = null
        archive_read_close(h)
        archive_read_free(h)
        state.cursors.forEach { state.closeSource(it) }
        dataRefs.forEach { it.dispose() }
        stateRef.dispose()
        state.release()
    }

    private fun check(h: CPointer<archive>, code: Int) {
        if (code >= -20) return // ARCHIVE_OK, ARCHIVE_RETRY and ARCHIVE_WARN are not failures here
        state.error?.let { throw wrapped(it) }
        throw ArchiveException(archive_error_string(h)?.toKString() ?: "libarchive error $code")
    }

    private fun wrapped(cause: Throwable): ArchiveException =
        cause as? ArchiveException ?: ArchiveException(cause.message ?: "Archive read failed", cause)
}
