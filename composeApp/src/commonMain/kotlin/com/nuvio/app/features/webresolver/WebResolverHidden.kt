package com.nuvio.app.features.webresolver

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val DOM_POLL_INTERVAL_MS = 1_000L

private class PendingHiddenResolve(
    val request: WebResolverRequest,
    val http: WebResolverHttp,
    val result: CompletableDeferred<WebResolverCapture?>,
)

/** A hidden page the automatic link search drives: [ready] gets its state once it is composed; downloads arrive on [captures]. */
internal class HiddenSession(val request: WebResolverRequest) {
    val ready = CompletableDeferred<WebResolverBrowserState>()
    val captures = Channel<WebResolverCapture>(Channel.UNLIMITED)
}

/**
 * Tier 2: the page loaded in an invisible 1x1 web view that stays attached to the window (a detached
 * view stops running timers). No clicks happen. The view's own navigation capture (the shared
 * [shouldCaptureResponse] rule) ends it, and so does a DOM link, polled every second and probed like
 * the HTTP tier's candidates. The view is drawn by [Content] in the app's root layout.
 */
internal object HiddenWebResolverHost {
    private var pending by mutableStateOf<PendingHiddenResolve?>(null)
    private var session by mutableStateOf<HiddenSession?>(null)

    /** Loads [request] in the hidden view and runs [block] on it (it clicks and scans); the view is removed afterwards. */
    suspend fun <T> withSession(request: WebResolverRequest, block: suspend (WebResolverBrowserState, Channel<WebResolverCapture>) -> T): T {
        val job = HiddenSession(request)
        session = job
        try {
            return block(job.ready.await(), job.captures)
        } finally {
            if (session === job) session = null
        }
    }

    /** Loads [request] hidden until a file shows up; returns null if the caller's time runs out first (it cancels this). */
    suspend fun resolve(request: WebResolverRequest, http: WebResolverHttp): WebResolverCapture? {
        val job = PendingHiddenResolve(request, http, CompletableDeferred())
        pending = job
        try {
            return job.result.await()
        } finally {
            if (pending === job) pending = null
        }
    }

    @Composable
    fun Content() {
        session?.let { job ->
            val sessionState = remember(job) { WebResolverBrowserState() }
            WebResolverWebView(
                request = job.request,
                state = sessionState,
                onCapture = { job.captures.trySend(it) },
                modifier = Modifier.size(1.dp),
            )
            LaunchedEffect(job) { job.ready.complete(sessionState) }
        }
        val current = pending ?: return
        val state = remember(current) { WebResolverBrowserState() }
        WebResolverWebView(
            request = current.request,
            state = state,
            onCapture = { current.result.complete(it) },
            modifier = Modifier.size(1.dp),
        )
        LaunchedEffect(current) {
            val probed = HashSet<String>()
            while (!current.result.isCompleted) {
                delay(DOM_POLL_INTERVAL_MS)
                val poll = state.pollPage(current.request, current.http, probed)
                // A bot check cannot be passed unseen: give up now so the visible browser opens without the wait.
                if (poll.challenge) current.result.complete(null)
                poll.capture?.let { current.result.complete(it) }
            }
        }
    }
}

/** What one look at the page found: the file, if a probed link was one, and whether the page is a bot check. */
internal class PagePoll(val capture: WebResolverCapture?, val challenge: Boolean)

/**
 * Scans the page now (video elements, links, addresses the page already fetched), probes the ones not
 * in [probed] yet and reports the first file. Shared by the hidden view and the visible browser.
 */
internal suspend fun WebResolverBrowserState.pollPage(
    request: WebResolverRequest,
    http: WebResolverHttp,
    probed: MutableSet<String>,
): PagePoll {
    val pageUrl = currentUrl?.invoke() ?: return PagePoll(null, false)
    val scan = evaluate(DOM_SCAN_SCRIPT)
    val challenge = isBlockingChallenge(scan)
    val fresh = rankCandidateUrls(parseDomScan(scan), pageUrl, acceptArchives = request.acceptArchives)
        .filter { probed.add(it) }
    if (fresh.isEmpty()) return PagePoll(null, challenge)
    val capture = probeCandidates(fresh, request.headers, pageUrl, cookieHeader(pageUrl), http, request.url, userAgent)
    return PagePoll(capture, challenge)
}

/**
 * The visible browser's look at the page: only what the page itself loaded (see [pageLoadedFileUrl]),
 * never a request of ours, with the web view's cookies, User-Agent and the page as Referer.
 */
internal suspend fun WebResolverBrowserState.loadedFileCapture(request: WebResolverRequest, waitedMs: Long): WebResolverCapture? {
    val pageUrl = currentUrl?.invoke() ?: return null
    val url = pageLoadedFileUrl(evaluate(DOM_SCAN_SCRIPT), pageUrl, request.acceptArchives, waitedMs) ?: return null
    return WebResolverCapture(url, captureHeaders(request.headers, userAgent, pageUrl, cookieHeader(url), request.url, url))
}

private suspend fun WebResolverBrowserState.evaluate(script: String): String? =
    suspendCancellableCoroutine { continuation ->
        val run = evaluateScript
        if (run == null) continuation.resume(null) else run(script) { continuation.resume(it) }
    }

private suspend fun WebResolverBrowserState.cookieHeader(url: String): String? =
    suspendCancellableCoroutine { continuation ->
        val read = readCookieHeader
        if (read == null) continuation.resume(null) else read(url) { continuation.resume(it) }
    }
