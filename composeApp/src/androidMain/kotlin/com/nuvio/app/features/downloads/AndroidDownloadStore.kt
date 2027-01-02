package com.nuvio.app.features.downloads

import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import com.nuvio.app.features.archive.ArchiveVideoPlan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
internal data class AndroidDownloadTransfer(
    val item: DownloadItem,
    val jobId: Int,
    val generation: String,
    val validator: String? = null,
    val retryCount: Int = 0,
    val exportTreeUri: String? = null,
    val partialDocumentUri: String? = null,
    val directWrite: Boolean = true,
    /** While segments are written in parallel, the contiguous part of the file; null when its length is the resume point. */
    val safeOffset: Long? = null,
    /** Per-segment progress of a stopped segmented run; null when the file's length (or [safeOffset]) is the resume point. */
    val segmentState: SegmentState? = null,
    /** Set when this download unpacks one video from a zip while downloading; null for ordinary files. */
    val archive: ArchiveVideoPlan? = null,
)

internal class AndroidDownloadStore(private val directory: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()
    private val state = MutableStateFlow(load())
    val transfers = state.asStateFlow()

    fun get(fileName: String): AndroidDownloadTransfer? = state.value[fileName]

    fun begin(
        item: DownloadItem,
        exportTreeUri: String? = null,
        /** An unfinished transfer of the same content whose partial file this one continues. */
        adoptedFrom: AndroidDownloadTransfer? = null,
        /** Whether a finished transfer's file is still there; true keeps it finished instead of downloading it again. */
        completedFileExists: (String) -> Boolean = { false },
    ): AndroidDownloadTransfer = synchronized(lock) {
        val previous = get(item.fileName)?.takeIf { it.item.id == item.id }
        if (previous?.item?.status == DownloadStatus.Downloading) return@synchronized previous
        // The repository can miss the completion (cancel or a network rule change in the last seconds): starting over
        // would write the whole file again and finalize it as "name (1)", orphaning the first copy.
        if (previous?.item?.status == DownloadStatus.Completed &&
            previous.item.localFileUri?.let(completedFileExists) == true
        ) return@synchronized previous
        val transfer = AndroidDownloadTransfer(
            item = item.copy(status = DownloadStatus.Downloading, errorMessage = null, localFileUri = null),
            jobId = previous?.jobId ?: ((state.value.values.maxOfOrNull { it.jobId } ?: 0) + 1),
            generation = UUID.randomUUID().toString(),
            validator = (previous ?: adoptedFrom)?.validator,
            safeOffset = (previous ?: adoptedFrom)?.safeOffset,
            // fork:resume:keep-ranges: an adopted file keeps its finished ranges too; the transfer checks the new
            // link against them (head, tail and the last range) before it trusts any, and drops them to the prefix if not.
            segmentState = (previous ?: adoptedFrom)?.segmentState,
            archive = previous?.archive,
            exportTreeUri = exportTreeUri,
            partialDocumentUri = (previous ?: adoptedFrom)?.takeIf { it.exportTreeUri == exportTreeUri }?.partialDocumentUri,
            directWrite = (previous ?: adoptedFrom)?.takeIf { it.exportTreeUri == exportTreeUri }?.directWrite ?: true,
        )
        save(transfer)
        transfer
    }

    fun update(
        fileName: String,
        generation: String,
        transform: (AndroidDownloadTransfer) -> AndroidDownloadTransfer,
    ): AndroidDownloadTransfer? = synchronized(lock) {
        val current = get(fileName)?.takeIf { it.generation == generation } ?: return@synchronized null
        transform(current).also(::save)
    }

    /**
     * Like [update], but when the record cannot be written (the volume is full) the new state is still
     * kept in memory, so a failure is shown instead of leaving the item stuck in Downloading.
     */
    fun updateBestEffort(
        fileName: String,
        generation: String,
        transform: (AndroidDownloadTransfer) -> AndroidDownloadTransfer,
    ): AndroidDownloadTransfer? = synchronized(lock) {
        val current = get(fileName)?.takeIf { it.generation == generation } ?: return@synchronized null
        val next = transform(current)
        try {
            save(next)
        } catch (error: Exception) {
            android.util.Log.w("NuvioDownloads", "Could not persist ${next.item.status} for $fileName", error)
            state.value = state.value + (fileName to next)
        }
        next
    }

    fun remove(fileName: String) = synchronized(lock) {
        AtomicFile(recordFile(fileName)).delete()
        state.value = state.value - fileName
    }

    private fun save(transfer: AndroidDownloadTransfer) {
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create download state directory" }
        val file = AtomicFile(recordFile(transfer.item.fileName))
        val output = file.startWrite()
        try {
            output.write(json.encodeToString(transfer).toByteArray())
            file.finishWrite(output)
        } catch (error: Throwable) {
            file.failWrite(output)
            throw error
        }
        state.value = state.value + (transfer.item.fileName to transfer)
    }

    private fun load(): Map<String, AndroidDownloadTransfer> = directory.listFiles().orEmpty()
        .filter { it.name.endsWith(".json") || it.name.endsWith(".json.bak") }
        .map { File(it.path.removeSuffix(".bak")) }
        .distinct()
        .mapNotNull { file ->
            runCatching {
                json.decodeFromString<AndroidDownloadTransfer>(AtomicFile(file).readFully().decodeToString())
            }.getOrNull()
        }.associateBy { it.item.fileName }

    private fun recordFile(fileName: String): File {
        val key = MessageDigest.getInstance("SHA-256").digest(fileName.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$key.json")
    }
}
