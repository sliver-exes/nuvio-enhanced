package com.nuvio.app.features.downloads

import com.nuvio.app.features.streams.DOWNLOADED_ADDON_ID
import com.nuvio.app.features.streams.StreamBehaviorHints
import com.nuvio.app.features.streams.StreamItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** A stream on the sources list that was downloaded, and the stream that plays its local file instead. */
internal class DownloadedStreamHit(val download: DownloadItem, val localStream: StreamItem)

/**
 * The finished downloads of one title slot, matched against the streams the addons list.
 * Matching is in memory over the few downloads of that slot; an empty index answers at once.
 */
internal class DownloadedStreamIndex(private val entries: List<Entry>) {
    internal class Entry(val item: DownloadItem, val localStream: StreamItem)

    fun match(stream: StreamItem): DownloadedStreamHit? {
        if (entries.isEmpty() || stream.addonId == DOWNLOADED_ADDON_ID) return null
        val hit = entries.firstOrNull { it.item.matchesStream(stream) } ?: return null
        return DownloadedStreamHit(hit.item, hit.localStream)
    }

    companion object {
        val Empty = DownloadedStreamIndex(emptyList())
    }
}

/** Whether this download is the file [stream] would stream: same infohash and file, or the same link. */
internal fun DownloadItem.matchesStream(stream: StreamItem): Boolean {
    val source = torrent
    if (source != null) {
        val hash = stream.p2pInfoHash ?: return false
        if (!source.infoHash.equals(hash, ignoreCase = true)) return false
        val streamIdx = stream.p2pFileIdx
        return source.fileIdx == null || streamIdx == null || source.fileIdx == streamIdx
    }
    val streamUrl = normalizeStreamUrl(stream.playableDirectUrl) ?: return false
    return normalizeStreamUrl(sourceUrl) == streamUrl
}

/** Lowercases scheme and host, drops default ports, the fragment and a trailing slash; the query stays. */
internal fun normalizeStreamUrl(raw: String?): String? {
    val trimmed = raw?.trim()?.substringBefore('#')?.takeIf { it.isNotEmpty() } ?: return null
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return trimmed
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    val rest = trimmed.substring(schemeEnd + 3)
    val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
    var authority = rest.substring(0, authorityEnd).lowercase()
    if ((scheme == "http" && authority.endsWith(":80")) || (scheme == "https" && authority.endsWith(":443"))) {
        authority = authority.substringBeforeLast(':')
    }
    val tail = rest.substring(authorityEnd)
    val path = tail.substringBefore('?')
    val query = tail.substring(path.length)
    return "$scheme://$authority${path.trimEnd('/')}$query"
}

/** The slot's downloads: this video's own, then the movie or episode they are filed under. */
internal fun List<DownloadItem>.forSlot(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
): List<DownloadItem> {
    val vid = videoId?.trim().orEmpty()
    val parent = parentMetaId.trim()
    return filter {
        (vid.isNotBlank() && it.videoId == vid) ||
            (it.parentMetaId == parent && it.seasonNumber == seasonNumber && it.episodeNumber == episodeNumber)
    }
}

internal fun DownloadItem.toLocalStream(localUri: String, type: String, providerLabel: String): StreamItem {
    val streamSubtitle = streamSubtitle ?: providerName.takeIf { it.isNotBlank() }
    return StreamItem(
        name = streamTitle.ifBlank { displayTitle() },
        title = episodeTitle ?: title,
        description = streamSubtitle,
        url = localUri,
        // StreamDestination forwards this name to the player as its provider label.
        addonName = providerLabel,
        addonId = DOWNLOADED_ADDON_ID,
        streamType = type,
        behaviorHints = StreamBehaviorHints(
            videoSize = totalBytes?.takeIf { it > 0L } ?: downloadedBytes,
        ),
        externalSubtitles = DownloadSubtitles.localSubtitles(localUri),
    )
}

/**
 * The index for one title slot. It re-emits only when a record of the slot changes in a way that matters
 * (added, finished, moved or removed), not on progress ticks, and the file checks run off the main thread.
 */
internal fun downloadedStreamIndexFlow(
    parentMetaId: String,
    seasonNumber: Int?,
    episodeNumber: Int?,
    videoId: String?,
    type: String,
    providerLabel: String,
): Flow<DownloadedStreamIndex> {
    return DownloadsRepository.uiState
        .onStart { DownloadsRepository.ensureLoadedOffMain() }
        .map { state ->
            state.items.forSlot(parentMetaId, seasonNumber, episodeNumber, videoId)
                .filter { it.status == DownloadStatus.Completed }
        }
        .distinctUntilChanged { a, b ->
            a.size == b.size && a.indices.all {
                a[it].id == b[it].id && a[it].localFileUri == b[it].localFileUri && a[it].sourceUrl == b[it].sourceUrl
            }
        }
        .map { done ->
            if (done.isEmpty()) {
                DownloadedStreamIndex.Empty
            } else {
                DownloadedStreamIndex(
                    done.mapNotNull { item ->
                        val uri = DownloadsPlatformDownloader.resolveLocalFileUri(item.localFileUri, item.fileName)
                            ?: return@mapNotNull null
                        DownloadedStreamIndex.Entry(item, item.toLocalStream(uri, type, providerLabel))
                    },
                )
            }
        }
        .flowOn(Dispatchers.IO)
}
