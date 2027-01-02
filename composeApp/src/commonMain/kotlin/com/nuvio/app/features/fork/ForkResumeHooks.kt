package com.nuvio.app.features.fork

import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.isDownloadableDirectUrl
import com.nuvio.app.features.downloads.pickReresolved
import com.nuvio.app.features.player.PlayerStreamsRepository
import com.nuvio.app.features.streams.StreamItem

/** fork:resume — looks up the current link of a download whose link expired. */
internal object ForkResumeHooks {
    private const val SOURCES_TIMEOUT_MS = 20_000L

    /**
     * Asks the addons for the video's streams again and returns the one that is [item]'s source with a link that can be
     * downloaded (a debrid stream is resolved to its direct link). Null when the source is gone or cannot be resolved.
     */
    suspend fun freshStream(item: DownloadItem): StreamItem? {
        val streams = PlayerStreamsRepository.awaitEpisodeStreams(
            type = item.contentType,
            videoId = item.videoId,
            season = item.seasonNumber,
            episode = item.episodeNumber,
            parentMetaId = item.parentMetaId,
            timeoutMs = SOURCES_TIMEOUT_MS,
        )
        val stream = pickReresolved(item, streams) ?: return null
        if (isDownloadableDirectUrl(stream.playableDirectUrl)) return stream
        if (!DirectDebridPlaybackResolver.shouldResolveToPlayableStream(stream)) return null
        val result = DirectDebridPlaybackResolver.resolveToPlayableStream(
            stream = stream,
            season = item.seasonNumber,
            episode = item.episodeNumber,
        )
        return (result as? DirectDebridPlayableResult.Success)?.stream
            ?.takeIf { isDownloadableDirectUrl(it.playableDirectUrl) }
    }
}
