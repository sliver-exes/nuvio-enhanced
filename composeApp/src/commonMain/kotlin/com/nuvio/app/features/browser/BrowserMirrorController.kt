package com.nuvio.app.features.browser

import com.nuvio.app.features.archive.ArchiveStreamGate
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.fork.ForkDownloadGate
import com.nuvio.app.features.fork.SingleFlight
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.webresolver.DOM_SCAN_SCRIPT
import com.nuvio.app.features.webresolver.WebResolverBrowserState
import com.nuvio.app.features.webresolver.HiddenWebResolverHost
import com.nuvio.app.features.webresolver.WebResolverCapture
import com.nuvio.app.features.webresolver.WebResolverHost
import com.nuvio.app.features.webresolver.WebResolverRequest
import com.nuvio.app.features.webresolver.platformWebResolverHttp
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val HIDDEN_TIER_MS = 15_000L

/** A short message the sheet shows after a row action. */
internal enum class MirrorNotice { DownloadStarted, DownloadQueued, DownloadFailed, CannotPlay, FellBack, AllDied }

internal data class BrowserMirrorState(
    val pageUrl: String? = null,
    /** Links the page scan and captured downloads offer; the pill shows this number. */
    val candidateCount: Int = 0,
    val probing: Boolean = false,
    /** Every probed candidate, in order, working and dead. */
    val mirrors: List<ProbedMirror> = emptyList(),
    val sheetOpen: Boolean = false,
    val notice: MirrorNotice? = null,
    /** What the person last did with a file from this site (see [HostFileMemory]); null when nothing is remembered. */
    val remembered: MirrorAction? = null,
    /** "Finding direct link…": the hidden page is being searched. */
    val finding: Boolean = false,
    /** Set when the search ended without a file; the sheet says why and offers "Open in browser" at [openUrl]. */
    val findFailure: FindFailure? = null,
    val openUrl: String? = null,
    /** The link a Play or Download tap is working on: the dialog shows a loading bar until it is done. */
    val busy: MirrorBusy? = null,
) {
    /** The leading button of the best file's row. */
    val primary: MirrorAction get() = primaryActionFor(remembered, files.firstOrNull())

    val workingCount: Int get() = mirrors.count { it.alive }

    /** Working files, best first: the first is shown, the rest sit behind "Other working links (N)". */
    val files: List<ProbedMirror> get() = mirrors.rankedFiles()

    /** Pages that need the person: shown as "Open page". */
    val pages: List<ProbedMirror> get() = mirrors.filter { it.status == MirrorStatus.Page }

    /** True once probing ended with nothing to offer: the sheet says "No working link found". */
    val noneFound: Boolean get() = !probing && files.isEmpty() && pages.isEmpty()
}

internal enum class MirrorAct { Play, Download }

/** What the dialog is busy with: one link, one action. Taps on the same link while this is set do nothing. */
internal data class MirrorBusy(val url: String, val action: MirrorAct)

/** True when Play makes sense: a video or manifest, or an archive the server serves by Range. */
internal fun ProbedMirror.canPlay(): Boolean =
    alive && (kind == MirrorKind.Video || kind == MirrorKind.Manifest || (kind == MirrorKind.Archive && supportsRange))

/** The player's hand-off, set once by the screen that owns navigation (it stores the launch and opens the player route). */
internal object BrowserPlayRequests {
    var handler: ((PlayerLaunch) -> Unit)? = null

    /** Loads a page in the visible browser ("Open page"); set by the browser screen. */
    var openPage: ((String) -> Unit)? = null
}

/** What the controller calls out to; the defaults are the app's real downloads, archive gate and player hand-off. */
internal class MirrorActions(
    val play: (PlayerLaunch) -> Boolean = { launch -> BrowserPlayRequests.handler?.also { it(launch) } != null },
    val download: (url: String, headers: Map<String, String>, fileName: String?) -> DownloadEnqueueResult =
        { url, headers, fileName -> BrowserDownloadArtwork.start(url, headers, fileName, null) }, // fork:poster:artwork
    /** The same with the title the browser was opened from (fork:poster:artwork). */
    val downloadTitled: (url: String, headers: Map<String, String>, fileName: String?, title: WebTitleContext) -> DownloadEnqueueResult =
        { url, headers, fileName, title -> BrowserDownloadArtwork.start(url, headers, fileName, title) },
    val openPage: (String) -> Unit = { url -> BrowserPlayRequests.openPage?.invoke(url) },
    val profileId: () -> Int = { ProfileRepository.activeProfileId },
    val openBrowser: (String) -> Unit = { url -> WebResolverHost.openBrowser(url) },
    val openBrowserTitled: (String, WebTitleContext) -> Unit = { url, title -> WebResolverHost.openBrowser(url, title) }, // fork:poster:artwork
    val archiveProxy: suspend (url: String, headers: Map<String, String>, nameHint: String?) -> String? =
        { url, headers, nameHint -> ArchiveStreamGate.proxied(url, headers, nameHint) },
)

/**
 * The browser's file finder. The screen calls [scanPage] after each page load (a DOM scan, no network) and
 * [onCapture] when a navigation turned out to be a download; both only collect links. Opening the sheet (the
 * pill, or a capture) probes every collected link in order and lists the working ones with Play and Download.
 */
internal class BrowserMirrorController(
    private val scope: CoroutineScope,
    private val http: MirrorProbeHttp = platformMirrorProbeHttp,
    private val actions: MirrorActions = MirrorActions(),
    private val memory: HostFileMemory = HostFileMemory(),
    /** The title page this browser was opened from; its pictures go to every download queued here (fork:poster:artwork). */
    private val titleContext: WebTitleContext? = null,
    /** The automatic search for the direct link behind a web page. */
    private val autoResolve: suspend (String) -> AutoResult = ::defaultAutoResolve,
    /** One start per link: a second tap while the first is being set up is dropped (shared with the repository's guard). */
    private val flights: SingleFlight = ForkDownloadGate.flights,
    /** Play taps have their own table: a Download of the same link is a different action. */
    private val playFlights: SingleFlight = SingleFlight(now = { com.nuvio.app.features.downloads.DownloadsClock.nowEpochMs() }),
    /** The hidden web view, tried once for a page with no links of its own; null in tests. */
    private val hiddenTier: (suspend (String, Map<String, String>) -> WebResolverCapture?)? = { url, headers ->
        withTimeoutOrNull(HIDDEN_TIER_MS) {
            HiddenWebResolverHost.resolve(WebResolverRequest(url, headers, acceptArchives = true), platformWebResolverHttp)
        }
    },
) {
    private val _state = MutableStateFlow(BrowserMirrorState())
    val state: StateFlow<BrowserMirrorState> = _state.asStateFlow()

    private var attached: WebResolverBrowserState? = null
    private var pageCandidates: List<String> = emptyList()
    private val captures = LinkedHashMap<String, WebResolverCapture>()

    /** Links a popup asked for: checked only for a file behind them, never searched as a page and never listed as "Open page". */
    private val silentUrls = LinkedHashSet<String>()
    private var probeJob: Job? = null
    private var probeGeneration = 0

    fun attach(browser: WebResolverBrowserState) {
        attached = browser
    }

    // The browser is out of sight under the player: captures are kept but no dialog may open over the player.
    private var hidden = false
    private var openWhenShown = false

    /** Tells the controller whether the browser is hidden; a capture that arrived meanwhile opens its sheet when the browser is back. */
    fun setHidden(value: Boolean) {
        if (hidden == value) return
        hidden = value
        if (value) {
            probeJob?.cancel()
            _state.update { it.copy(sheetOpen = false, probing = false, notice = null) }
        } else if (openWhenShown) {
            openWhenShown = false
            openSheet()
        }
    }

    /** [scanPage] on the attached browser state. */
    fun scanPage() {
        if (hidden) return
        attached?.let(::scanPage)
    }

    /** Reads the page's links from the DOM (no network) and updates the pill count. A new page address drops the old results. */
    fun scanPage(browser: WebResolverBrowserState) {
        attached = browser
        val evaluate = browser.evaluateScript ?: return
        val pageUrl = browser.currentUrl?.invoke() ?: return
        evaluate(DOM_SCAN_SCRIPT) { result ->
            val links = mirrorCandidatesFromScan(result, pageUrl)
            val previous = _state.value.pageUrl
            if (previous != null && previous != pageUrl) {
                probeJob?.cancel()
                captures.clear()
                silentUrls.clear()
                _state.value = BrowserMirrorState(pageUrl = pageUrl)
            }
            pageCandidates = links
            publishCount(pageUrl)
        }
    }

    /** A navigation turned out to be a download: it joins the candidates, the sheet opens and everything is probed. */
    fun onCapture(capture: WebResolverCapture) {
        captures[capture.url] = capture
        // A popup's link only joins the candidates; the person did not ask for the dialog.
        if (capture.silent) {
            silentUrls += capture.url
            publishCount(_state.value.pageUrl ?: attached?.currentUrl?.invoke())
            return
        }
        publishCount(_state.value.pageUrl ?: attached?.currentUrl?.invoke())
        if (hidden) {
            openWhenShown = true
            return
        }
        openSheet()
    }

    fun openSheet() {
        _state.update { it.copy(sheetOpen = true, notice = null) }
        probe()
    }

    fun dismiss() {
        probeJob?.cancel()
        _state.update { it.copy(sheetOpen = false, probing = false, finding = false, notice = null) }
    }

    /**
     * A web page link was tapped: the sheet opens on "Finding direct link…" while the hidden page is searched
     * ([autoFindDirectLink]). A verified file leads straight to Play / Download; otherwise the sheet says why and
     * offers [openInBrowser].
     */
    fun findDirectLink(url: String) {
        probeJob?.cancel()
        val generation = ++probeGeneration
        _state.value = BrowserMirrorState(pageUrl = url, sheetOpen = true, finding = true, openUrl = url, remembered = memory.entry(url)?.action)
        probeJob = scope.launch {
            val result = try {
                autoResolve(url)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                AutoResult.Failed(FindFailure.NothingFound, url, 0)
            }
            if (generation != probeGeneration) return@launch
            when (result) {
                is AutoResult.Found -> {
                    result.files.firstOrNull()?.let { memory.rememberKind(url, it.kind) }
                    _state.update { it.copy(finding = false, mirrors = result.files, candidateCount = result.files.size) }
                }
                is AutoResult.Failed -> _state.update { it.copy(finding = false, findFailure = result.reason, openUrl = result.pageUrl) }
            }
        }
    }

    /** "Open in browser": the visible in-app browser (ad list on) at the page the search stopped on; same cookies. */
    fun openInBrowser() {
        val target = _state.value.openUrl ?: _state.value.pageUrl ?: return
        titleContext?.let { actions.openBrowserTitled(target, it) } ?: actions.openBrowser(target) // fork:poster:artwork
        dismiss()
    }

    private fun publishCount(pageUrl: String?) {
        val total = (captures.keys + pageCandidates).toSet().size
        _state.update { it.copy(pageUrl = pageUrl ?: it.pageUrl, candidateCount = total) }
    }

    private fun probe() {
        probeJob?.cancel()
        val browser = attached
        val pageUrl = _state.value.pageUrl ?: browser?.currentUrl?.invoke() ?: captures.values.firstOrNull()?.url ?: return
        val candidates = (captures.keys.filter { it !in silentUrls } + pageCandidates).toList()
        val popupLinks = silentUrls.filter { it !in candidates }
        _state.update { it.copy(probing = true, mirrors = emptyList(), remembered = memory.entry(pageUrl)?.action) }
        val generation = ++probeGeneration
        probeJob = scope.launch {
            try {
                probeAllCandidates(
                    candidates = candidates,
                    pageHeaders = emptyMap(),
                    pageUrl = pageUrl,
                    cookieFor = { url -> cookieOf(browser, url) },
                    userAgent = browser?.userAgent,
                    http = http,
                    hiddenTier = hiddenTier,
                    headersFor = { url -> captures[url]?.headers },
                    onResult = { mirror -> _state.update { it.copy(mirrors = it.mirrors + mirror) } },
                )
                // fork:browser:popup: a popup's link counts only when a real file is behind it.
                for (link in popupLinks) {
                    // No cookies and no Referer to a site the person never opened: one plain look for a file signature.
                    val headers = (captures[link]?.headers ?: continue)
                        .filterKeys { !it.equals("Cookie", true) && !it.equals("Authorization", true) && !it.equals("Referer", true) }
                    val checked = probeMirror(link, headers, http)
                    if (checked.status == MirrorStatus.File) {
                        _state.update { st -> if (st.mirrors.any { it.url == checked.url }) st else st.copy(mirrors = st.mirrors + checked) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                // A probe cancelled by a newer one must not switch "probing" off under it.
                if (generation == probeGeneration) {
                    _state.update { it.copy(probing = false) }
                    // The kind this site's page handed over ("a video inside a ZIP") is remembered with the site.
                    _state.value.files.firstOrNull()?.let { memory.rememberKind(pageUrl, it.kind) }
                }
            }
        }
    }

    private suspend fun cookieOf(browser: WebResolverBrowserState?, url: String): String? {
        val read = browser?.readCookieHeader ?: return null
        return suspendCancellableCoroutine { continuation -> read(url) { cookie -> if (continuation.isActive) continuation.resume(cookie) } }
    }

    /**
     * Checks [mirror] again with the strict GET right before it is used. If it died, it is dropped from the list and
     * the next working link (best first) is tried; null when none is left. [fellBack] tells the caller a different
     * link than the tapped one is used.
     */
    private suspend fun reverified(mirror: ProbedMirror): Pair<ProbedMirror, Boolean>? {
        val order = listOf(mirror) + _state.value.files.filter { it.url != mirror.url }
        for ((index, candidate) in order.withIndex()) {
            val fresh = probeMirror(candidate.url, candidate.headers, http)
            if (fresh.status == MirrorStatus.File) {
                return fresh.copy(viaPage = candidate.viaPage) to (index > 0)
            }
            _state.update { st -> st.copy(mirrors = st.mirrors.filter { it.url != candidate.url }) }
        }
        return null
    }

    /**
     * Play: the link is verified again, then a video or manifest goes to the player with its headers; an archive the
     * server serves by Range goes through [ArchiveStreamGate.proxied] (its Content-Disposition name is the hint) and
     * the player gets the loopback address. A link that died falls back to the next working one.
     */
    fun play(mirror: ProbedMirror) {
        if (!mirror.canPlay()) return
        val key = mirror.url
        if (_state.value.busy != null || !playFlights.tryAcquire(key)) return // fork:browser:single-flight
        remember(MirrorAction.Play, mirror)
        _state.update { it.copy(busy = MirrorBusy(key, MirrorAct.Play), notice = null) }
        scope.launch {
            try {
                val (good, fellBack) = reverified(mirror) ?: run {
                    _state.update { it.copy(notice = MirrorNotice.AllDied) }
                    return@launch
                }
                if (!good.canPlay()) {
                    _state.update { it.copy(notice = MirrorNotice.CannotPlay) }
                    return@launch
                }
                val target: Pair<String, Map<String, String>>? = when (good.kind) {
                    MirrorKind.Archive -> actions.archiveProxy(good.url, good.headers, good.fileName)?.let { it to emptyMap() }
                    else -> good.url to good.headers
                }
                if (target == null || !actions.play(playerLaunchFor(good, target.first, target.second, actions.profileId(), titleContext))) {
                    _state.update { it.copy(notice = MirrorNotice.CannotPlay) }
                } else {
                    _state.update { it.copy(sheetOpen = false, notice = if (fellBack) MirrorNotice.FellBack else null) }
                }
            } finally {
                playFlights.release(key)
                _state.update { it.copy(busy = null) }
            }
        }
    }

    /** Download: the link is verified again (falling back like Play), then queued under its file name; a finished archive is unpacked by the repository's completion hook. */
    fun download(mirror: ProbedMirror) {
        if (!mirror.alive) return
        val key = ForkDownloadGate.urlTapKey(mirror.url)
        // Three quick taps are one download: the first holds the link until it is queued (fork:browser:single-flight).
        if (_state.value.busy != null || !flights.tryAcquire(key)) return
        remember(MirrorAction.Download, mirror)
        _state.update { it.copy(busy = MirrorBusy(mirror.url, MirrorAct.Download), notice = null) }
        scope.launch {
            try {
                val (good, fellBack) = reverified(mirror) ?: run {
                    _state.update { it.copy(notice = MirrorNotice.AllDied) }
                    return@launch
                }
                val result = titleContext?.let { actions.downloadTitled(good.url, good.headers, good.fileName.ifBlank { null }, it) } // fork:poster:artwork
                    ?: actions.download(good.url, good.headers, good.fileName.ifBlank { null })
                val notice = when {
                    !result.isSuccess -> MirrorNotice.DownloadFailed
                    fellBack -> MirrorNotice.FellBack
                    result == DownloadEnqueueResult.Queued -> MirrorNotice.DownloadQueued
                    else -> MirrorNotice.DownloadStarted
                }
                _state.update { it.copy(notice = notice) }
            } finally {
                flights.release(key)
                _state.update { it.copy(busy = null) }
            }
        }
    }

    /** The person's choice becomes this site's primary button next time. */
    private fun remember(action: MirrorAction, mirror: ProbedMirror) {
        val site = _state.value.pageUrl ?: attached?.currentUrl?.invoke() ?: mirror.viaPage ?: mirror.url
        memory.rememberAction(site, action)
        memory.rememberKind(site, mirror.kind)
        _state.update { it.copy(remembered = action) }
    }

    /** "Open page": the page needs the person (a button, a countdown, a captcha); the visible browser loads it. */
    fun openPage(page: ProbedMirror) {
        actions.openPage(page.url)
        _state.update { it.copy(sheetOpen = false) }
    }
}

internal fun playerLaunchFor(
    mirror: ProbedMirror,
    url: String,
    headers: Map<String, String>,
    profileId: Int,
    titleContext: WebTitleContext? = null,
): PlayerLaunch {
    val fileTitle = mirror.fileName.substringBeforeLast('.', mirror.fileName).ifBlank { mirror.host }
    // Opened from a title page: the player and Continue Watching know the real title, its pictures and its episode.
    val real = titleContext?.takeIf { it.metaId.isNotBlank() }
    val syntheticId = "browser:${mirror.url.hashCode().toUInt().toString(36)}"
    val videoId = when {
        real == null -> syntheticId
        real.season != null && real.episode != null -> "${real.metaId}:${real.season}:${real.episode}"
        else -> real.metaId
    }
    return PlayerLaunch(
        profileId = profileId,
        title = real?.title?.ifBlank { null } ?: fileTitle,
        sourceUrl = url,
        sourceHeaders = headers,
        streamTitle = mirror.fileName.ifBlank { fileTitle },
        providerName = "Browser",
        contentType = real?.metaType ?: "movie",
        videoId = videoId,
        parentMetaId = real?.metaId ?: syntheticId,
        parentMetaType = real?.metaType ?: "movie",
        sourceFilename = mirror.fileName.ifBlank { null },
        poster = real?.poster,
        background = real?.background,
        logo = real?.logo,
        seasonNumber = real?.season,
        episodeNumber = real?.episode,
        episodeThumbnail = real?.episodeThumbnail,
    )
}
