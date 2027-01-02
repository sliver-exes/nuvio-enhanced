package com.nuvio.app.features.browser

import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadItem
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.downloads.ResolvedArtwork
import com.nuvio.app.features.downloads.UrlDownloadArtwork
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.rclone.RcloneArt
import com.nuvio.app.features.streams.StreamLaunch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The title a web page was opened from (fork:poster). A stream's web link opens the browser from a title's stream
 * list; what the page later hands over (a zip, a video) is a file of that title, so its download carries the title's
 * pictures from the first frame. The browser never changes this; it only carries it to the download.
 */
internal data class WebTitleContext(
    val metaId: String,
    val metaType: String,
    val title: String,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeThumbnail: String? = null,
) {
    fun artwork() = UrlDownloadArtwork(poster, background, logo, episodeThumbnail)

    val hasArtwork: Boolean get() = !artwork().isEmpty
}

/**
 * One-shot hand-over between the stream screens and the app's link router (whose signature is upstream's): a stream
 * screen offers the title right before it opens a stream's web link, the router takes it in the same call.
 */
internal object ForkWebTitle {
    private var offered: WebTitleContext? = null

    fun offer(context: WebTitleContext?) {
        offered = context
    }

    /** The offered title, once; the next call gets null again. */
    fun take(): WebTitleContext? = offered.also { offered = null }
}

/**
 * Artwork for a download started from a web page. With a title context the record is queued with its pictures, and
 * a context that had none (the addon sent no poster) is filled in from the title's details afterwards. With no
 * context (the standalone browser) the file name is parsed for a title and year and looked up like a cloud file,
 * after the download is queued: the poster shows while the file is still coming down.
 */
internal object BrowserDownloadArtwork {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Title and year from a release-style file name, looked up online: the poster, or null. Test seam. */
    internal var nameLookup: suspend (fileName: String) -> String? = { name ->
        RcloneArt.lookup(remote = "", path = name, name = name)?.posterUrl?.takeIf { it.isNotBlank() }
    }

    /** The details of a title by id. Test seam. */
    internal var metaLookup: suspend (type: String, id: String) -> ResolvedArtwork? = { type, id ->
        val meta = MetaDetailsRepository.peek(type, id) ?: MetaDetailsRepository.fetch(type, id)
        meta?.let { ResolvedArtwork(it.poster?.takeIf(String::isNotBlank), it.background?.takeIf(String::isNotBlank), null) }
    }

    /** The artwork to add to a queued download: from the context's title when it has an id, else from [fileName]. Null when none found. */
    suspend fun resolve(fileName: String?, context: WebTitleContext?): ResolvedArtwork? {
        if (context != null && context.metaId.isNotBlank()) {
            val found = try {
                metaLookup(context.metaType, context.metaId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (found != null) return found
        }
        val name = fileName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val poster = try {
            nameLookup(name)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        return poster?.let { ResolvedArtwork(poster = it, background = null, episodeThumbnail = null) }
    }

    /**
     * Queues [url] with the context's pictures and, when the record still has no poster, looks one up in the
     * background. [enqueue], [findItem] and [apply] are the repository's; a test passes its own.
     */
    fun start(
        url: String,
        headers: Map<String, String>,
        fileName: String?,
        context: WebTitleContext?,
        enqueue: (String, Map<String, String>, String?, UrlDownloadArtwork?) -> DownloadEnqueueResult = DownloadsRepository::enqueueFromUrl,
        findItem: (String) -> DownloadItem? = { source -> DownloadsRepository.uiState.value.items.firstOrNull { it.sourceUrl == source.trim() } },
        apply: (String, ResolvedArtwork) -> Unit = DownloadsRepository::setArtwork,
        lookupScope: CoroutineScope = scope,
    ): DownloadEnqueueResult {
        val result = enqueue(url, headers, fileName, context?.artwork())
        if (!result.isSuccess) return result
        val queued = findItem(url) ?: return result
        if (!queued.poster.isNullOrBlank()) return result
        lookupScope.launch {
            resolve(fileName ?: queued.streamTitle, context)?.let { apply(queued.id, it) }
        }
        return result
    }
}

/** The title a stream list was opened for; [videoId] and [logo] are the screen's resolved ones. Null without a title id. */
internal fun StreamLaunch.webTitle(videoId: String, logo: String?): WebTitleContext? {
    val id = parentMetaId?.takeIf { it.isNotBlank() } ?: videoId.takeIf { it.isNotBlank() } ?: return null
    return WebTitleContext(
        metaId = id, metaType = parentMetaType ?: type, title = title,
        poster = poster, background = background, logo = logo ?: this.logo,
        season = seasonNumber, episode = episodeNumber, episodeThumbnail = episodeThumbnail,
    )
}

/** The title the player was opened for (a source switched to a web link from inside the player). */
internal fun PlayerLaunch.webTitle(): WebTitleContext? {
    val id = parentMetaId.takeIf { it.isNotBlank() } ?: return null
    return WebTitleContext(
        metaId = id, metaType = parentMetaType.ifBlank { contentType ?: "movie" }, title = title,
        poster = poster, background = background, logo = logo,
        season = seasonNumber, episode = episodeNumber, episodeThumbnail = episodeThumbnail,
    )
}
