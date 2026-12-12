package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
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
            webResolverOffer = WebResolverOffer(WebResolverRequest(failedUrl, headers), message)
        } else {
            showEngineError(message)
        }
    }
    return true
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
