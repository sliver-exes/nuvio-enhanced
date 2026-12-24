package com.nuvio.app.features.streams

import com.nuvio.app.features.debrid.DebridStreamFacts
import com.nuvio.app.features.debrid.DebridStreamMetadata
import com.nuvio.app.features.debrid.DebridStreamPreferences
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.downloads.DownloadPreferredResolution
import com.nuvio.app.features.downloads.isSupportedDownloadUrl
import com.nuvio.app.features.downloads.isDownloadableDirectUrl
import com.nuvio.app.features.downloads.isTorrentDownloadCandidate

internal data class StreamSelectionResult(
    val stream: StreamItem,
    val facts: DebridStreamFacts,
    val sizeBytes: Long?,
)

/**
 * Picks the source to download for each episode of a batch download.
 *
 * Only download-capable streams are considered. Among them it prefers, in order:
 * 1. the smallest stream at or above the preferred resolution;
 * 2. otherwise the highest lower resolution, smallest first;
 * 3. otherwise, when no resolution is known, the smallest stream.
 * A known size beats an unknown one, and ties keep the input order.
 *
 * Torrent streams (when [torrentsSupported]) are a last resort: they are only chosen when no
 * direct or debrid stream exists, since a direct link is faster and needs no peers.
 */
internal object StreamSourcePrefillSelector {

    private const val MIN_VALID_FILE_SIZE_BYTES = 10_000_000L
    private const val MAX_VALID_FILE_SIZE_BYTES = 250_000_000_000L

    private val smallestFirst = compareBy<Candidate> { it.size == null }
        .thenBy { it.size ?: Long.MAX_VALUE }
        .thenBy { it.index }

    /** Debrid links count as eligible because they are resolved when the download is queued. */
    fun selectForBatch(
        streams: List<StreamItem>,
        preferredResolution: DownloadPreferredResolution = DownloadPreferredResolution.DEFAULT,
        torrentsSupported: Boolean = false,
        preferAddon: ((StreamItem) -> Boolean)? = null,
    ): StreamSelectionResult? =
        // The preferred addon (anime) is tried alone first; any other source is the fallback.
        preferAddon?.let { matches -> selectForBatch(streams.filter(matches), preferredResolution, torrentsSupported) }
            ?: select(streams.filter(::isDownloadCapable), preferredResolution)
            ?: if (torrentsSupported) {
                select(streams.filter { it.isTorrentDownloadCandidate(supported = true) }, preferredResolution)
            } else {
                null
            }

    /**
     * Picks the stream of another episode that is equivalent to [reference], the one the user chose:
     * the same addon at the same resolution, and among those the closest by name, then release
     * group, then size. Returns null when the addon has no such stream, so the caller keeps its pick.
     * Torrents are only considered when no direct or debrid stream is equivalent, as in [selectForBatch].
     */
    fun selectMatching(
        reference: StreamItem,
        streams: List<StreamItem>,
        torrentsSupported: Boolean = false,
    ): StreamSelectionResult? =
        matching(reference, streams.filter(::isDownloadCapable))
            ?: if (torrentsSupported) {
                matching(reference, streams.filter { it.isTorrentDownloadCandidate(supported = true) })
            } else {
                null
            }

    private val bestFirst = compareByDescending<Candidate> { it.resolution }
        .thenBy { it.size == null }
        .thenByDescending { it.size ?: 0L }
        .thenBy { it.index }

    private val episodeToken = Regex("""s\d+e\d+|\d+x\d+|e\d+|ep\d+""")

    private fun nameTokens(stream: StreamItem): Set<String> =
        (stream.behaviorHints.filename ?: stream.name ?: "")
            .lowercase()
            .split(Regex("""[^a-z0-9]+"""))
            .filter { it.isNotEmpty() && !episodeToken.matches(it) }
            .toSet()

    private fun similarity(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        return a.intersect(b).size.toDouble() / a.union(b).size
    }

    private fun matching(reference: StreamItem, eligible: List<StreamItem>): StreamSelectionResult? {
        val refFacts = DebridStreamMetadata.facts(reference, DebridStreamPreferences())
        val refTokens = nameTokens(reference)
        val refSize = sizeBytes(reference)
        val best = eligible
            .mapIndexed { index, stream ->
                Candidate(index, stream, DebridStreamMetadata.facts(stream, DebridStreamPreferences()), sizeBytes(stream))
            }
            .filter { it.stream.addonId == reference.addonId && it.resolution == refFacts.resolution.value }
            .sortedWith(
                compareByDescending<Candidate> { similarity(refTokens, nameTokens(it.stream)) }
                    .thenBy { !(refFacts.releaseGroup.isNotBlank() && it.facts.releaseGroup.equals(refFacts.releaseGroup, ignoreCase = true)) }
                    .thenBy { c -> c.size?.let { s -> refSize?.let { r -> kotlin.math.abs(s - r) } } ?: Long.MAX_VALUE }
                    .thenBy { it.index },
            )
            .firstOrNull() ?: return null
        return StreamSelectionResult(stream = best.stream, facts = best.facts, sizeBytes = best.size)
    }

    /** Orders streams for a picker list: highest resolution first, then largest size. */
    fun sortForPicker(streams: List<StreamItem>): List<StreamItem> =
        streams.mapIndexed { index, stream ->
            Candidate(index, stream, DebridStreamMetadata.facts(stream, DebridStreamPreferences()), sizeBytes(stream))
        }.sortedWith(bestFirst).map { it.stream }

    private fun select(
        eligible: List<StreamItem>,
        preferredResolution: DownloadPreferredResolution,
    ): StreamSelectionResult? {
        val candidates = eligible
            .mapIndexed { index, stream ->
                Candidate(
                    index = index,
                    stream = stream,
                    facts = DebridStreamMetadata.facts(stream, DebridStreamPreferences()),
                    size = sizeBytes(stream),
                )
            }

        val preferred = preferredResolution.resolution
        val selected = candidates.filter { it.resolution >= preferred }.minWithOrNull(smallestFirst)
            ?: candidates.filter { it.resolution in 1 until preferred }
                .minWithOrNull(compareByDescending<Candidate> { it.resolution }.then(smallestFirst))
            ?: candidates.minWithOrNull(smallestFirst)
            ?: return null
        return StreamSelectionResult(stream = selected.stream, facts = selected.facts, sizeBytes = selected.size)
    }

    private fun isDownloadCapable(stream: StreamItem): Boolean {
        return isDownloadableDirectUrl(stream.playableDirectUrl) ||
            DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)
    }

    private data class Candidate(
        val index: Int,
        val stream: StreamItem,
        val facts: DebridStreamFacts,
        val size: Long?,
    ) {
        val resolution: Int get() = facts.resolution.value
    }

    private fun isPlausibleFileSize(size: Long): Boolean =
        size in MIN_VALID_FILE_SIZE_BYTES..MAX_VALID_FILE_SIZE_BYTES

    fun sizeBytes(stream: StreamItem): Long? =
        stream.clientResolve?.stream?.raw?.size?.takeIf(::isPlausibleFileSize)
            ?: stream.behaviorHints.videoSize?.takeIf(::isPlausibleFileSize)
            ?: sizeFromText(stream)?.takeIf(::isPlausibleFileSize)

    // Thousands separators ("1,400 MB") are matched first; sizes followed by "/s" are bitrates, not files.
    private val textSize = Regex(
        """(\d{1,3}(?:,\d{3})+|\d+(?:[.,]\d+)?)\s*(GiB|GB|MiB|MB)\b(?!\s*/\s*s(?:ec)?(?![a-z0-9:]))""",
        RegexOption.IGNORE_CASE,
    )
    private val thousandsGrouped = Regex("""\d{1,3}(,\d{3})+""")

    /** Addons often only print the size in the title or description, e.g. "1.4 GB". */
    private fun sizeFromText(stream: StreamItem): Long? {
        val text = listOfNotNull(stream.name, stream.title, stream.description).joinToString(" ")
        return textSize.findAll(text)
            .mapNotNull { match ->
                val number = match.groupValues[1]
                val amount = (
                    if (thousandsGrouped.matches(number)) number.replace(",", "")
                    else number.replace(',', '.')
                ).toDoubleOrNull() ?: return@mapNotNull null
                val unit = if (match.groupValues[2].lowercase().startsWith("g")) 1_000_000_000.0 else 1_000_000.0
                (amount * unit).toLong()
            }
            .filter(::isPlausibleFileSize)
            .maxOrNull()
    }
}

fun StreamItem.isResolverDependent(): Boolean =
    isDirectDebridStream || needsLocalDebridResolve
