package com.nuvio.app.features.browser

import com.nuvio.app.features.archive.ArchiveStreamGate
import com.nuvio.app.features.downloads.DownloadEnqueueResult
import com.nuvio.app.features.downloads.DownloadsRepository
import com.nuvio.app.features.player.PlayerLaunch
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.webresolver.DOM_SCAN_SCRIPT
import com.nuvio.app.features.webresolver.WebResolverBrowserState
import com.nuvio.app.features.webresolver.WebResolverCapture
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

/** A short message the sheet shows after a row action. */
internal enum class MirrorNotice { DownloadStarted, DownloadQueued, DownloadFailed, CannotPlay }

internal data class BrowserMirrorState(
    val pageUrl: String? = null,
    /** Links the page scan and captured downloads offer; the pill shows this number. */
    val candidateCount: Int = 0,
    val probing: Boolean = false,
    /** Every probed candidate, in order, working and dead. */
    val mirrors: List<ProbedMirror> = emptyList(),
    val sheetOpen: Boolean = false,
    val notice: MirrorNotice? = null,
) {
    val workingCount: Int get() = mirrors.count { it.alive }
}

/** True when Play makes sense: a video or manifest, or an archive the server serves by Range. */
internal fun ProbedMirror.canPlay(): Boolean =
    alive && (kind == MirrorKind.Video || kind == MirrorKind.Manifest || (kind == MirrorKind.Archive && supportsRange))

/** The player's hand-off, set once by the screen that owns navigation (it stores the launch and opens the player route). */
internal object BrowserPlayRequests {
    var handler: ((PlayerLaunch) -> Unit)? = null
}

/** What the controller calls out to; the defaults are the app's real downloads, archive gate and player hand-off. */
internal class MirrorActions(
    val play: (PlayerLaunch) -> Boolean = { launch -> BrowserPlayRequests.handler?.also { it(launch) } != null },
    val download: (url: String, headers: Map<String, String>, fileName: String?) -> DownloadEnqueueResult =
        { url, headers, fileName -> DownloadsRepository.enqueueFromUrl(url, headers, fileName) },
    val profileId: () -> Int = { ProfileRepository.activeProfileId },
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
) {
    private val _state = MutableStateFlow(BrowserMirrorState())
    val state: StateFlow<BrowserMirrorState> = _state.asStateFlow()

    private var attached: WebResolverBrowserState? = null
    private var pageCandidates: List<String> = emptyList()
    private val captures = LinkedHashMap<String, WebResolverCapture>()
    private var probeJob: Job? = null

    fun attach(browser: WebResolverBrowserState) {
        attached = browser
    }

    /** [scanPage] on the attached browser state. */
    fun scanPage() {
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
                _state.value = BrowserMirrorState(pageUrl = pageUrl)
            }
            pageCandidates = links
            publishCount(pageUrl)
        }
    }

    /** A navigation turned out to be a download: it joins the candidates, the sheet opens and everything is probed. */
    fun onCapture(capture: WebResolverCapture) {
        captures[capture.url] = capture
        publishCount(_state.value.pageUrl ?: attached?.currentUrl?.invoke())
        openSheet()
    }

    fun openSheet() {
        _state.update { it.copy(sheetOpen = true, notice = null) }
        probe()
    }

    fun dismiss() {
        probeJob?.cancel()
        _state.update { it.copy(sheetOpen = false, probing = false, notice = null) }
    }

    private fun publishCount(pageUrl: String?) {
        val total = (captures.keys + pageCandidates).toSet().size
        _state.update { it.copy(pageUrl = pageUrl ?: it.pageUrl, candidateCount = total) }
    }

    private fun probe() {
        probeJob?.cancel()
        val browser = attached
        val pageUrl = _state.value.pageUrl ?: browser?.currentUrl?.invoke() ?: captures.values.firstOrNull()?.url ?: return
        val candidates = (captures.keys + pageCandidates).toList()
        _state.update { it.copy(probing = true, mirrors = emptyList()) }
        probeJob = scope.launch {
            try {
                probeAllCandidates(
                    candidates = candidates,
                    pageHeaders = emptyMap(),
                    pageUrl = pageUrl,
                    cookieFor = { url -> cookieOf(browser, url) },
                    userAgent = browser?.userAgent,
                    http = http,
                    headersFor = { url -> captures[url]?.headers },
                    onResult = { mirror -> _state.update { it.copy(mirrors = it.mirrors + mirror) } },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } finally {
                _state.update { it.copy(probing = false) }
            }
        }
    }

    private suspend fun cookieOf(browser: WebResolverBrowserState?, url: String): String? {
        val read = browser?.readCookieHeader ?: return null
        return suspendCancellableCoroutine { continuation -> read(url) { cookie -> if (continuation.isActive) continuation.resume(cookie) } }
    }

    /**
     * Play: a video or manifest goes to the player with its headers; an archive the server serves by Range
     * goes through [ArchiveStreamGate.proxied] (with its Content-Disposition name as the hint) and the
     * player gets the loopback address; anything else has no Play.
     */
    fun play(mirror: ProbedMirror) {
        if (!mirror.canPlay()) return
        scope.launch {
            val target: Pair<String, Map<String, String>>? = when (mirror.kind) {
                MirrorKind.Archive -> actions.archiveProxy(mirror.url, mirror.headers, mirror.fileName)?.let { it to emptyMap() }
                else -> mirror.url to mirror.headers
            }
            if (target == null || !actions.play(playerLaunchFor(mirror, target.first, target.second, actions.profileId()))) {
                _state.update { it.copy(notice = MirrorNotice.CannotPlay) }
            } else {
                _state.update { it.copy(sheetOpen = false) }
            }
        }
    }

    /** Download: the link goes to the downloads queue under its file name; a finished archive is unpacked by the repository's completion hook. */
    fun download(mirror: ProbedMirror) {
        if (!mirror.alive) return
        val result = actions.download(mirror.url, mirror.headers, mirror.fileName.ifBlank { null })
        val notice = when {
            !result.isSuccess -> MirrorNotice.DownloadFailed
            result == DownloadEnqueueResult.Queued -> MirrorNotice.DownloadQueued
            else -> MirrorNotice.DownloadStarted
        }
        _state.update { it.copy(notice = notice) }
    }
}

internal fun playerLaunchFor(mirror: ProbedMirror, url: String, headers: Map<String, String>, profileId: Int): PlayerLaunch {
    val id = "browser:${mirror.url.hashCode().toUInt().toString(36)}"
    val title = mirror.fileName.substringBeforeLast('.', mirror.fileName).ifBlank { mirror.host }
    return PlayerLaunch(
        profileId = profileId,
        title = title,
        sourceUrl = url,
        sourceHeaders = headers,
        streamTitle = mirror.fileName.ifBlank { title },
        providerName = "Browser",
        contentType = "movie",
        videoId = id,
        parentMetaId = id,
        parentMetaType = "movie",
        sourceFilename = mirror.fileName.ifBlank { null },
    )
}
