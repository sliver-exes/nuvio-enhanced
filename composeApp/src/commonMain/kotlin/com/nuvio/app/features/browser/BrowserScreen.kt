package com.nuvio.app.features.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.core.ui.PlatformBackHandler
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.webresolver.WebResolverBrowserState
import com.nuvio.app.features.webresolver.WebResolverRequest
import com.nuvio.app.features.webresolver.WebResolverWebView
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_back
import nuvio.composeapp.generated.resources.action_close
import nuvio.composeapp.generated.resources.browser_address_hint
import nuvio.composeapp.generated.resources.browser_forward
import nuvio.composeapp.generated.resources.browser_go
import nuvio.composeapp.generated.resources.browser_title
import nuvio.composeapp.generated.resources.compose_action_reload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

private const val PAUSE_PAGE_MEDIA_SCRIPT =
    "(function(){document.querySelectorAll('video,audio').forEach(function(m){try{m.pause()}catch(e){}});return 'ok'})()"

private var cachedAdBlockList: AdBlockList? = null

private val adBlockLoad = Mutex()

/**
 * The bundled ad host list, read once (one caller at a time, off the main thread); an unreadable asset leaves
 * blocking off instead of failing the browser.
 */
internal suspend fun bundledAdBlockList(): AdBlockList {
    cachedAdBlockList?.let { return it }
    return adBlockLoad.withLock {
        cachedAdBlockList ?: withContext(Dispatchers.Default) {
            runCatching {
                // Both bundled lists as one set; an unreadable second list still leaves the first one working.
                val base = Res.readBytes(ADBLOCK_LIST_RESOURCE).decodeToString()
                val servers = runCatching { Res.readBytes(ADBLOCK_SERVERS_RESOURCE).decodeToString() }.getOrDefault("")
                AdBlockList.parseLayered(base, servers)
            }.getOrDefault(AdBlockList.Empty)
        }.also { cachedAdBlockList = it }
    }
}

/**
 * The in-app browser: a URL bar, back, forward, reload and close over the platform web view. It stays
 * open when a file is captured; the mirror controller (Part B) takes the capture and draws its pill and sheet.
 */
@Composable
internal fun BrowserScreen(
    startUrl: String?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** The player is on top: the page stays alive but Back is the player's, not the browser's. */
    hidden: Boolean = false,
    /** The title page the browser was opened from, for the artwork of its downloads (fork:poster:artwork). */
    titleContext: WebTitleContext? = null,
) {
    val tokens = MaterialTheme.nuvio
    val adBlock by produceState<AdBlockList?>(initialValue = cachedAdBlockList) { value = bundledAdBlockList() }
    val list = adBlock
    val request = remember(list, startUrl) {
        WebResolverRequest(
            url = startUrl ?: BROWSER_BLANK_PAGE,
            acceptArchives = true,
            browser = true,
            adBlock = list?.takeIf { it.size > 0 },
        )
    }
    val state = remember(request) { WebResolverBrowserState() }
    val scope = rememberCoroutineScope()
    val controller = remember(state) { BrowserMirrorController(scope, titleContext = titleContext).also { it.attach(state) } }
    DisposableEffect(state, controller) {
        state.onPageFinished = { controller.scanPage() }
        // "Open page" on a mirror row loads that page in this visible browser.
        BrowserPlayRequests.openPage = { url -> state.loadUrl(url) }
        onDispose {
            state.onPageFinished = null
            controller.dismiss()
            BrowserPlayRequests.openPage = null
        }
    }

    var address by remember(request) { mutableStateOf(startUrl.orEmpty()) }
    var editing by remember(request) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    // While the person is not typing, the bar follows the page (links, redirects, back).
    LaunchedEffect(state.title, state.loading, state.canGoBack) {
        if (!editing) address = state.currentUrl?.invoke()?.takeIf { it != BROWSER_BLANK_PAGE }.orEmpty()
    }
    fun submit() {
        val target = browserInputToUrl(address) ?: return
        address = target
        focusManager.clearFocus()
        state.loadUrl(target)
    }

    // The page stays alive under the player: stop whatever it was playing so two sounds never overlap.
    // The native view really disappears and the mirror dialog goes away while hidden (zero size alone leaves both drawn).
    SideEffect {
        state.hidden = hidden
        controller.setHidden(hidden)
    }
    LaunchedEffect(hidden) {
        if (hidden) state.evaluateScript?.invoke(PAUSE_PAGE_MEDIA_SCRIPT) {}
        // The script only reaches the top frame; this pauses every frame's media, and resumes it when the browser is back.
        state.setMediaPaused?.invoke(hidden)
    }

    PlatformBackHandler(enabled = !hidden) {
        if (state.exitFullscreen?.invoke() == true) return@PlatformBackHandler
        if (state.canGoBack) state.goBack() else onClose()
    }

    Box(modifier = modifier.fillMaxSize().clipToBounds().background(tokens.colors.background)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = NuvioTokens.Space.s4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BarIcon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(Res.string.action_back), state.canGoBack) { state.goBack() }
                BarIcon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(Res.string.browser_forward), state.canGoForward) { state.goForward() }
                BarIcon(Icons.Rounded.Refresh, stringResource(Res.string.compose_action_reload), true) { state.reload() }
                Text(
                    text = state.title?.takeIf { it.isNotBlank() } ?: stringResource(Res.string.browser_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = tokens.colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = NuvioTokens.Space.s8),
                )
                BarIcon(Icons.Rounded.Close, stringResource(Res.string.action_close), true, onClose)
            }
            val fieldShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = NuvioTokens.Space.s8, vertical = NuvioTokens.Space.s4)
                    .heightIn(min = 44.dp)
                    .clip(fieldShape)
                    .background(tokens.colors.surfaceSheet.copy(alpha = 0.6f))
                    .border(1.dp, tokens.colors.borderDefault, fieldShape)
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (address.isEmpty()) {
                        Text(
                            text = stringResource(Res.string.browser_address_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = address,
                        onValueChange = { address = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = tokens.colors.textPrimary),
                        cursorBrush = SolidColor(tokens.colors.accent),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { submit() }),
                        modifier = Modifier.fillMaxWidth().onFocusChanged { editing = it.isFocused },
                    )
                }
                Text(
                    text = stringResource(Res.string.browser_go),
                    style = MaterialTheme.typography.labelLarge,
                    color = tokens.colors.accent,
                    modifier = Modifier
                        .clickable { submit() }
                        .padding(horizontal = NuvioTokens.Space.s14, vertical = NuvioTokens.Space.s12),
                )
            }
            Box(modifier = Modifier.fillMaxWidth()) {
                if (state.loading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)
                }
            }
            // The page view waits for the list so the first request is already filtered.
            if (list != null) {
                WebResolverWebView(
                    request = request,
                    state = state,
                    onCapture = { capture -> controller.onCapture(capture) },
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    hidden = hidden,
                )
            } else {
                Box(modifier = Modifier.fillMaxWidth().weight(1f))
            }
        }
        if (!hidden) {
            BrowserMirrorPill(controller, Modifier.align(Alignment.BottomCenter))
            BrowserMirrorSheet(controller)
        }
    }
}

@Composable
private fun BarIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tokens = MaterialTheme.nuvio
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (enabled) tokens.colors.textPrimary else tokens.colors.textDisabled,
        )
    }
}
