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
     * Picks the stream of another episode that best matches [reference], the one the user chose:
     * the same addon first, then the same resolution (else the closest), then the most similar
     * release (group, quality, encode, name) and size. Torrents are the last resort, as in [selectForBatch].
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

    private fun matching(reference: StreamItem, eligible: List<StreamItem>): StreamSelectionResult? {
        val candidates = eligible.mapIndexed { index, stream ->
            Candidate(index, stream, DebridStreamMetadata.facts(stream, DebridStreamPreferences()), sizeBytes(stream))
        }
        if (candidates.isEmpty()) return null
        val ref = Candidate(-1, reference, DebridStreamMetadata.facts(reference, DebridStreamPreferences()), sizeBytes(reference))
        val sameAddon = candidates.filter { it.stream.addonId == reference.addonId }.ifEmpty { candidates }
        val refResolution = ref.resolution
        val byResolution = if (refResolution > 0) {
            val known = sameAddon.filter { it.resolution > 0 }
            val bestDistance = known.minOfOrNull { kotlin.math.abs(it.resolution - refResolution) }
            if (bestDistance == null) {
                sameAddon
            } else {
                // equally close: the higher resolution wins
                val closest = known.filter { kotlin.math.abs(it.resolution - refResolution) == bestDistance }
                val top = closest.maxOf { it.resolution }
                closest.filter { it.resolution == top }
            }
        } else {
            sameAddon
        }
        val best = byResolution.maxWithOrNull(
            compareBy<Candidate> { releaseSimilarity(ref, it) }
                .thenBy { -sizeDistance(ref.size, it.size) }
                .thenBy { -it.index },
        ) ?: return null
        return StreamSelectionResult(stream = best.stream, facts = best.facts, sizeBytes = best.size)
    }

    private fun releaseSimilarity(ref: Candidate, other: Candidate): Double {
        var score = 0.0
        if (ref.facts.releaseGroup.isNotBlank() && ref.facts.releaseGroup.equals(other.facts.releaseGroup, ignoreCase = true)) score += 4.0
        if (ref.facts.quality == other.facts.quality) score += 2.0
        if (ref.facts.encode == other.facts.encode) score += 1.0
        val a = releaseTokens(ref.stream)
        val b = releaseTokens(other.stream)
        if (a.isNotEmpty() && b.isNotEmpty()) score += a.intersect(b).size.toDouble() / a.union(b).size
        return score
    }

    /** Words of the release name without episode markers, which differ between episodes by design. */
    private fun releaseTokens(stream: StreamItem): Set<String> =
        listOfNotNull(stream.behaviorHints.filename, stream.name, stream.title, stream.description)
            .joinToString(" ")
            .lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() && !episodeMarker.matches(it) }
            .toSet()

    private val episodeMarker = Regex("""s\d+e\d+|\d+x\d+|e\d+|\d{1,4}""")

    /** Zero for equal sizes; an unknown size is the farthest. */
    private fun sizeDistance(a: Long?, b: Long?): Double =
        if (a == null || b == null || a <= 0L || b <= 0L) Double.MAX_VALUE
        else kotlin.math.abs(kotlin.math.ln(a.toDouble() / b.toDouble()))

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
}

fun StreamItem.isResolverDependent(): Boolean =
    isDirectDebridStream || needsLocalDebridResolve
