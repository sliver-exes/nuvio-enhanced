package com.nuvio.app.features.archive.pick

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.archive.ArchiveByteSource
import com.nuvio.app.features.archive.ArchiveCancel
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveFormat
import com.nuvio.app.features.archive.ArchiveOutput
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveServers
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.SNIFF_BYTES
import com.nuvio.app.features.archive.sniffContent
import com.nuvio.app.features.archive.zip.ZipDirectory
import com.nuvio.app.features.archive.zip.ZipEntryMapping
import com.nuvio.app.features.archive.zip.ZipSession
import com.nuvio.app.features.archive.zip.detectEntryMapping
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.archive_extract_failed
import nuvio.composeapp.generated.resources.archive_extracted
import org.jetbrains.compose.resources.getString

/** An opened local archive: its picker state, per-entry mappings and why entries cannot stream. */
internal class ArchiveBrowseData(
    val item: DownloadItem,
    val uri: String,
    val directory: ZipDirectory,
    val state: ArchivePickerState,
    val mappings: Map<Int, ZipEntryMapping>,
    val reasons: Map<Int, NotStreamable>,
) {
    fun canPlay(entry: ArchiveEntry): Boolean = entry.index in mappings && entry.index !in reasons
}

/** Grows in memory; for small entries (subtitles). */
internal class MemoryArchiveOutput : ArchiveOutput {
    private var data = ByteArray(0)
    private var size = 0
    override val length: Long get() = size.toLong()
    override fun write(buffer: ByteArray, offset: Int, count: Int) {
        if (size + count > data.size) data = data.copyOf(maxOf(data.size * 2, size + count, 1024))
        buffer.copyInto(data, size, offset, offset + count)
        size += count
    }
    override fun truncate(size: Long) { this.size = size.toInt().coerceIn(0, this.size) }
    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= size) return -1
        val n = minOf(count.toLong(), size - offset).toInt()
        data.copyInto(buffer, bufferOffset, offset.toInt(), offset.toInt() + n)
        return n
    }
    override fun commit(): String = ""
    override fun abort() { size = 0 }
    fun text(): String = data.decodeToString(0, size)
}

internal object ArchiveBrowse {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val subtitleCache = HashMap<String, List<StreamSubtitle>>()

    /** Cheap name test for showing "Browse archive": no file access. */
    fun looksLikeArchive(item: DownloadItem): Boolean {
        if (item.status != com.nuvio.app.features.downloads.DownloadStatus.Completed) return false
        val name = (item.localFileUri?.substringBefore('?')?.substringAfterLast('/') ?: item.fileName).lowercase()
        return name.endsWith(".zip")
    }

    suspend fun load(item: DownloadItem, uri: String): ArchiveBrowseData? = withContext(Dispatchers.IO) {
        if (sniffContent(ArchivePlatform.readHead(uri, SNIFF_BYTES)) != ArchiveFormat.Zip) return@withContext null
        val source = ArchivePlatform.openLocalSource(uri) ?: return@withContext null
        try {
            val directory = runCatching { ZipDirectory.read(source) }.getOrNull() ?: return@withContext null
            val session = ZipSession(source, directory)
            val state = ArchivePickerState.from(session.listing.entries)
            val mappings = HashMap<Int, ZipEntryMapping>()
            val reasons = HashMap<Int, NotStreamable>()
            for (row in state.rows) {
                if (row.kind != ArchiveEntryKind.Video) continue
                val record = directory.entries[row.entry.index]
                val mapping = runCatching { detectEntryMapping(source, record) }.getOrNull()
                if (mapping == null) {
                    reasons[row.entry.index] = NotStreamable.Corrupt
                    continue
                }
                mappings[row.entry.index] = mapping
                ArchiveStreamability.reasonFor(mapping, record.isEncrypted)?.let { reasons[row.entry.index] = it }
            }
            ArchiveBrowseData(item, uri, directory, state, mappings, reasons)
        } finally {
            source.close()
        }
    }

    /** Loopback URL plus matched subtitle tracks for playing [entry] in place; null when it cannot stream. */
    suspend fun prepareDirectPlay(data: ArchiveBrowseData, entry: ArchiveEntry): Pair<String, List<StreamSubtitle>>? =
        withContext(Dispatchers.IO) {
            if (!data.canPlay(entry)) return@withContext null
            val mapping = data.mappings.getValue(entry.index)
            val url = ArchiveServers.serve(mapping, entry.name) { ArchivePlatform.openLocalSource(data.uri) } ?: return@withContext null
            val subs = subtitleTracks(data, entry)
            synchronized(subtitleCache) { subtitleCache[url] = subs }
            url to subs
        }

    fun rememberSubtitles(url: String, subs: List<StreamSubtitle>) {
        synchronized(subtitleCache) { subtitleCache[url] = subs }
    }

    /** Subtitle tracks stored next to the archive for [url], for the player launch. */
    fun subtitlesFor(url: String?): List<StreamSubtitle> =
        if (url == null) emptyList() else synchronized(subtitleCache) { subtitleCache[url] }.orEmpty()

    private fun subtitleTracks(data: ArchiveBrowseData, video: ArchiveEntry): List<StreamSubtitle> {
        val matches = ArchiveSubtitleMatcher.match(video, data.state.rows.map { it.entry })
        if (matches.isEmpty()) return emptyList()
        val source = ArchivePlatform.openLocalSource(data.uri) ?: return emptyList()
        try {
            val session = ZipSession(source, data.directory)
            val base = ArchivePlatform.fileName(data.uri).substringBeforeLast('.')
            return matches.mapNotNull { match ->
                val out = ArchivePlatform.createOutput(data.uri, "$base.${match.entry.index}.${match.entry.name}") ?: return@mapNotNull null
                val result = session.extract(match.entry, out)
                if (result is ExtractResult.Success) {
                    StreamSubtitle(url = out.commit(), language = match.language ?: "und", name = match.entry.name)
                } else {
                    out.abort()
                    null
                }
            }
        } finally {
            source.close()
        }
    }

    /** Extracts one entry next to the archive; a season-pack episode is also filed in Downloads as that episode. */
    fun extract(data: ArchiveBrowseData, entry: ArchiveEntry) {
        scope.launch {
            val message = try {
                val bytes = extractOne(data, entry)
                getString(Res.string.archive_extracted, entry.name).also { if (bytes < 0) error("failed") }
            } catch (error: Throwable) {
                getString(Res.string.archive_extract_failed, error.message.orEmpty())
            }
            NuvioToastController.show(message)
        }
    }

    private fun extractOne(data: ArchiveBrowseData, entry: ArchiveEntry): Long {
        val source = ArchivePlatform.openLocalSource(data.uri) ?: error("Could not open the archive")
        try {
            val session = ZipSession(source, data.directory)
            val slot = data.state.mapping.episodes.firstOrNull { it.entry.index == entry.index }?.takeIf { data.state.isSeasonPack }
            val name = slot?.let { ArchivePackPlan.episodeFileName(data.item.title, it, entry) } ?: entry.name
            val out = ArchivePlatform.createOutput(data.uri, name) ?: error("Could not create the file next to the archive")
            when (val result = session.extract(entry, out, ArchiveCancel.Never)) {
                is ExtractResult.Success -> {
                    val uri = out.commit()
                    if (slot != null) DownloadsRepository.addExtractedEpisode(data.item, slot.season, slot.episode, name, uri, result.bytesWritten)
                    return result.bytesWritten
                }
                is ExtractResult.CrcMismatch -> { out.abort(); error("Checksum mismatch") }
                is ExtractResult.Failed -> { out.abort(); error(result.message) }
                is ExtractResult.Unsupported -> { out.abort(); error(result.reason) }
                is ExtractResult.PasswordRequired -> { out.abort(); error("The archive is password protected") }
                ExtractResult.Cancelled -> { out.abort(); error("Cancelled") }
            }
        } finally {
            source.close()
        }
    }
}

/** One browse request at a time; [ArchiveBrowseHost] shows it. */
internal object ArchiveBrowseRequests {
    private val _current = MutableStateFlow<DownloadItem?>(null)
    val current: StateFlow<DownloadItem?> = _current.asStateFlow()
    fun open(item: DownloadItem) { _current.value = item }
    fun close() { _current.value = null }
}

@Composable
internal fun ArchiveBrowseHost(onPlay: (item: DownloadItem, url: String, subtitles: List<StreamSubtitle>) -> Unit) {
    val item by ArchiveBrowseRequests.current.collectAsState()
    val current = item ?: return
    var data by remember(current.id) { mutableStateOf<ArchiveBrowseData?>(null) }
    LaunchedEffect(current.id) {
        val uri = DownloadsRepository.playableLocalFileUri(current)
        val loaded = uri?.let { ArchiveBrowse.load(current, it) }
        if (loaded == null) ArchiveBrowseRequests.close() else data = loaded
    }
    val loaded = data ?: return
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    ArchiveBrowserSheet(
        state = loaded.state,
        canPlay = loaded::canPlay,
        reasons = loaded.reasons,
        onDismiss = ArchiveBrowseRequests::close,
        onPlay = { entry ->
            scope.launch {
                ArchiveBrowse.prepareDirectPlay(loaded, entry)?.let { (url, subs) -> onPlay(current, url, subs) }
            }
        },
        onExtract = { entry -> ArchiveBrowse.extract(loaded, entry) },
    )
}
