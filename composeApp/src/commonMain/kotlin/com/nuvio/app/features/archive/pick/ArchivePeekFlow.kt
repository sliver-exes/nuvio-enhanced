package com.nuvio.app.features.archive.pick

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.nuvio.app.features.archive.ArchiveEntry
import com.nuvio.app.features.archive.ArchiveExtractors
import com.nuvio.app.features.archive.ArchivePlatform
import com.nuvio.app.features.archive.ArchiveVideoPlan
import com.nuvio.app.features.archive.ExtractResult
import com.nuvio.app.features.archive.zip.ZIP_METHOD_DEFLATE
import com.nuvio.app.features.archive.zip.ZIP_METHOD_STORED
import com.nuvio.app.features.archive.zip.ZipSession
import com.nuvio.app.features.archive.zip.detectEntryMapping
import com.nuvio.app.features.downloads.ArchiveSubtitleText
import com.nuvio.app.features.downloads.LOOPBACK_PATH_PREFIX
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One entry chosen for download: the plan to fetch just its bytes, its episode slot and its matched subtitles. */
class ArchivePick internal constructor(
    /** Null when the archive is not a zip: Part A's entry download maps zip entries only. */
    internal val plan: ArchiveVideoPlan?,
    internal val entry: ArchiveEntry,
    val season: Int?,
    val episode: Int?,
    internal val subtitles: List<ArchiveSubtitleText>,
) {
    fun videoId(parentMetaId: String, fallback: String): String =
        if (season != null && episode != null && parentMetaId.isNotBlank()) "$parentMetaId:$season:$episode" else fallback
}

internal class PendingPeek(
    val state: ArchivePickerState,
    val answer: CompletableDeferred<ArchivePickerState?>,
)

/** The entries to take from a peeked archive. Pure, so it is tested. */
internal fun chooseArchiveEntries(state: ArchivePickerState, wantedSeason: Int?, wantedEpisode: Int?): List<ArchiveEntry> {
    val videos = state.rows.filter { it.kind == ArchiveEntryKind.Video }.map { it.entry }
    if (videos.size <= 1) return videos
    val slot = state.mapping.episodes.firstOrNull { wantedEpisode != null && it.episode == wantedEpisode && (wantedSeason == null || it.season == wantedSeason) }
    return listOf(slot?.entry ?: videos.maxBy { it.uncompressedSize })
}

/**
 * Sniffs an archive behind a link by its bytes (a Range probe of the head plus the zip tail, through every
 * registered extractor) before it is downloaded, and turns it into the entries to download.
 */
internal object ArchivePeekFlow {
    private val _pending = MutableStateFlow<PendingPeek?>(null)
    val pending: StateFlow<PendingPeek?> = _pending.asStateFlow()
    private const val PROBE_TIMEOUT_MS = 8_000L
    private const val MAX_SUBTITLE_BYTES = 2L * 1024 * 1024

    /**
     * Null: not an archive (or not readable by parts), download the link as it is.
     * Empty list: the user dismissed the picker, download nothing.
     * Otherwise the entries to download, one download each. [interactive] lets a season pack ask the user.
     */
    suspend fun resolve(
        url: String?,
        headers: Map<String, String>,
        wantedSeason: Int?,
        wantedEpisode: Int?,
        interactive: Boolean,
    ): List<ArchivePick>? {
        if (url == null || !(url.startsWith("https://", true) || url.startsWith("http://", true))) return null
        // Our own loopback servers are not links to peek at.
        if (url.startsWith("http://127.0.0.1:") && "/$LOOPBACK_PATH_PREFIX/" in url) return null
        val probed = withTimeoutOrNull(PROBE_TIMEOUT_MS) { withContext(Dispatchers.IO) { probe(url, headers) } } ?: return null
        var state = probed.state
        var chosen = chooseArchiveEntries(state, wantedSeason, wantedEpisode)
        if (interactive && state.rows.count { it.kind == ArchiveEntryKind.Video } >= 2) {
            val answer = CompletableDeferred<ArchivePickerState?>()
            _pending.value = PendingPeek(state, answer)
            val picked = answer.await()
            _pending.value = null
            if (picked == null || !picked.canConfirm) return emptyList()
            state = picked
            chosen = picked.selectedEntries.filter { e -> picked.rows.first { it.entry.index == e.index }.kind == ArchiveEntryKind.Video }
            if (chosen.isEmpty()) return emptyList()
        }
        if (chosen.isEmpty()) return null
        val picks = withContext(Dispatchers.IO) { build(url, headers, state, chosen) } ?: return null
        // Only zip entries can be fetched by themselves today; any other format downloads as a whole (Part B).
        return picks.takeIf { list -> list.all { it.plan != null } }
    }

    private class Probed(val state: ArchivePickerState)

    private fun probe(url: String, headers: Map<String, String>): Probed? {
        val source = ArchivePlatform.openRemoteSource(url, headers) ?: return null
        return try {
            val session = runCatching { ArchiveExtractors.open(source) }.getOrNull() ?: return null
            try {
                val state = ArchivePickerState.from(session.listing)
                state.takeIf { s -> s.rows.any { it.kind == ArchiveEntryKind.Video } }?.let(::Probed)
            } finally {
                session.close()
            }
        } finally {
            source.close()
        }
    }

    private fun build(url: String, headers: Map<String, String>, state: ArchivePickerState, chosen: List<ArchiveEntry>): List<ArchivePick>? {
        val source = ArchivePlatform.openRemoteSource(url, headers) ?: return null
        try {
            val session = runCatching { ArchiveExtractors.open(source) }.getOrNull() ?: return null
            val zip = session as? ZipSession
            val all = state.rows.map { it.entry }
            val slots = state.mapping.episodes.associateBy { it.entry.index }
            val packed = state.isSeasonPack
            return chosen.map { entry ->
                val record = zip?.directory?.entries?.getOrNull(entry.index)
                val plan = record
                    ?.takeIf { (it.method == ZIP_METHOD_STORED || it.method == ZIP_METHOD_DEFLATE) && !it.isEncrypted }
                    ?.let { runCatching { ArchiveVideoPlan(it.name, it.index, it.method, it.crc32, detectEntryMapping(source, it), source.length) }.getOrNull() }
                val slot = slots[entry.index]?.takeIf { packed }
                val subs = ArchiveSubtitleMatcher.match(entry, all).mapNotNull { match ->
                    if (match.entry.uncompressedSize !in 1..MAX_SUBTITLE_BYTES) return@mapNotNull null
                    val mem = MemoryArchiveOutput()
                    if (runCatching { session.extract(match.entry, mem) }.getOrNull() !is ExtractResult.Success) return@mapNotNull null
                    val text = mem.text(match.language) ?: return@mapNotNull null
                    ArchiveSubtitleText(match.entry.name, match.entry.extension.ifEmpty { "srt" }, match.language ?: "und", text)
                }
                ArchivePick(plan, entry, slot?.season, slot?.episode, subs)
            }
        } finally {
            source.close()
        }
    }

    internal fun answer(pending: PendingPeek, state: ArchivePickerState?) {
        pending.answer.complete(state)
    }
}

@Composable
internal fun ArchivePeekHost() {
    val pending by ArchivePeekFlow.pending.collectAsState()
    val current = pending ?: return
    ArchivePeekSheet(
        initial = current.state,
        onDismiss = { ArchivePeekFlow.answer(current, null) },
        onConfirm = { _, state -> ArchivePeekFlow.answer(current, state) },
    )
}
