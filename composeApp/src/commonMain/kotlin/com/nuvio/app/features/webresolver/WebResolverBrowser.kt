package com.nuvio.app.features.webresolver

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.web_resolver_loading
import nuvio.composeapp.generated.resources.web_resolver_waiting
import org.jetbrains.compose.resources.stringResource

/** What the platform web view reports to the screen around it. */
internal class WebResolverBrowserState {
    var canGoBack by mutableStateOf(false)
    var title by mutableStateOf<String?>(null)
    var loading by mutableStateOf(true)

    /** Set by the platform web view; steps back one page when [canGoBack]. */
    var goBackAction: (() -> Unit)? = null

    /** Set by the platform web view; runs a script in the page and reports its string result (null on failure). */
    var evaluateScript: ((String, (String?) -> Unit) -> Unit)? = null

    /** Set by the platform web view; the User-Agent it sends, handed on with a file found in the page. */
    var userAgent: String? = null

    /** Set by the platform web view; the address of the page it shows now. */
    var currentUrl: (() -> String?)? = null

    /** Set by the platform web view; reports the Cookie header value its store holds for a URL (null for none). */
    var readCookieHeader: ((String, (String?) -> Unit) -> Unit)? = null

    /** True when the page can step forward. */
    var canGoForward by mutableStateOf(false)

    /** True while the browser is out of sight under the player: the platform web view is made invisible. */
    var hidden by mutableStateOf(false)

    /** Set by the platform web view; leaves a fullscreen page video. Returns true when one was showing. */
    var exitFullscreen: (() -> Boolean)? = null

    /** The address the person typed or opened last; ad blocking never touches that site. */
    var typedUrl: String? = null

    /** Set by the platform web view; steps forward one page when [canGoForward]. */
    var goForwardAction: (() -> Unit)? = null

    /** Set by the platform web view; reloads the current page. */
    var reloadAction: (() -> Unit)? = null

    /** Set by the platform web view; true really pauses all media of the page, iframes included, false lets it run again. */
    var setMediaPaused: ((Boolean) -> Unit)? = null

    /** Set by the platform web view; stops a page that is still loading. */
    var stopAction: (() -> Unit)? = null

    /** Set by the platform web view; opens an address typed in the browser's bar. */
    var loadUrlAction: ((String) -> Unit)? = null

    /** Set by the platform web view; called after each page finished loading. */
    var onPageFinished: (() -> Unit)? = null

    fun goBack() {
        goBackAction?.invoke()
    }

    fun goForward() {
        goForwardAction?.invoke()
    }

    fun reload() {
        reloadAction?.invoke()
    }

    fun stopLoading() {
        stopAction?.invoke()
    }

    /** Opens [url] as the typed page. */
    fun loadUrl(url: String) {
        typedUrl = url
        loadUrlAction?.invoke(url)
    }
}

/**
 * The platform web view for [request]: pages only (no popups, no non-http(s) schemes). It calls
 * [onCapture] once, with the file's address and headers, when a navigation turns out to be the file.
 */
@Composable
internal expect fun WebResolverWebView(
    request: WebResolverRequest,
    state: WebResolverBrowserState,
    onCapture: (WebResolverCapture) -> Unit,
    modifier: Modifier,
    hidden: Boolean = false,
)

/**
 * Full-screen in-app browser for a source that answered with a landing page. Back steps through the
 * pages, Close leaves; the first captured file is handed to [onCaptured] and the browser is closed.
 */
@Composable
internal fun WebResolverScreen(
    request: WebResolverRequest,
    onCaptured: (WebResolverCapture) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = MaterialTheme.nuvio
    val state = remember(request) { WebResolverBrowserState() }
    var captured by remember(request) { mutableStateOf(false) }

    // The page may play its video inline without ever navigating to it: take what the page itself loaded, no extra requests.
    LaunchedEffect(request) {
        var waitedMs = 0L
        while (!captured) {
            delay(1_000L)
            waitedMs += 1_000L
            state.loadedFileCapture(request, waitedMs)?.let { capture ->
                if (!captured) {
                    captured = true
                    onCaptured(capture)
                }
            }
        }
    }

    PlatformBackHandler(enabled = true) {
        if (state.canGoBack) state.goBack() else onClose()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.colors.background),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = NuvioTokens.Space.s4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { state.goBack() }, enabled = state.canGoBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(Res.string.action_back),
                    tint = if (state.canGoBack) tokens.colors.textPrimary else tokens.colors.textDisabled,
                )
            }
            Text(
                text = state.title?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.web_resolver_loading),
                style = MaterialTheme.typography.titleMedium,
                color = tokens.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(Res.string.action_close),
                    tint = tokens.colors.textPrimary,
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            if (state.loading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)
            }
        }
        Text(
            text = stringResource(Res.string.web_resolver_waiting),
            style = MaterialTheme.typography.bodySmall,
            color = tokens.colors.textSecondary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = NuvioTokens.Space.s8, vertical = NuvioTokens.Space.s4),
        )
        WebResolverWebView(
            request = request,
            state = state,
            onCapture = { capture ->
                if (!captured) {
                    captured = true
                    onCaptured(capture)
                }
            },
            modifier = Modifier.fillMaxWidth().weight(1f),
        )
    }
}
