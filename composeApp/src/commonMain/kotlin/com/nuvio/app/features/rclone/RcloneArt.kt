package com.nuvio.app.features.rclone

import androidx.compose.ui.graphics.ImageBitmap
import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.AppFileCache
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.downloads.DownloadNetworkGuard
import com.nuvio.app.features.library.LibraryClock
import com.nuvio.app.features.player.seekpreview.openSeekPreviewFrameSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.decodeToImageBitmap

/** One visible video row: where it is and what its folder listing holds (sidecar art and .nfo names). */
internal class ArtRequest(
    val remote: String,
    val folder: String,
    val video: RcloneVideo,
    val listing: RcloneFolder,
) {
    val path: String get() = RclonePaths.join(folder, video.name)
}

internal enum class ArtSource { None, Sidecar, Online, Thumbnail }

internal class RcloneArtInfo(
    /** "Title (Year)" of the matched title, or null when nothing was matched. */
    val title: String?,
    val posterUrl: String?,
    val image: ImageBitmap?,
    val source: ArtSource,
) {
    val matched: Boolean get() = title != null

    companion object {
        val None = RcloneArtInfo(null, null, null, ArtSource.None)
    }
}

@Serializable
private data class StoredMatch(
    val source: String,
    val id: String,
    val media: String,
    val title: String,
    val year: Int? = null,
    val posterUrl: String? = null,
    val imdb: String? = null,
    val manual: Boolean = false,
) {
    fun candidate() = ArtCandidate(
        source = source,
        id = id,
        media = runCatching { ArtMedia.valueOf(media) }.getOrDefault(ArtMedia.Movie),
        title = title,
        altTitles = emptyList(),
        year = year,
        posterUrl = posterUrl,
    )

    val display: String get() = if (year != null) "$title ($year)" else title
}

@Serializable
private data class ArtStateFile(
    /** Matches by title key: each title is looked up once, ever. */
    val matches: Map<String, StoredMatch> = emptyMap(),
    /** Title keys that were looked up and did not match; they get a thumbnail instead. */
    val misses: List<String> = emptyList(),
    /** Corrections: "f|remote|path" for one file, "d|remote|folder" for a folder and what is below it. */
    val overrides: Map<String, StoredMatch> = emptyMap(),
)

private const val NO_INFO = "none"

/**
 * Artwork for the rows of the rclone browser. In order: a correction by the user, sidecar art in the folders,
 * a cached or fresh online match for title-like names, and for everything else a thumbnail frame. It runs only for
 * rows on screen (the caller's coroutine is cancelled when a row scrolls off), through the local read-only server,
 * and the lookups and frame grabs are limited to a few at a time.
 */
internal object RcloneArt {
    private val log = Logger.withTag("RcloneArt")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { ignoreUnknownKeys = true }
    private const val STATE_FILE = "art-state.json"
    private const val DEBOUNCE_MS = 400L
    private const val LOOKUP_PARALLEL = 3
    private const val MAX_IMAGE_BYTES = 4 * 1024 * 1024
    private const val MAX_NFO_BYTES = 256 * 1024
    private const val MEMORY_BITMAPS = 80

    private val textStore = object : RcloneTextStore {
        override fun read(path: String): String? = AppFileCache.read(path)
        override fun write(path: String, text: String) = AppFileCache.write(path, text)
    }
    private val disk = RcloneArtDiskCache(textStore, { LibraryClock.nowEpochMs() })

    private val stateLock = Mutex()
    private val fetchLock = Mutex()
    private val parentLock = Mutex()
    private val lookupGate = Semaphore(LOOKUP_PARALLEL)
    private val thumbGate = Semaphore(RcloneThumbPlan.MAX_PARALLEL)

    private var loaded = false
    private var data = ArtStateFile()
    private val parentListings = HashMap<String, RcloneFolder?>()
    private val bitmaps = LinkedHashMap<String, ImageBitmap>()
    private val failedImages = HashSet<String>()
    private val indexed = HashSet<String>()
    private val forced = HashSet<String>()
    private var saveQueued = false

    private val _version = MutableStateFlow(0)

    /** Changes whenever a match or correction does, so visible rows ask again. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private val _fixTarget = MutableStateFlow<ArtRequest?>(null)

    /** The file the "Not this?" dialog is open for. */
    val fixTarget: StateFlow<ArtRequest?> = _fixTarget.asStateFlow()

    fun openFix(request: ArtRequest) {
        _fixTarget.value = request
    }

    fun closeFix() {
        _fixTarget.value = null
    }

    /** "Look up info": the next resolve of this file searches online even if the name is not title-like or the setting is off. */
    suspend fun requestLookup(request: ArtRequest) {
        ensureLoaded()
        stateLock.withLock {
            forced += request.remote + "|" + request.path
        }
        _version.update { it + 1 }
    }

    suspend fun resolve(request: ArtRequest): RcloneArtInfo {
        ensureLoaded()
        val path = request.path
        val id = request.remote + "|" + path
        val force = stateLock.withLock { id in forced }
        val parsed = RcloneNameParser.parse(request.video.name)
        val base = RcloneLookupNames.query(path, parsed)

        stateLock.withLock { overrideFor(request.remote, path) }?.let { fix ->
            if (fix.source != NO_INFO) {
                noteIndex(request, base, fix)
                return online(fix)
            }
            return thumbnailOrNone(request)
        }

        sidecarImage(request, base)?.let { return it }
        val nfo = nfoFor(request, base)
        val nfoTitle = nfo?.title
        val query = if (nfo != null && nfoTitle != null) {
            ArtQuery(nfoTitle, nfo.year ?: base.year, base.season, base.episode, base.anime)
        } else {
            base
        }

        stateLock.withLock { data.matches[query.key] }?.let { cached ->
            noteIndex(request, query, cached)
            return online(cached)
        }
        val settings = RcloneLibrary.state.value
        val titleLike = nfoTitle != null || RcloneMatcher.isTitleLike(parsed, query)
        val known = stateLock.withLock { query.key in data.misses }
        if (force || (settings.autoLookup && titleLike && !known)) {
            delay(if (force) 0L else DEBOUNCE_MS)
            val match = lookup(request, query, nfo)
            if (force) stateLock.withLock { forced -= id }
            if (match != null) return online(match)
        }
        return thumbnailOrNone(request)
    }

    private fun online(match: StoredMatch) = RcloneArtInfo(match.display, match.posterUrl, null, ArtSource.Online)

    /** Must run under [stateLock]: the correction for a file, else for the nearest folder above it. */
    private fun overrideFor(remote: String, path: String): StoredMatch? {
        data.overrides["f|$remote|$path"]?.let { return it }
        var folder = RclonePaths.parent(path)
        while (true) {
            data.overrides["d|$remote|$folder"]?.let { return it }
            if (folder.isEmpty()) return null
            folder = RclonePaths.parent(folder)
        }
    }

    // ---- sidecar art ----------------------------------------------------------------------------------------

    private suspend fun sidecarImage(request: ArtRequest, query: ArtQuery): RcloneArtInfo? {
        val own = RcloneSidecars.imageFor(request.video.name, request.listing.images)
        var imagePath = own?.let { RclonePaths.join(request.folder, it) }
        if (imagePath == null && query.isEpisode) {
            val series = RcloneLookupNames.seriesFolderPath(request.path)
            if (series != null && series != request.folder) {
                val listing = parentListing(request.remote, series)
                RcloneSidecars.folderImage(listing?.images.orEmpty())?.let { imagePath = RclonePaths.join(series, it) }
            }
        }
        val found = imagePath ?: return null
        val image = imageBytes(request.remote, found) ?: return null
        return RcloneArtInfo(null, null, image, ArtSource.Sidecar)
    }

    private suspend fun parentListing(remote: String, path: String): RcloneFolder? = parentLock.withLock {
        val key = "$remote|$path"
        if (parentListings.containsKey(key)) return@withLock parentListings[key]
        val folder = RcloneLibrary.listFolder(remote, path)
        parentListings[key] = folder
        folder
    }

    private suspend fun imageBytes(remote: String, imagePath: String): ImageBitmap? {
        val key = "s|$remote|$imagePath"
        memory(key)?.let { return it }
        if (synchronizedBitmaps { key in failedImages }) return null
        val cached = withContext(Dispatchers.Default) { disk.read(key) }
        if (cached != null) return cached.takeIf { it.isNotEmpty() }?.let { decode(key, it) }
        val bytes = fetchLock.withLock {
            val again = withContext(Dispatchers.Default) { disk.read(key) }
            if (again != null) return@withLock again
            val fetched = fetchFile(remote, imagePath, MAX_IMAGE_BYTES)
            if (fetched == null) synchronizedBitmaps { failedImages += key } else withContext(Dispatchers.Default) { disk.write(key, fetched) }
            fetched
        } ?: return null
        return bytes.takeIf { it.isNotEmpty() }?.let { decode(key, it) }
    }

    private suspend fun decode(key: String, bytes: ByteArray): ImageBitmap? {
        val bitmap = withContext(Dispatchers.Default) { runCatching { bytes.decodeToImageBitmap() }.getOrNull() } ?: return null
        remember(key, bitmap)
        return bitmap
    }

    /** One GET through the local read-only server (never rclone's rc). Returns null on any failure, empty for "not found". */
    private suspend fun fetchFile(remote: String, path: String, maxBytes: Int): ByteArray? {
        val access = RcloneLibrary.fileAccess(remote) ?: return null
        return try {
            val response = httpRequestRaw(
                method = "GET",
                url = RclonePaths.fileUrl(access.baseUrl, path),
                headers = access.headers,
                body = "",
                maxResponseBodyBytes = maxBytes,
            )
            when {
                response.status in 200..299 -> response.bodyBytes
                response.status == 404 -> ByteArray(0)
                else -> null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.w { "could not read a sidecar file: ${e.message?.take(120)}" }
            null
        }
    }

    private suspend fun nfoFor(request: ArtRequest, query: ArtQuery): RcloneNfo? {
        var folder = request.folder
        var name = RcloneSidecars.infoFor(request.video.name, request.listing.nfos)
        if (name == null && query.isEpisode) {
            val series = RcloneLookupNames.seriesFolderPath(request.path)
            if (series != null && series != request.folder) {
                name = RcloneSidecars.seriesInfo(parentListing(request.remote, series)?.nfos.orEmpty())
                folder = series
            }
        }
        val file = name ?: return null
        val nfoPath = RclonePaths.join(folder, file)
        val key = "n|${request.remote}|$nfoPath"
        val cached = withContext(Dispatchers.Default) { disk.read(key) }
        val bytes = cached ?: run {
            val fetched = fetchLock.withLock { fetchFile(request.remote, nfoPath, MAX_NFO_BYTES) } ?: return null
            withContext(Dispatchers.Default) { disk.write(key, fetched) }
            fetched
        }
        val nfo = RcloneNfoParser.parse(bytes.decodeToString()) ?: return null
        // An episode's own .nfo names the episode, not the series; only film and series files say what to look up.
        return nfo.takeIf { it.kind == "movie" || it.kind == "tvshow" }
    }

    // ---- online lookup --------------------------------------------------------------------------------------

    private suspend fun lookup(request: ArtRequest, query: ArtQuery, nfo: RcloneNfo?): StoredMatch? {
        val nfoTitle = nfo?.title
        val nfoPoster = nfo?.posterUrl
        if (nfo != null && nfoTitle != null && nfoPoster != null) {
            // The .nfo already names a poster: no search needed.
            val media = if (nfo.kind == "movie") ArtMedia.Movie else ArtMedia.Tv
            val id = nfo.tmdbId ?: nfo.imdbId ?: nfoTitle
            val match = StoredMatch("nfo", id, media.name, nfoTitle, nfo.year, nfoPoster, nfo.imdbId)
            commit(request, query, match, remember = true)
            return match
        }
        return lookupGate.withPermit {
            val found = try {
                RcloneArtOnline.candidates(query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Offline or the service is down: nothing is remembered, the next scroll tries again.
                log.w { "lookup failed: ${e.message?.take(120)}" }
                return@withPermit null
            }
            val byId = nfo?.tmdbId?.let { wanted -> found.firstOrNull { it.source == "tmdb" && it.id == wanted } }
            val best = byId?.let { ScoredCandidate(it, 1.0) } ?: RcloneMatcher.best(query, found)
            if (best == null) {
                stateLock.withLock {
                    data = data.copy(misses = (data.misses + query.key).distinct())
                }
                scheduleSave()
                return@withPermit null
            }
            val imdb = RcloneArtOnline.imdbIdFor(best.candidate)
            val c = best.candidate
            val match = StoredMatch(c.source, c.id, c.media.name, c.title, c.year, c.posterUrl, imdb)
            log.i { "matched \"${query.title}\" to ${c.source}:${c.id} at ${(best.confidence * 100).toInt()}%" }
            commit(request, query, match, remember = true)
            match
        }
    }

    private suspend fun commit(request: ArtRequest, query: ArtQuery, match: StoredMatch, remember: Boolean) {
        if (remember) {
            stateLock.withLock {
                data = data.copy(matches = data.matches + (query.key to match), misses = data.misses - query.key)
            }
            scheduleSave()
        }
        noteIndex(request, query, match)
    }

    /** Hands the matched id to the index once per file and session, so the title-page streams can use it. */
    private suspend fun noteIndex(request: ArtRequest, query: ArtQuery, match: StoredMatch) {
        val id = request.remote + "|" + request.path
        val first = stateLock.withLock { indexed.add(id) }
        if (!first) return
        RcloneIndexing.setMatch(
            remote = request.remote,
            path = request.path,
            normTitle = RcloneNameParser.normalizeTitle(query.title),
            year = query.year,
            matchId = RcloneMatchId.encode(match.candidate(), match.imdb),
            replace = match.manual,
        )
    }

    // ---- corrections ("Not this?") ---------------------------------------------------------------------------

    suspend fun search(text: String): List<ArtCandidate> = RcloneArtOnline.searchBoth(text.trim())

    /** Saves the user's choice for one file or its whole folder. [candidate] null means "no info, use a thumbnail". */
    suspend fun choose(request: ArtRequest, candidate: ArtCandidate?, applyToFolder: Boolean) {
        ensureLoaded()
        val match = if (candidate == null) {
            StoredMatch(NO_INFO, "0", ArtMedia.Movie.name, request.video.name, manual = true)
        } else {
            StoredMatch(
                candidate.source, candidate.id, candidate.media.name, candidate.title, candidate.year,
                candidate.posterUrl, RcloneArtOnline.imdbIdFor(candidate), manual = true,
            )
        }
        val key = if (applyToFolder) "d|${request.remote}|${request.folder}" else "f|${request.remote}|${request.path}"
        stateLock.withLock {
            data = data.copy(overrides = data.overrides + (key to match))
            indexed.removeAll { it.startsWith(request.remote + "|" + request.folder) }
        }
        scheduleSave()
        if (candidate != null) {
            val query = RcloneLookupNames.query(request.path, RcloneNameParser.parse(request.video.name))
            noteIndex(request, query, match)
        }
        _version.update { it + 1 }
    }

    // ---- thumbnails -----------------------------------------------------------------------------------------

    private suspend fun thumbnailOrNone(request: ArtRequest): RcloneArtInfo {
        val settings = RcloneLibrary.state.value
        if (!settings.thumbnails) return RcloneArtInfo.None
        if (!settings.thumbsOnMobileData && !runCatching { DownloadNetworkGuard.isOnWifi() }.getOrDefault(true)) {
            return RcloneArtInfo.None
        }
        val key = "t|${request.remote}|${request.path}|${request.video.size}"
        memory(key)?.let { return RcloneArtInfo(null, null, it, ArtSource.Thumbnail) }
        val cached = withContext(Dispatchers.Default) { disk.read(key) }
        if (cached != null) {
            val image = cached.takeIf { it.isNotEmpty() }?.let { decode(key, it) } ?: return RcloneArtInfo.None
            return RcloneArtInfo(null, null, image, ArtSource.Thumbnail)
        }
        delay(DEBOUNCE_MS)
        return thumbGate.withPermit {
            val again = withContext(Dispatchers.Default) { disk.read(key) }
            if (again != null) {
                val image = again.takeIf { it.isNotEmpty() }?.let { decode(key, it) } ?: return@withPermit RcloneArtInfo.None
                return@withPermit RcloneArtInfo(null, null, image, ArtSource.Thumbnail)
            }
            val access = RcloneLibrary.fileAccess(request.remote) ?: return@withPermit RcloneArtInfo.None
            val started = LibraryClock.nowEpochMs()
            val frame = withContext(Dispatchers.Default) {
                grabFrame(RclonePaths.fileUrl(access.baseUrl, request.path), access.headers)
            }
            if (frame == null) {
                // Remembered, so a row that cannot give a frame is not tried on every scroll.
                withContext(Dispatchers.Default) { disk.writeEmpty(key) }
                return@withPermit RcloneArtInfo.None
            }
            val jpeg = withContext(Dispatchers.Default) { encodeJpeg(frame, RcloneThumbPlan.JPEG_QUALITY) }
            log.i { "thumbnail ${frame.width}x${frame.height}, ${jpeg?.size ?: 0} bytes cached, ${LibraryClock.nowEpochMs() - started} ms" }
            if (jpeg != null) withContext(Dispatchers.Default) { disk.write(key, jpeg) }
            remember(key, frame)
            RcloneArtInfo(null, null, frame, ArtSource.Thumbnail)
        }
    }

    /** The first frame that is not black, trying about 10 s in, a minute in and the first keyframe. Blocking. */
    private suspend fun grabFrame(url: String, headers: Map<String, String>): ImageBitmap? {
        val source = openSeekPreviewFrameSource(url, headers) ?: return null
        val job = currentCoroutineContext()[Job]
        // A blocked frame wait ends at once when the row scrolls away.
        val handle = job?.invokeOnCompletion { cause -> if (cause != null) runCatching { source.cancel() } }
        try {
            var last: ImageBitmap? = null
            for (position in RcloneThumbPlan.POSITIONS_MS) {
                currentCoroutineContext().ensureActive()
                val frame = try {
                    source.frameAt(position, RcloneThumbPlan.FRAME_WIDTH_PX)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (frame != null) {
                    last = frame
                    if (!isBlack(frame)) return frame
                }
            }
            return last
        } finally {
            handle?.dispose()
            runCatching { source.close() }
        }
    }

    private fun isBlack(frame: ImageBitmap): Boolean {
        val width = frame.width
        val height = frame.height
        if (width <= 0 || height <= 0) return false
        val pixels = IntArray(width * height)
        return try {
            frame.readPixels(buffer = pixels, startX = 0, startY = 0, width = width, height = height, bufferOffset = 0, stride = width)
            RcloneBlankFrame.isBlack(pixels)
        } catch (e: Exception) {
            false
        }
    }

    // ---- state ----------------------------------------------------------------------------------------------

    private fun memory(key: String): ImageBitmap? = synchronizedBitmaps { bitmaps[key] }

    private fun remember(key: String, bitmap: ImageBitmap) {
        synchronizedBitmaps {
            bitmaps[key] = bitmap
            while (bitmaps.size > MEMORY_BITMAPS) bitmaps.remove(bitmaps.keys.first())
        }
    }

    private val bitmapLock = SynchronizedObject()
    private val flagLock = SynchronizedObject()

    private inline fun <T> guarded(lock: SynchronizedObject, block: () -> T): T = synchronized(lock, block)

    private inline fun <T> synchronizedBitmaps(block: () -> T): T = guarded(bitmapLock, block)

    private suspend fun ensureLoaded() {
        stateLock.withLock {
            if (loaded) return
            loaded = true
            data = RcloneFiles.read(STATE_FILE)
                ?.let { runCatching { json.decodeFromString<ArtStateFile>(it) }.getOrNull() }
                ?: ArtStateFile()
        }
    }

    private fun scheduleSave() {
        val first = guarded(flagLock) {
            if (saveQueued) false else { saveQueued = true; true }
        }
        if (!first) return
        // Writes are batched: several matches arriving together make one file write, and it survives the row leaving the screen.
        scope.launch {
            delay(1_000)
            val text = stateLock.withLock { json.encodeToString(ArtStateFile.serializer(), data) }
            guarded(flagLock) { saveQueued = false }
            RcloneFiles.write(STATE_FILE, text)
            disk.save()
        }
    }

    /** A setting that changes what rows show was flipped: visible rows ask again. */
    fun settingsChanged() {
        _version.update { it + 1 }
    }

    /** Disconnect: forget matches and corrections. Cached image files age out of the cache by themselves. */
    suspend fun wipe() {
        stateLock.withLock {
            data = ArtStateFile()
            loaded = true
            parentListings.clear()
            indexed.clear()
            forced.clear()
        }
        synchronizedBitmaps { bitmaps.clear(); failedImages.clear() }
        RcloneFiles.delete(STATE_FILE)
        _version.update { it + 1 }
    }

    /** Pull to refresh: sidecar listings of parent folders are read again. */
    suspend fun forgetListings() {
        parentLock.withLock { parentListings.clear() }
        synchronizedBitmaps { failedImages.clear() }
    }
}
