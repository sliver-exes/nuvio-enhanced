package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchivePasswordProvider

/** What a native reader reports for one header. Sizes are -1 when the format does not say. */
internal class NativeEntry(
    val path: String,
    val isDirectory: Boolean,
    /** False for links, devices and other things that have no file body. */
    val isRegularFile: Boolean,
    val size: Long,
    val modifiedEpochMs: Long,
    val isEncrypted: Boolean,
)

/** One forward pass over an archive, backed by libarchive. Not thread safe. */
internal interface NativeArchive {
    /** libarchive's own name for the format, e.g. "RAR 5", "7-Zip", "POSIX ustar format". */
    val formatName: String

    /** Moves to the next header; null at the end of the archive. Unread data of the previous entry is skipped. */
    fun nextEntry(): NativeEntry?

    /** Reads body bytes of the current entry; 0 at the end of the entry. */
    fun read(buffer: ByteArray, offset: Int, count: Int): Int

    /** Releases the native handle. Safe to call twice. Does not mark any volume finished. */
    fun close()
}

/** Counts and answers password requests raised from inside the native reader. */
internal class PasswordTracker(
    private val provider: ArchivePasswordProvider?,
    private val archiveName: String,
) {
    var attempts = 0
        private set

    /** The provider had nothing more to offer (user cancelled the dialog, or no provider). */
    var refused = false
        private set

    /** Called by the native passphrase callback. */
    fun next(): String? {
        attempts++
        val answer = provider?.password(archiveName, attempts)
        if (answer == null) refused = true
        return answer
    }

    /** True when a password was asked for at all. */
    val wasAsked: Boolean get() = attempts > 0
}

internal class NativeArchiveUnavailable(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The libarchive binding of the platform: the Java bindings of `me.zhanghai.android.libarchive` on Android, the
 * cinterop of a pinned libarchive static library on iOS. Loading the native library happens on the first
 * [open], never before, so users without archives load nothing.
 */
internal expect object NativeLibArchive {
    /** True when the native library can be loaded on this device (checked on first use, then cached). */
    fun isAvailable(): Boolean

    /**
     * Opens [volumes] as one archive. Reads volume 0 first and moves to the next when the reader runs out,
     * calling [ArchiveVolumes.finished] for the one it leaves, and for the last one when the end of the archive is
     * reached, but only when [consume] is true (the extraction pass). Listing and probing passes pass false so they
     * never delete a part. Throws [com.nuvio.app.features.archive.ArchiveException]
     * for unreadable data and [NativeArchiveUnavailable] when the library cannot load.
     */
    fun open(volumes: ArchiveVolumes, passwords: PasswordTracker, cancel: ArchiveCancel, consume: Boolean): NativeArchive
}
