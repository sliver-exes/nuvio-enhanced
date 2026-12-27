package com.nuvio.app.features.archive

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import com.nuvio.app.features.downloads.AndroidDownloadExport
import com.nuvio.app.features.downloads.DownloadSink
import com.nuvio.app.features.downloads.DownloadsLiveStatusPlatform
import com.nuvio.app.features.downloads.DownloadsNotificationActionReceiver
import com.nuvio.app.features.downloads.DownloadsPlatformDownloader
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.DownloadsSettingsRepository
import com.nuvio.app.features.downloads.DownloadsStoragePlatform
import com.nuvio.app.features.downloads.FileDownloadSink
import com.nuvio.app.features.downloads.downloadHttpClient
import com.nuvio.app.features.downloads.formatDownloadSpeed
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import kotlinx.coroutines.runBlocking
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_extract_cancel
import nuvio.composeapp.generated.resources.archive_extract_done
import nuvio.composeapp.generated.resources.archive_extract_notification_title
import nuvio.composeapp.generated.resources.downloads_speed
import org.jetbrains.compose.resources.getString

internal actual object ArchivePlatform {
    private val context: Context? get() = DownloadsPlatformDownloader.applicationContext()

    actual fun openLocalSource(uri: String): ArchiveByteSource? = runCatching {
        if (AndroidDownloadExport.isContentUri(uri)) {
            val pfd = context?.contentResolver?.openFileDescriptor(Uri.parse(uri), "r") ?: return@runCatching null
            val input = FileInputStream(pfd.fileDescriptor)
            ChannelArchiveSource(input.channel, pfd.statSize) {
                runCatching { input.close() }
                runCatching { pfd.close() }
            }
        } else {
            val file = uri.toFile()
            val input = FileInputStream(file)
            ChannelArchiveSource(input.channel, file.length()) { runCatching { input.close() } }
        }
    }.getOrNull()

    actual fun openRemoteSource(url: String, headers: Map<String, String>): ArchiveByteSource? =
        HttpRangeSource.open(downloadHttpClient, url, headers)

    actual fun createOutput(archiveUri: String, fileName: String): ArchiveOutput? = runCatching {
        if (AndroidDownloadExport.isContentUri(archiveUri)) {
            val tree = DownloadsSettingsRepository.downloadLocationUri.value ?: return@runCatching null
            val folder = AndroidDownloadExport.writableFolder(tree) ?: return@runCatching null
            val partial = AndroidDownloadExport.createPartial(folder, fileName) ?: return@runCatching null
            SinkArchiveOutput(
                sink = AndroidDownloadExport.sink(partial.toString()),
                onCommit = { AndroidDownloadExport.finalizePartial(partial.toString(), fileName).toString() },
                onAbort = { AndroidDownloadExport.delete(partial.toString()) },
            )
        } else {
            val archive = archiveUri.toFile()
            val directory = archive.parentFile ?: return@runCatching null
            val part = File(directory, "$fileName.part")
            val target = File(directory, fileName)
            SinkArchiveOutput(
                sink = FileDownloadSink(part),
                onCommit = {
                    if (target.exists()) target.delete()
                    check(part.renameTo(target)) { "Could not finalize the extracted video" }
                    target.toURI().toString()
                },
                onAbort = { part.delete() },
            )
        }
    }.getOrNull()

    private fun scratchDirectory(): File? = context?.cacheDir?.let { File(it, "archive-scratch") }

    actual fun createScratchOutput(fileName: String): ArchiveOutput? = runCatching {
        val directory = scratchDirectory() ?: return@runCatching null
        check(directory.isDirectory || directory.mkdirs()) { "No scratch folder" }
        // Left over from a player that was killed: nothing reads those files any more.
        directory.listFiles()?.forEach { it.delete() }
        val part = File(directory, "$fileName.part")
        SinkArchiveOutput(
            sink = FileDownloadSink(part),
            onCommit = { error("Scratch output is never committed") },
            onAbort = { part.delete() },
        )
    }.getOrNull()

    actual fun scratchFreeBytes(): Long? =
        runCatching { StatFs((scratchDirectory()?.parentFile ?: return null).path).availableBytes }.getOrNull()

    actual fun deleteFile(uri: String): Boolean =
        if (AndroidDownloadExport.isContentUri(uri)) {
            AndroidDownloadExport.delete(uri)
        } else {
            runCatching { uri.toFile().delete() }.getOrDefault(false)
        }

    actual fun findSibling(uri: String, name: String): String? =
        listSiblings(uri)?.firstOrNull { it.name == name }?.uri

    /** The folder that holds [uri] itself (not the current download location), listed with one provider query. */
    actual fun listSiblings(uri: String): List<SiblingFile>? = runCatching {
        if (AndroidDownloadExport.isContentUri(uri)) {
            val ctx = context ?: return@runCatching null
            val document = Uri.parse(uri)
            val id = DocumentsContract.getDocumentId(document)
            val parentId = if ('/' in id) id.substringBeforeLast('/') else id.substringBefore(':') + ":"
            val parent = DocumentsContract.buildDocumentUriUsingTree(document, parentId)
            DocumentFile.fromTreeUri(ctx, parent)?.listFiles()?.filter { it.isFile }
                ?.map { SiblingFile(it.uri.toString(), it.name.orEmpty(), it.length()) }
        } else {
            uri.toFile().parentFile?.listFiles()?.filter { it.isFile }
                ?.map { SiblingFile(it.toURI().toString(), it.name, it.length()) }
        }
    }.getOrNull()

    actual fun freeBytesNear(uri: String): Long? =
        if (AndroidDownloadExport.isContentUri(uri)) {
            DownloadsSettingsRepository.downloadLocationUri.value?.let(DownloadsStoragePlatform::freeBytesAt)
        } else {
            runCatching { StatFs(uri.toFile().parentFile?.path ?: return null).availableBytes }.getOrNull()
        }

    actual fun fileName(uri: String): String =
        if (AndroidDownloadExport.isContentUri(uri)) {
            val ctx = context
            val name = if (ctx != null) runCatching { DocumentFile.fromSingleUri(ctx, Uri.parse(uri))?.name }.getOrNull() else null
            name ?: Uri.parse(uri).lastPathSegment?.substringAfterLast('/').orEmpty()
        } else {
            runCatching { uri.toFile().name }.getOrDefault("")
        }

    actual fun readHead(uri: String, maxBytes: Int): ByteArray {
        val source = openLocalSource(uri) ?: return ByteArray(0)
        return try {
            val buffer = ByteArray(minOf(maxBytes.toLong(), source.length).toInt())
            var read = 0
            while (read < buffer.size) {
                val n = source.readAt(read.toLong(), buffer, read, buffer.size - read)
                if (n <= 0) break
                read += n
            }
            buffer.copyOf(read)
        } catch (_: Exception) {
            ByteArray(0)
        } finally {
            source.close()
        }
    }

    actual fun notifyProgress(
        downloadId: String,
        title: String,
        bytesDone: Long,
        bytesTotal: Long,
        speedBytesPerSecond: Long,
        state: ArchiveNotifyState,
    ) {
        val ctx = context ?: return
        val manager = NotificationManagerCompat.from(ctx)
        val id = DownloadsLiveStatusPlatform.notificationId("extract:$downloadId")
        if (state == ArchiveNotifyState.Cancelled || state == ArchiveNotifyState.Failed) {
            manager.cancel(id)
            return
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        if (!manager.areNotificationsEnabled()) return
        if (state == ArchiveNotifyState.Running) {
            // Same look as the download's own notification: title, artwork, percent bar, size, speed, time left, Cancel.
            val item = DownloadsRepository.downloadById(downloadId)
            if (item != null) {
                try {
                    manager.notify(id, DownloadsLiveStatusPlatform.buildExtractNotification(ctx, item, bytesDone, bytesTotal))
                } catch (_: SecurityException) {
                    // Notifications were revoked while the job ran; the job itself is unaffected.
                }
                return
            }
        }
        val builder = NotificationCompat.Builder(ctx, DownloadsLiveStatusPlatform.channelId)
            .setSmallIcon(com.nuvio.app.R.drawable.ic_notification_small)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        if (state == ArchiveNotifyState.Done) {
            builder.setContentTitle(runBlocking { getString(Res.string.archive_extract_done, title) })
                .setOngoing(false)
                .setAutoCancel(true)
                .setProgress(0, 0, false)
        } else {
            val percent = if (bytesTotal > 0L) ((bytesDone * 100L) / bytesTotal).toInt().coerceIn(0, 100) else -1
            val detail = buildList {
                if (percent >= 0) add("$percent%")
                if (speedBytesPerSecond > 0L) {
                    add(runBlocking { formatDownloadSpeed(speedBytesPerSecond, getString(Res.string.downloads_speed)) })
                    if (bytesTotal > bytesDone) {
                        val minutes = ((bytesTotal - bytesDone) / speedBytesPerSecond / 60L).coerceAtLeast(1L)
                        add("$minutes min")
                    }
                }
            }.joinToString(" - ")
            builder.setContentTitle(runBlocking { getString(Res.string.archive_extract_notification_title, title) })
                .setContentText(detail)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(100, percent.coerceAtLeast(0), percent < 0)
                .addAction(
                    0,
                    runBlocking { getString(Res.string.archive_extract_cancel) },
                    PendingIntent.getBroadcast(
                        ctx,
                        id,
                        Intent(ctx, DownloadsNotificationActionReceiver::class.java).apply {
                            action = DownloadsNotificationActionReceiver.actionCancelExtract
                            putExtra(DownloadsNotificationActionReceiver.extraDownloadId, downloadId)
                        },
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
        }
        try {
            manager.notify(id, builder.build())
        } catch (_: SecurityException) {
            // Notifications were revoked while the job ran; the job itself is unaffected.
        }
    }

    private fun String.toFile(): File = if (startsWith("file:")) File(URI(this)) else File(this)
}

/** Positional reads from a file channel; a single instance serves one thread at a time. */
internal class ChannelArchiveSource(
    private val channel: FileChannel,
    override val length: Long,
    private val onClose: () -> Unit,
) : ArchiveByteSource {
    @Synchronized
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= length) return -1
        val wrapped = ByteBuffer.wrap(buffer, bufferOffset, minOf(count.toLong(), length - offset).toInt())
        return channel.read(wrapped, offset)
    }

    override fun close() = onClose()
}

/** An [ArchiveOutput] over a download sink (private file or SAF document) with a rename on commit. */
internal class SinkArchiveOutput(
    private val sink: DownloadSink,
    private val onCommit: () -> String,
    private val onAbort: () -> Unit,
) : ArchiveOutput {
    private var stream: FileOutputStream? = null

    override val length: Long get() = sink.length()

    private fun output(): FileOutputStream =
        stream ?: sink.open(append = sink.length() > 0L).also { stream = it }

    override fun write(buffer: ByteArray, offset: Int, count: Int) {
        output().write(buffer, offset, count)
    }

    override fun truncate(size: Long) {
        closeStream()
        sink.truncate(size)
    }

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        val available = sink.length() - offset
        if (available <= 0L) return -1
        val n = minOf(count.toLong(), available).toInt()
        sink.readAt(offset, n).copyInto(buffer, bufferOffset)
        return n
    }

    override fun commit(): String {
        stream?.let {
            runCatching { it.fd.sync() }
        }
        closeStream()
        return onCommit()
    }

    override fun abort() {
        closeStream()
        runCatching { onAbort() }
    }

    override fun release() = closeStream()

    private fun closeStream() {
        runCatching { stream?.close() }
        stream = null
    }
}
