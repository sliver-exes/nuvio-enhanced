package com.nuvio.app.features.downloads

import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import com.nuvio.app.features.p2p.TorrentDownloadEngine
import java.io.File
import java.net.URI

internal actual object DownloadsPlatformDownloader {
    // Transfers stream into a .part file and resume with a Range request.
    actual val restartKeepsProgress: Boolean = true

    actual val supportsTorrentSource: Boolean = true

    actual val maxParallelTorrentDownloads: Int = TorrentDownloadEngine.MAX_PARALLEL

    private var appContext: Context? = null
    private var downloadScheduler: AndroidDownloadScheduler? = null
    private val observerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun initialize(context: Context) {
        scheduler(context)
    }

    /** The application context once downloads were initialised; null before. */
    internal fun applicationContext(): Context? = appContext

    @Synchronized
    internal fun scheduler(context: Context): AndroidDownloadScheduler {
        appContext = context.applicationContext
        // A receiver, job or worker can start the process without MainActivity; the settings would
        // otherwise latch their defaults (mobile data off, no chosen folder) for its lifetime.
        DownloadsStorage.initialize(context.applicationContext)
        DownloadsSettingsStorage.initialize(context.applicationContext)
        return downloadScheduler ?: AndroidDownloadScheduler(context.applicationContext).also { downloadScheduler = it }
    }

    internal fun managedTransfers(): List<AndroidDownloadTransfer> =
        downloadScheduler?.store?.transfers?.value?.values?.toList().orEmpty()

    actual suspend fun prepareTorrent(item: DownloadItem) = AndroidTorrentDownload.prepare(item)

    actual fun discardTorrent(item: DownloadItem) {
        observerScope.launch(Dispatchers.IO) { AndroidTorrentDownload.discard(item) }
    }

    actual fun restoreItem(item: DownloadItem): DownloadItem = downloadScheduler?.restore(item)
        ?: if (item.status == DownloadStatus.Downloading) item.copy(status = DownloadStatus.Paused) else item

    actual fun pauseRestoredItem(item: DownloadItem) { downloadScheduler?.pause(item.fileName) }

    actual fun downloadFolderAvailable(): Boolean {
        val tree = DownloadsSettingsRepository.downloadLocationUri.value?.takeIf { it.isNotBlank() } ?: return true
        return AndroidDownloadExport.writableFolder(tree) != null
    }

    actual fun clearUnfinishedTransfers() { downloadScheduler?.clearUnfinishedTransfers() }

    actual fun discardStaleTransferFiles(items: List<DownloadItem>) {
        val scheduler = downloadScheduler ?: return
        observerScope.launch(Dispatchers.IO) {
            // Only once the repository finished loading, and with its list as it is then (a download enqueued meanwhile is in it).
            runCatching {
                DownloadsRepository.ensureLoadedOffMain()
                scheduler.sweepOrphans(items + DownloadsRepository.uiState.value.items)
            }
        }
    }

    actual fun start(
        request: DownloadPlatformRequest,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit,
        onSuccess: (localFileUri: String, totalBytes: Long?) -> Unit,
        onFailure: (message: String) -> Unit,
        onPaused: () -> Unit,
        onQueued: () -> Unit,
    ): DownloadsTaskHandle {
        val scheduler = checkNotNull(downloadScheduler) { "Downloads are not initialized" }
        val transfer = scheduler.enqueue(request.item)
        val observer = observerScope.launch {
            scheduler.store.transfers.map { it[request.destinationFileName] }
                .distinctUntilChanged()
                .takeWhile { current ->
                    if (current == null || current.generation != transfer.generation) return@takeWhile false
                    val item = current.item
                    when (item.status) {
                        DownloadStatus.Downloading -> onProgress(item.downloadedBytes, item.totalBytes)
                        DownloadStatus.Completed -> onSuccess(checkNotNull(item.localFileUri), item.totalBytes)
                        DownloadStatus.Failed -> {
                            onProgress(item.downloadedBytes, item.totalBytes)
                            onFailure(item.errorMessage ?: "Download failed")
                        }
                        DownloadStatus.Paused -> {
                            onProgress(item.downloadedBytes, item.totalBytes)
                            onPaused()
                        }
                        DownloadStatus.Queued -> onQueued()
                    }
                    item.status == DownloadStatus.Downloading
                }.collect()
        }
        return object : DownloadsTaskHandle {
            override fun cancel() {
                observer.cancel()
                if (scheduler.store.get(request.destinationFileName)?.generation == transfer.generation) {
                    scheduler.pause(request.destinationFileName)
                }
            }
        }
    }

    actual fun removeFile(localFileUri: String?): Boolean {
        if (localFileUri.isNullOrBlank()) return false
        if (AndroidDownloadExport.isContentUri(localFileUri)) {
            DownloadSubtitleStorage(localFileUri).remove()
            return AndroidDownloadExport.delete(localFileUri)
        }
        val file = localFileUri.toLocalFileOrNull() ?: return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    actual fun removePartialFile(destinationFileName: String): Boolean {
        val scheduler = downloadScheduler ?: return false
        scheduler.remove(destinationFileName)
        return true
    }

    actual fun partialFileLocation(destinationFileName: String): PartialFileLocation? {
        val context = appContext ?: return null
        val name = destinationFileName.trim().takeIf { it.isNotBlank() } ?: return null
        val directory = File(context.filesDir, "downloads")
        val store = downloadScheduler?.store
        val final = File(directory, name)
        val part = File(directory, "$name.part").takeIf { it.isFile }
            ?: return documentPartialLocation(context, name, final, store)
        // A segmented run leaves zero holes past store.safeOffset; null means the length is the prefix.
        val safeBytes = {
            if (part.isFile) minOf(part.length(), store?.get(name)?.safeOffset ?: Long.MAX_VALUE)
            else final.takeIf { it.isFile }?.length() ?: 0L
        }
        return PartialFileLocation(
            part.absolutePath, final.absolutePath, final.toURI().toString(), part.length(), safeBytes,
            coverage = { store?.get(name)?.segmentState?.let { segmentCoverage(it.segments, it.done) } }, // fork:dl:partial-remote
            remoteFill = true, // fork:dl:partial-remote
        ) {
            FileGrowingReader(part.absolutePath, final.absolutePath)
        }
    }

    /** A `.part` written in place to a document in the chosen folder; the player URL is a stand-in final path. */
    private fun documentPartialLocation(
        context: Context,
        name: String,
        final: File,
        store: AndroidDownloadStore?,
    ): PartialFileLocation? {
        val partial = store?.get(name)?.partialDocumentUri?.takeIf(AndroidDownloadExport::exists) ?: return null
        val document = GrowingDocument(context, name, store)
        return PartialFileLocation(
            partPath = partial,
            finalPath = final.absolutePath,
            finalUri = final.toURI().toString(),
            partSizeBytes = document.safeBytes(),
            safeBytes = document::safeBytes,
            coverage = { store?.get(name)?.segmentState?.let { segmentCoverage(it.segments, it.done) } }, // fork:dl:partial-remote
            remoteFill = true, // fork:dl:partial-remote
            openReader = document::openReader,
        )
    }

    // Android transfers always write the .part in place; nothing to move.
    actual fun prepareForLocalPlayback(downloadId: String) = Unit

    actual fun isBackgroundSessionTransfer(downloadId: String): Boolean = false

    actual fun resolveLocalFileUri(localFileUri: String?, destinationFileName: String): String? {
        if (localFileUri != null && AndroidDownloadExport.isContentUri(localFileUri)) {
            if (appContext != null && AndroidDownloadExport.exists(localFileUri)) return localFileUri
        }
        localFileUri
            ?.toLocalFileOrNull()
            ?.takeIf { it.exists() }
            ?.let { return it.toURI().toString() }

        val context = appContext ?: return null
        val fileName = destinationFileName.trim().takeIf { it.isNotBlank() }
            ?: localFileUri
                ?.toLocalFileOrNull()
                ?.name
                ?.takeIf { it.isNotBlank() }
            ?: return null
        val downloadsDir = File(context.filesDir, "downloads")
        val localFile = File(downloadsDir, fileName)
        return localFile.takeIf { it.exists() }?.toURI()?.toString()
    }

    /** Files go out as content URIs; nothing is copied. SAF/MediaStore URIs are passed through unchanged. */
    actual fun shareFiles(localFileUris: List<String>): Boolean {
        val context = appContext ?: return false
        val uris = localFileUris.mapNotNull { raw ->
            if (AndroidDownloadExport.isContentUri(raw)) {
                Uri.parse(raw)
            } else {
                raw.toLocalFileOrNull()?.takeIf { it.exists() }?.let { file ->
                    runCatching {
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    }.getOrNull()
                }
            }
        }
        if (uris.isEmpty()) return false
        val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = shareMimeType(uris, context)
            if (uris.size == 1) {
                putExtra(Intent.EXTRA_STREAM, uris.single())
            } else {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            }
            clipData = ClipData.newRawUri(null, uris.first()).also { clip ->
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, null).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(chooser) }.isSuccess
    }

    actual fun openDownloadsDirectory(): Boolean {
        val context = appContext ?: return false
        val treeUri = DownloadsSettingsRepository.run {
            ensureLoaded()
            downloadLocationUri.value
        }
        val customUri = treeUri
            ?.takeIf { AndroidDownloadExport.writableFolder(it) != null }
            ?.let(AndroidDownloadExport::treeDocumentUri)
        val downloadsDir = File(context.filesDir, "downloads").apply { mkdirs() }
        val uri = customUri ?: runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                downloadsDir,
            )
        }.getOrNull() ?: return false

        val intents = listOf(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "resource/folder")
            },
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "vnd.android.document/directory")
            },
            Intent(Intent.ACTION_VIEW).apply {
                data = uri
            },
        )

        return intents.any { intent ->
            intent.addCategory(Intent.CATEGORY_DEFAULT)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)

            runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }
}

private const val FALLBACK_MIME = "video/*"

private fun shareMimeType(uris: List<Uri>, context: Context): String {
    val types = uris.map { uri ->
        val fromResolver = if (uri.scheme == "content") context.contentResolver.getType(uri) else null
        fromResolver?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: MimeTypeMap.getFileExtensionFromUrl(uri.toString()).lowercase()
                .takeIf { it.isNotBlank() }
                ?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) }
            ?: FALLBACK_MIME
    }.distinct()
    return when {
        types.size == 1 -> types.single()
        types.all { it.startsWith("video/") } -> FALLBACK_MIME
        else -> "*/*"
    }
}

internal fun String.toLocalFileOrNull(): File? {
    return runCatching {
        if (startsWith("file:")) {
            File(URI(this))
        } else {
            File(this)
        }
    }.getOrNull()
}
