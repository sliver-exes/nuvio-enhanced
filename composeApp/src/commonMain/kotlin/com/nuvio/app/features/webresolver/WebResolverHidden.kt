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
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

private const val DOM_POLL_INTERVAL_MS = 1_000L

private class PendingHiddenResolve(
    val request: WebResolverRequest,
    val http: WebResolverHttp,
    val result: CompletableDeferred<WebResolverCapture?>,
)

/**
 * Tier 2: the page loaded in an invisible 1x1 web view that stays attached to the window (a detached
 * view stops running timers). No clicks happen. The view's own navigation capture (the shared
 * [shouldCaptureResponse] rule) ends it, and so does a DOM link, polled every second and probed like
 * the HTTP tier's candidates. The view is drawn by [Content] in the app's root layout.
 */
internal object HiddenWebResolverHost {
    private var pending by mutableStateOf<PendingHiddenResolve?>(null)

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
                val pageUrl = state.currentUrl?.invoke() ?: continue
                val refs = state.evaluate(DOM_SCAN_SCRIPT).let(::parseDomScan)
                val fresh = rankCandidateUrls(refs, pageUrl).filter { probed.add(it) }
                if (fresh.isEmpty()) continue
                val cookie = state.cookieHeader(pageUrl)
                probeCandidates(fresh, current.request.headers, pageUrl, cookie, current.http, current.request.url)
                    ?.let { current.result.complete(it) }
            }
        }
    }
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
