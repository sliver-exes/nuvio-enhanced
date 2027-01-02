package com.nuvio.app.features.downloads

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.library.BROWSER_DOWNLOAD_ID_PREFIX
import com.nuvio.app.features.rclone.RcloneItemRef
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The artwork found for a download after it was queued. */
internal class ResolvedArtwork(
    val poster: String?,
    val background: String?,
    val episodeThumbnail: String?,
    /** The real title a file name matched (fork:hotfix451); null for artwork that came from a title id. */
    val link: NameLink? = null,
)

/** A catalogue title a download's file name matched: its id (IMDb), type ("movie" or "series") and name. */
internal class NameLink(val metaId: String, val metaType: String, val title: String)

/**
 * A download is queued with the artwork of the page it was started from. When that page had none (its addon sends no
 * poster, the film came from Search under another catalogue), the record keeps no artwork and nothing fills it in
 * later. This looks the title up by its id once the download is queued or finished, and gives the record the poster,
 * background and episode image that the title's details carry. Only artwork: no other field of a download is touched.
 * One lookup at a time, off the main thread, each download tried once per launch (again later when a lookup failed
 * for lack of network). Downloads from the browser and from rclone have no catalogue title and are skipped; a
 * video frame (see thumbs) stands in for them.
 */
internal object DownloadArtworkBackfill {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tried = HashSet<String>()
    private var job: Job? = null

    // fork:hotfix451: records whose title page was asked and held no artwork; the file name is tried for them (ForkNameArtwork).
    private val noArtwork = HashSet<String>()
    private val noArtworkLock = SynchronizedObject()

    fun hasNoCatalogueArtwork(downloadId: String): Boolean = synchronized(noArtworkLock) { downloadId in noArtwork }

    fun needsArtwork(item: DownloadItem): Boolean =
        item.poster.isNullOrBlank() && item.background.isNullOrBlank() && item.episodeThumbnail.isNullOrBlank() &&
            item.parentMetaId.isNotBlank() &&
            !item.parentMetaId.startsWith(BROWSER_DOWNLOAD_ID_PREFIX) &&
            !RcloneItemRef.isRcloneId(item.parentMetaId)

    /** The artwork [meta] holds for [item]; null when it holds none. */
    fun artworkOf(item: DownloadItem, meta: MetaDetails?): ResolvedArtwork? {
        if (meta == null) return null
        val episodeImage = if (item.isEpisode) {
            meta.videos.firstOrNull { it.season == item.seasonNumber && it.episode == item.episodeNumber }?.thumbnail
        } else {
            null
        }
        val found = ResolvedArtwork(
            poster = meta.poster?.takeIf { it.isNotBlank() },
            background = meta.background?.takeIf { it.isNotBlank() },
            episodeThumbnail = episodeImage?.takeIf { it.isNotBlank() },
        )
        return found.takeIf { it.poster != null || it.background != null || it.episodeThumbnail != null }
    }

    /** [item] with the artwork it lacks taken from [art]; what it already has stays. */
    fun merge(item: DownloadItem, art: ResolvedArtwork): DownloadItem = item.copy(
        poster = item.poster?.takeIf { it.isNotBlank() } ?: art.poster,
        background = item.background?.takeIf { it.isNotBlank() } ?: art.background,
        episodeThumbnail = item.episodeThumbnail?.takeIf { it.isNotBlank() } ?: art.episodeThumbnail,
        linkedMetaId = item.linkedMetaId ?: art.link?.metaId, // fork:hotfix451
        linkedMetaType = item.linkedMetaType ?: art.link?.metaType,
        linkedTitle = item.linkedTitle ?: art.link?.title,
    )

    /**
     * Looks up the artwork of every download in [items] that has none and reports what it finds through [apply].
     * Returns when the last lookup is done. [lookup] gets the meta type and id; it throws when it cannot ask
     * (no network), and returns null when the title is unknown.
     */
    suspend fun resolve(
        items: List<DownloadItem>,
        lookup: suspend (type: String, id: String) -> MetaDetails?,
        apply: (downloadId: String, artwork: ResolvedArtwork) -> Unit,
        tried: MutableSet<String> = HashSet(),
    ) {
        val pending = items.filter { needsArtwork(it) && tried.add(it.id) }
        // One lookup per title, whatever its episodes: the details of the show hold every episode image.
        val metas = HashMap<String, MetaDetails?>()
        for (item in pending) {
            val key = "${item.parentMetaType}:${item.parentMetaId}"
            val meta = if (key in metas) {
                metas[key]
            } else {
                try {
                    lookup(item.parentMetaType, item.parentMetaId).also { metas[key] = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    tried.remove(item.id)
                    continue
                }
            }
            val found = artworkOf(item, meta)
            if (found != null) apply(item.id, found) else synchronized(noArtworkLock) { noArtwork += item.id } // fork:hotfix451
        }
    }

    /** Starts [resolve] over the app's details repository unless one is running; [apply] is called off the main thread. */
    fun schedule(items: List<DownloadItem>, apply: (String, ResolvedArtwork) -> Unit, done: () -> Unit = {}) {
        if (job?.isActive == true) return
        if (items.none { needsArtwork(it) && it.id !in tried }) return
        job = scope.launch {
            resolve(
                items = items,
                lookup = { type, id -> MetaDetailsRepository.peek(type, id) ?: MetaDetailsRepository.fetch(type, id) },
                apply = apply,
                tried = tried,
            )
            done() // fork:hotfix451
        }
    }
}
