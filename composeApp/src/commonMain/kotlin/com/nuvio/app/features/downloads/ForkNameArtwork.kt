package com.nuvio.app.features.downloads

import com.nuvio.app.features.library.BROWSER_DOWNLOAD_ID_PREFIX
import com.nuvio.app.features.rclone.RcloneArt
import com.nuvio.app.features.rclone.RcloneItemRef
import com.nuvio.app.features.rclone.RcloneLookupNames
import com.nuvio.app.features.rclone.RcloneMatcher
import com.nuvio.app.features.rclone.RcloneNameParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A poster for a download from its file name (fork:downloads:name-artwork, issue 450 item 26). The name is parsed
 * by the cloud index's parser (title and year, SxxEyy -> show and episode, quality/codec/group tags dropped) and
 * looked up by the cloud index's lookup ([RcloneArt.lookup]: TMDB, AniList, or the installed addons; cached on disk,
 * a miss is remembered). Nothing here is a new lookup. The match must clear the cloud matcher's threshold, and a
 * name that says nothing about a title (no year, no episode, no release tags) is never searched, so a weak match
 * gives no poster and the video frame stays (see thumbs) rather than a wrong picture.
 */
internal object ForkNameArtwork {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tried = HashSet<String>()
    private var job: Job? = null

    /** Pause between two backfill lookups: one at a time, and never a burst at launch. */
    internal var gapMs: Long = 400L

    /** Test seam: the lookup the backfill uses. The app uses [posterFor]. */
    internal var lookup: suspend (fileName: String) -> String? = { name -> posterFor(name) }

    /** Test seam: the catalogue title a name matched (id, type, name). The app uses [linkFor]. */
    internal var linkLookup: suspend (fileName: String) -> NameLink? = { name -> linkFor(name) }

    /**
     * The catalogue title [fileName] matched, or null: same lookup and threshold as [posterFor] (answered from the
     * lookup's cache once the poster was found), and only a title with an IMDb id, which the addons are asked by.
     */
    suspend fun linkFor(fileName: String): NameLink? {
        val name = fileName.trim().takeIf { it.isNotEmpty() } ?: return null
        if (!isSearchable(name)) return null
        val info = RcloneArt.lookup(remote = "", path = name, name = name) ?: return null
        val imdb = info.imdb?.takeIf { it.startsWith("tt") } ?: return null
        return NameLink(imdb, if (info.media == com.nuvio.app.features.rclone.ArtMedia.Movie) "movie" else "series", info.title)
    }

    /**
     * The poster for a release-style [fileName], or null: a name that is not title-like, a title the services do not
     * know, or a match below the cloud matcher's threshold. Network only through the cloud lookup.
     */
    suspend fun posterFor(fileName: String): String? {
        val name = fileName.trim().takeIf { it.isNotEmpty() } ?: return null
        if (!isSearchable(name)) return null
        return RcloneArt.lookup(remote = "", path = name, name = name)?.posterUrl?.takeIf { it.isNotBlank() }
    }

    /** True when [fileName] parses to a title with a year, an episode or release tags; plain names are left to the frame. */
    fun isSearchable(fileName: String): Boolean {
        val parsed = RcloneNameParser.parse(fileName)
        val query = RcloneLookupNames.query(fileName, parsed)
        if (RcloneLookupNames.isWeak(query.title)) return false
        return RcloneMatcher.isTitleLike(parsed, query) || isPlainTitle(query.title) // fork:hotfix451
    }

    private val titleStopWords = setOf("a", "an", "and", "at", "for", "in", "of", "on", "or", "the", "to", "vs", "with")

    /**
     * A name with no year, episode or release tag that still reads as a film title: three or more words, letters only,
     * each one capitalised (or a small joining word: "Kingdom Of The Planet Of The Apes"). The lookup's title-only
     * threshold then wants a near-exact title, so a wrong poster is not picked; "Holiday video", "Lecture 04" and
     * "IMG_0042" stay with the frame.
     */
    private fun isPlainTitle(title: String): Boolean {
        val words = title.trim().split(' ').filter { it.isNotEmpty() }
        if (words.size < 3) return false
        return words.all { word ->
            word.all { it.isLetter() || it == '\'' || it == ':' } &&
                (word.lowercase() in titleStopWords || word.first().isUpperCase())
        }
    }

    /** The name a record's poster is looked up by: the file name the link or the cloud gave, else the title. */
    fun nameOf(item: DownloadItem): String? =
        item.streamTitle.takeIf { it.isNotBlank() } ?: item.title.takeIf { it.isNotBlank() }

    /**
     * A download the catalogue backfill cannot serve (a link, a cloud file, or no title id) that has no artwork at all.
     * Torrents and catalogue titles keep their own id-based path ([DownloadArtworkBackfill]).
     */
    /** A direct-link record not yet tied to the title its name matched (fork:hotfix451). */
    fun needsLink(item: DownloadItem): Boolean =
        item.parentMetaId.startsWith(BROWSER_DOWNLOAD_ID_PREFIX) && item.linkedMetaId.isNullOrBlank() && nameOf(item) != null

    fun needsName(item: DownloadItem): Boolean =
        item.poster.isNullOrBlank() && item.background.isNullOrBlank() && item.episodeThumbnail.isNullOrBlank() &&
            (item.parentMetaId.isBlank() || item.parentMetaId.startsWith(BROWSER_DOWNLOAD_ID_PREFIX) || RcloneItemRef.isRcloneId(item.parentMetaId) ||
                DownloadArtworkBackfill.hasNoCatalogueArtwork(item.id)) && // fork:hotfix451: a catalogue record whose title page has no artwork
            nameOf(item) != null

    /**
     * Looks up the poster of every record in [items] that needs one, one at a time with [gap] ms between two, and
     * reports each found poster through [apply]. Records of the same release name share one lookup. A lookup that
     * throws (no network) is tried again at a later call; a name that found nothing is not asked again this launch.
     */
    suspend fun resolve(
        items: List<DownloadItem>,
        lookup: suspend (String) -> String?,
        apply: (downloadId: String, artwork: ResolvedArtwork) -> Unit,
        tried: MutableSet<String> = HashSet(),
        gap: Long = 0L,
        link: suspend (String) -> NameLink? = { null },
    ) {
        val pending = items.filter { (needsName(it) || needsLink(it)) && tried.add(it.id) }
        val byName = HashMap<String, Pair<String?, NameLink?>>()
        var first = true
        for (item in pending) {
            val name = nameOf(item) ?: continue
            val key = RcloneNameParser.normalizeTitle(name)
            val (poster, found) = if (key in byName) {
                byName.getValue(key)
            } else {
                if (!first && gap > 0) delay(gap)
                first = false
                try {
                    val p = lookup(name)
                    (p to if (p != null) link(name) else null).also { byName[key] = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    tried.remove(item.id)
                    continue
                }
            }
            val art = poster.takeIf { needsName(item) }
            val tie = found.takeIf { needsLink(item) }
            if (art != null || tie != null) apply(item.id, ResolvedArtwork(poster = art, background = null, episodeThumbnail = null, link = tie))
        }
    }

    /** Starts [resolve] unless one is running; [apply] is called off the main thread. */
    fun schedule(items: List<DownloadItem>, apply: (String, ResolvedArtwork) -> Unit) {
        if (job?.isActive == true) {
            later = items to apply // fork:hotfix451: a record that completes while a pass runs is not left until the next launch
            return
        }
        if (items.none { (needsName(it) || needsLink(it)) && it.id !in tried }) return
        job = scope.launch {
            resolve(items, lookup, apply, tried, gapMs, linkLookup)
            while (true) {
                val (next, nextApply) = later ?: break
                later = null
                resolve(next, lookup, nextApply, tried, gapMs, linkLookup)
            }
        }
    }

    private var later: Pair<List<DownloadItem>, (String, ResolvedArtwork) -> Unit>? = null
}
