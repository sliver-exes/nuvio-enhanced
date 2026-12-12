package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.nuvio.app.features.webresolver.WebResolverCapture
import com.nuvio.app.features.webresolver.WebResolverOffer
import com.nuvio.app.features.webresolver.WebResolverRequest
import com.nuvio.app.features.webresolver.WebResolverHost
import com.nuvio.app.features.webresolver.WebResolverSheet
import com.nuvio.app.features.webresolver.probeLandingPage
import kotlinx.coroutines.launch

/**
 * Called when the engine gave up on the playing source with [message]. The server is asked what the
 * source is: a web page (a file host's landing page) becomes an offer to open it, anything else shows
 * [message] as the error. Returns `true` because either way the outcome is applied here, after the check.
 */
internal fun PlayerScreenRuntime.offerWebResolver(message: String): Boolean {
    val failedUrl = activeSourceUrl
    val headers = activeSourceHeaders
    if (failedUrl.isBlank() || webResolverOffer != null) return webResolverOffer != null
    scope.launch {
        if (activeSourceUrl != failedUrl) return@launch
        if (probeLandingPage(failedUrl, headers)) {
            resolveLandingPage(WebResolverOffer(WebResolverRequest(failedUrl, headers), message))
        } else {
            showEngineError(message)
        }
    }
    return true
}

/**
 * Tries the automatic tiers on a landing page before asking the person to click through it. While
 * they run the offer is held with its browser flag set (no sheet, no second probe); a capture plays,
 * a miss shows the sheet, and cancelling shows the engine error.
 */
private fun PlayerScreenRuntime.resolveLandingPage(offer: WebResolverOffer) {
    webResolverOffer = offer.copy(browserOpen = true)
    WebResolverHost.resolveAutomatically(
        request = offer.request,
        onResult = { capture ->
            if (capture != null) playWebResolverCapture(capture) else webResolverOffer = offer
        },
        onCancel = {
            webResolverOffer = null
            showEngineError(offer.message)
        },
    )
}

/** Plays the file the page led to in place of the failed page link. */
private fun PlayerScreenRuntime.playWebResolverCapture(capture: WebResolverCapture) {
    val resumeMs = playbackSnapshot.positionMs.coerceAtLeast(0L)
    webResolverOffer = null
    errorMessage = null
    activeSourceHeaders = sanitizePlaybackHeaders(capture.headers)
    activeSourceUrl = capture.url
    activeInitialPositionMs = resumeMs
    activeInitialProgressFraction = null
}

/** The compact prompt for the current [PlayerScreenRuntime.webResolverOffer]; Open continues in the app's browser screen. */
@Composable
internal fun PlayerScreenRuntime.WebResolverOverlay() {
    // The player owns a running automatic resolve; leaving the screen stops it.
    DisposableEffect(Unit) { onDispose { WebResolverHost.cancelAutomaticResolve() } }
    val offer = webResolverOffer?.takeUnless { it.browserOpen } ?: return
    fun decline() {
        val message = webResolverOffer?.message
        webResolverOffer = null
        showEngineError(message)
    }
    WebResolverSheet(
        onOpen = {
            webResolverOffer = offer.copy(browserOpen = true)
            WebResolverHost.open(
                request = offer.request,
                onCaptured = { playWebResolverCapture(it) },
                onClosed = { decline() },
            )
        },
        onDismiss = { if (webResolverOffer?.browserOpen != true) decline() },
    )
}
