package com.nuvio.app.features.webresolver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.browser.BrowserOverlayState
import com.nuvio.app.features.browser.BrowserMirrorController
import com.nuvio.app.features.browser.BrowserMirrorSheet
import com.nuvio.app.features.browser.BrowserScreen
import com.nuvio.app.features.browser.WebTitleContext

private class PendingWebResolver(
    val request: WebResolverRequest,
    val onCaptured: (WebResolverCapture) -> Unit,
    val onClosed: () -> Unit,
)

private class PendingAutomaticResolve(
    val request: WebResolverRequest,
    val onResult: (WebResolverCapture?) -> Unit,
    val onCancel: () -> Unit,
)

/**
 * Opens the in-app browser above the whole app, so the player and the downloads list use the same
 * screen. One page is open at a time; the host composable is drawn once in the app's root layout.
 */
internal object WebResolverHost {
    private var pending by mutableStateOf<PendingWebResolver?>(null)
    private var resolving by mutableStateOf<PendingAutomaticResolve?>(null)
    private val browser = BrowserOverlayState()

    /** Opens the general in-app browser, on [url] when given and on a blank page otherwise. */
    fun openBrowser(url: String? = null, title: WebTitleContext? = null) { // fork:poster:artwork
        browser.open(url, title)
    }

    private var finding by mutableStateOf<String?>(null)
    private var findingTitle: WebTitleContext? = null // fork:poster:artwork

    /**
     * A web page link (a file host's page): the app first looks for the direct file by itself behind a
     * "Finding direct link..." sheet, and only when that fails offers the visible browser.
     */
    fun findDirectLink(url: String, title: WebTitleContext? = null) { // fork:poster:artwork
        findingTitle = title
        finding = url
    }

    /** Closes the in-app browser for good. */
    fun closeBrowser() {
        browser.close()
    }

    /** Play in the browser: the page stays alive out of sight while the player is on top, and comes back after it. */
    fun hideBrowserForPlayback() {
        browser.hideForPlayback()
    }

    /** Tells the host whether the player route is on top, so a hidden browser can return when it is left. */
    fun onPlayerRouteChanged(playerOpen: Boolean) {
        browser.onPlayerOpen(playerOpen)
    }

    /**
     * Runs the automatic tiers (plain HTTP, then a hidden page view) behind a compact "Resolving
     * link..." indicator. [onResult] gets the file, or null when no tier found it and the caller should
     * offer the visible browser; [onCancel] runs when the person stops it.
     */
    fun resolveAutomatically(
        request: WebResolverRequest,
        onResult: (WebResolverCapture?) -> Unit,
        onCancel: () -> Unit = {},
    ) {
        // A second request replaces the first: tell the first caller it was cancelled, or it waits forever.
        val replaced = resolving
        resolving = PendingAutomaticResolve(request, onResult, onCancel)
        replaced?.onCancel?.invoke()
    }

    /** Stops a running automatic resolve without calling its callbacks (its owner went away). */
    fun cancelAutomaticResolve() {
        resolving = null
    }

    /** Opens [request]. [onCaptured] gets the file the page led to; [onClosed] runs when the person leaves without one. */
    fun open(
        request: WebResolverRequest,
        onCaptured: (WebResolverCapture) -> Unit,
        onClosed: () -> Unit = {},
    ) {
        // Same for the visible browser: the replaced page's owner hears that it closed without a file.
        val replaced = pending
        pending = PendingWebResolver(request, onCaptured, onClosed)
        replaced?.onClosed?.invoke()
    }

    @Composable
    fun Content(modifier: Modifier = Modifier.fillMaxSize()) {
        HiddenWebResolverHost.Content()
        resolving?.let { job ->
            LaunchedEffect(job) {
                val capture = runAutomaticTiers(job.request, defaultWebResolverTiers())
                if (resolving === job) resolving = null
                job.onResult(capture)
            }
            Box(modifier = modifier, contentAlignment = Alignment.BottomCenter) {
                WebResolverResolvingPill(onCancel = {
                    if (resolving === job) resolving = null
                    job.onCancel()
                })
            }
        }
        finding?.let { url ->
            val scope = rememberCoroutineScope()
            val finder = remember(url) { BrowserMirrorController(scope, titleContext = findingTitle).also { it.findDirectLink(url) } }
            val finderState by finder.state.collectAsState()
            BrowserMirrorSheet(finder)
            if (!finderState.sheetOpen) LaunchedEffect(finder) { if (finding == url) finding = null }
        }
        LaunchedEffect(browser.hidden, browser.opening) { browser.watchPlayerStart() }
        browser.opening?.let { opening ->
            // One composition per opening: a new page while a browser is open gets its own web view and state.
            key(opening) {
                BrowserScreen(
                    startUrl = opening.url,
                    onClose = { if (browser.opening === opening) browser.close() },
                    // Hidden = zero size and an invisible native view, still composed: the web view is never recreated, so the page is not reloaded.
                    modifier = if (browser.hidden) Modifier.size(0.dp) else modifier,
                    hidden = browser.hidden,
                    titleContext = opening.title, // fork:poster:artwork
                )
            }
        }
        val current = pending ?: return
        WebResolverScreen(
            request = current.request,
            onCaptured = { capture ->
                pending = null
                current.onCaptured(capture)
            },
            onClose = {
                pending = null
                current.onClosed()
            },
            modifier = modifier,
        )
    }
}
