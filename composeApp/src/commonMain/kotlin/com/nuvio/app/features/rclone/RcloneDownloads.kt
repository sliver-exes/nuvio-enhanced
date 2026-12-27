package com.nuvio.app.features.rclone

import com.nuvio.app.features.archive.isVideoFileName
import com.nuvio.app.features.archive.pick.ArchivePeekFlow
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.streams.RCLONE_ADDON_ID
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.rclone_download_unavailable
import org.jetbrains.compose.resources.getString

/** A cloud download's address as it is right now: the read-only server's port and password change between starts. */
internal class RcloneDownloadSource(val url: String, val headers: Map<String, String>, val subtitles: List<StreamSubtitle>)

/**
 * Downloading a cloud file into Downloaded: the existing downloader reads the file from the local read-only serve URL,
 * together with its same-name subtitles (they come with the stream). The queue, the free-space check, pause and resume
 * are the downloader's own; this object only keeps the source address valid, because it is only good while the serve
 * runs.
 */
internal object RcloneDownloads {
    /** How long one progress tick keeps the engine from its idle stop. */
    const val ENGINE_HOLD_MS = 2 * 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Called on every progress tick of a cloud download, so the engine's idle shutdown never cuts an active transfer.
     */
    fun keepEngineAlive() = RcloneLibrary.holdEngine(ENGINE_HOLD_MS)

    fun isCloudDownload(item: DownloadItem): Boolean = item.providerAddonId == RCLONE_ADDON_ID

    /** The decoded path of a serve URL such as "http://127.0.0.1:41873/Movies/A%20B.mkv"; null when it has none. */
    fun urlPath(url: String): String? {
        val afterScheme = url.substringAfter("://", "")
        if (afterScheme.isEmpty()) return null
        val rawPath = afterScheme.substringAfter('/', "").substringBefore('?').substringBefore('#')
        return percentDecode(rawPath).takeIf { it.isNotEmpty() }
    }

    /** UTF-8 percent decoding, the inverse of [RclonePaths.encodeUrlPath]. */
    fun percentDecode(text: String): String {
        val out = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 <= text.lastIndex) {
                val high = text[i + 1].digitToIntOrNull(16)
                val low = text[i + 2].digitToIntOrNull(16)
                if (high != null && low != null) {
                    out.add((high * 16 + low).toByte())
                    i += 3
                    continue
                }
            }
            // A literal character; a surrogate pair is kept together so it encodes as one code point.
            val width = if (c.isHighSurrogate() && i < text.lastIndex) 2 else 1
            out.addAll(text.substring(i, i + width).encodeToByteArray().toList())
            i += width
        }
        return out.toByteArray().decodeToString()
    }

    /** The remote a stream's second line ("remote:path · badges · size", see [RcloneStreamMatcher.detail]) names. */
    fun remoteOf(streamSubtitle: String?, remotes: Collection<String>): String? {
        val line = streamSubtitle ?: return null
        return remotes.filter { line.startsWith("$it:") }.maxByOrNull { it.length }
    }

    /** The current address of a queued cloud download, or null when rclone cannot serve it (not connected, remote gone). */
    suspend fun freshSource(item: DownloadItem): RcloneDownloadSource? {
        val remote = remoteOf(item.streamSubtitle, RcloneLibrary.activeRemotes.value) ?: return null
        val path = urlPath(item.sourceUrl) ?: return null
        val names = try {
            RcloneIndexing.subtitleNames(remote, RclonePaths.parent(path), RclonePaths.name(path).substringBeforeLast('.'))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val playback = RcloneLibrary.playback(remote, path, names) ?: return null
        return RcloneDownloadSource(playback.url, playback.headers, playback.subtitles)
    }

    /**
     * What the Downloaded entry of [hit] is called and grouped under: a movie by its file's id, an episode under its
     * series (the matched title's id, else the parsed show title) so the episodes of one show sit together.
     */
    internal class Target(
        val contentType: String,
        val parentMetaId: String,
        val videoId: String,
        val title: String,
        val season: Int?,
        val episode: Int?,
    )

    fun targetFor(hit: IndexHit): Target {
        val ref = RcloneItemRef(hit.remote, hit.path).encode()
        val episode = hit.episode
        val identity = RcloneTracking.identityOf(hit.matchId, episode)
        val title = hit.title?.trim()?.takeIf { it.isNotEmpty() } ?: hit.name.substringBeforeLast('.')
        if (episode == null) {
            // The video id is the cloud id the offline badge and the title page's Downloaded group look for.
            return Target("movie", identity?.catalogId ?: ref, RclonePaths.videoId(hit.remote, hit.path), title, null, null)
        }
        val season = hit.season ?: 1
        val show = identity?.catalogId ?: ("cloud-show:" + RcloneNameParser.normalizeTitle(title))
        return Target("series", show, RclonePaths.videoId(hit.remote, hit.path), title, season, episode)
    }

    /** Queues [hit] (and the subtitles beside it) in the downloader. Null when rclone cannot serve the file. */
    suspend fun enqueue(listed: IndexHit): DownloadEnqueueResult? {
        // The folder's type hint reads the name the way the browser did: a Series folder's "05 Title" is episode 5.
        val hit = RcloneHints.adjustFor(listed, RcloneBrowsePrefs.state.value.hintsOf(listed.remote))
        val stream = RcloneStreamSource.groupForFile(RcloneItemRef(hit.remote, hit.path), "movie")
            ?.streams?.firstOrNull() ?: return null
        val target = targetFor(hit)
        val poster = RcloneArt.cached(hit.path, hit.name)?.posterUrl
        // A cloud file that is an archive is read by its bytes; only the wanted entry is fetched.
        // A file named like a video is never probed: each probe is an rclone request under the 12 tps limit.
        val archivePick = if (isVideoFileName(hit.name)) {
            null
        } else {
            ArchivePeekFlow.resolve(
                url = stream.playableDirectUrl,
                headers = stream.behaviorHints.proxyHeaders?.request.orEmpty(),
                wantedSeason = target.season,
                wantedEpisode = target.episode,
                interactive = false,
            )?.firstOrNull()
        }
        return DownloadsRepository.enqueueFromStream(
            contentType = target.contentType,
            videoId = target.videoId,
            parentMetaId = target.parentMetaId,
            parentMetaType = target.contentType,
            title = target.title,
            logo = null,
            poster = poster,
            background = null,
            seasonNumber = target.season,
            episodeNumber = target.episode,
            episodeTitle = null,
            episodeThumbnail = null,
            stream = stream,
            archivePick = archivePick,
        )
    }

    /** The row action: queue the file and say what happened. */
    fun enqueueWithToast(hit: IndexHit) {
        scope.launch {
            val message = try {
                enqueue(hit)?.toastMessage() ?: getString(Res.string.rclone_download_unavailable)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                getString(Res.string.rclone_download_unavailable)
            }
            NuvioToastController.show(message)
        }
    }
}
