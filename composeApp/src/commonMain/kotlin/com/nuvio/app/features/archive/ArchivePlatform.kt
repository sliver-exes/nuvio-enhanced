package com.nuvio.app.features.archive

/** A file next to another: where it is, its name and its size. */
internal class SiblingFile(val uri: String, val name: String, val size: Long)

/** Progress report for the system notification of an extraction. */
internal enum class ArchiveNotifyState { Running, Done, Failed, Cancelled }

/** What each platform provides to the archive code: files, HTTP Range reads, space, notifications. */
internal expect object ArchivePlatform {
    /** Opens a local archive (file:// path, content:// document) for random-access reads; null when unreadable. */
    fun openLocalSource(uri: String): ArchiveByteSource?

    /**
     * Opens a remote archive for Range reads. Blocks while it asks the server for the size. Null when the
     * server does not honour Range (the archive cannot be read by parts).
     */
    fun openRemoteSource(url: String, headers: Map<String, String>): ArchiveByteSource?

    /**
     * A new output file named [fileName] next to the archive at [archiveUri]. Written as "name.part" and
     * renamed by [ArchiveOutput.commit]. Null when the folder cannot be written.
     */
    fun createOutput(archiveUri: String, fileName: String): ArchiveOutput?

    /**
     * A scratch output named [fileName] in the app's private cache (not next to any archive), for playing a
     * remote compressed archive while it decodes. [ArchiveOutput.abort] deletes it; it is never committed.
     */
    fun createScratchOutput(fileName: String): ArchiveOutput?

    /** Free bytes where [createScratchOutput] writes, or null when unknown. */
    fun scratchFreeBytes(): Long?

    fun deleteFile(uri: String): Boolean

    /** Free bytes on the volume holding [uri], or null when unknown. */
    fun freeBytesNear(uri: String): Long?

    /** URI of the file named [name] in the folder that holds [uri] (the download folder for a content URI), or null. */
    fun findSibling(uri: String, name: String): String?

    /** The files (not folders) in the folder that holds [uri], listed once; null when the folder cannot be read. */
    fun listSiblings(uri: String): List<SiblingFile>?

    /** Display name of the file at [uri], without folders. */
    fun fileName(uri: String): String

    /** Up to [maxBytes] from the start of the local file; empty when unreadable. */
    fun readHead(uri: String, maxBytes: Int): ByteArray

    /** Shows, updates or clears the notification of an extraction. */
    fun notifyProgress(
        downloadId: String,
        title: String,
        bytesDone: Long,
        bytesTotal: Long,
        speedBytesPerSecond: Long,
        state: ArchiveNotifyState,
    )
}
