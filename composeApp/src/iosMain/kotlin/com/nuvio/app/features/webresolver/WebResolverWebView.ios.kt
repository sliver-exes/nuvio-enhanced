package com.nuvio.app.features.webresolver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSError
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLResponse
import platform.Foundation.NSURLRequestUseProtocolCachePolicy
import platform.Foundation.setValue
import platform.Foundation.valueForHTTPHeaderField
import platform.WebKit.WKContentRuleList
import platform.WebKit.WKContentRuleListStore
import platform.WebKit.WKDownload
import platform.WebKit.WKDownloadDelegateProtocol
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationTypeLinkActivated
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKNavigationResponsePolicy
import platform.WebKit.WKUIDelegateProtocol
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWindowFeatures
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject
import com.nuvio.app.features.browser.AdBlockList
import com.nuvio.app.features.browser.BROWSER_BLANK_PAGE
import com.nuvio.app.features.fork.ForkBrowserScripts
import com.nuvio.app.features.fork.PopupAction
import com.nuvio.app.features.fork.popupAction
import platform.Foundation.NSURLRequest

/** Sent when the request names no user agent, so the captured request can carry the one the page saw. */
private const val IOS_SAFARI_USER_AGENT =
    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) " +
        "Version/17.0 Mobile/15E148 Safari/604.1"

private const val PAGE_LOAD_TIMEOUT_SECONDS = 60.0

/** window.open works within about a second of a touch or click and returns null otherwise, so only script-only popups (ads) are blocked. */
private const val POPUP_GUARD_SCRIPT =
    "(function(){var t=0;var m=function(){t=Date.now();};" +
        "['touchstart','touchend','mousedown','click'].forEach(function(n){window.addEventListener(n,m,true);});" +
        "var o=window.open;window.open=function(){return Date.now()-t<1000?o.apply(window,arguments):null;};})();"

@OptIn(ExperimentalForeignApi::class)
@Composable
internal actual fun WebResolverWebView(
    request: WebResolverRequest,
    state: WebResolverBrowserState,
    onCapture: (WebResolverCapture) -> Unit,
    modifier: Modifier,
) {
    val latestOnCapture = rememberUpdatedState(onCapture)
    val userAgent = request.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        ?: IOS_SAFARI_USER_AGENT
    val delegate = remember(request) {
        WebResolverNavigationDelegate(
            pageHeaders = request.headers,
            sourceUrl = request.url,
            acceptArchives = request.acceptArchives,
            userAgent = userAgent,
            state = state,
            adBlock = request.adBlock?.takeIf { request.browser },
            browser = request.browser,
            onCapture = { latestOnCapture.value(it) },
        )
    }
    val webView = remember(request) {
        WKWebView(
            frame = CGRectZero.readValue(),
            configuration = WKWebViewConfiguration().apply {
                websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                preferences.javaScriptCanOpenWindowsAutomatically = false
                if (request.browser && request.adBlock != null) {
                    // fork:browser:cosmetic: hides ad slots and in-page-push overlays.
                    userContentController.addUserScript(
                        WKUserScript(
                            source = ForkBrowserScripts.COSMETIC_SCRIPT,
                            injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                            forMainFrameOnly = true,
                        ),
                    )
                }
                userContentController.addUserScript(
                    WKUserScript(
                        source = POPUP_GUARD_SCRIPT,
                        injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                        forMainFrameOnly = false,
                    ),
                )
            },
        ).apply {
            customUserAgent = userAgent
            state.userAgent = userAgent
            navigationDelegate = delegate
            UIDelegate = delegate
            state.goBackAction = { if (canGoBack) goBack() }
            state.goForwardAction = { if (canGoForward) goForward() }
            state.reloadAction = { reload() }
            state.stopAction = { stopLoading() }
            // iOS 15+; the app's deployment target is 16.1.
            state.setMediaPaused = { paused -> setAllMediaPlaybackSuspended(paused, null) }
            state.loadUrlAction = { target -> loadWebPage(this, target, emptyMap()) }
            if (request.browser && request.url != BROWSER_BLANK_PAGE) state.typedUrl = request.url
            state.currentUrl = { URL?.absoluteString }
            state.readCookieHeader = { target, deliver ->
                readCookieHeader(configuration.websiteDataStore, NSURL.URLWithString(target)?.host.orEmpty(), deliver)
            }
            state.evaluateScript = { script, deliver ->
                evaluateJavaScript(script) { result, _ -> deliver(result as? String) }
            }
            val firstLoad = {
                if (request.url == BROWSER_BLANK_PAGE) {
                    // The empty browser shows nothing until an address is typed; no navigation callback fires for it.
                    state.loading = false
                } else {
                    loadWebPage(this, request.url, request.headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) })
                }
            }
            val adBlock = request.adBlock?.takeIf { request.browser }
            if (adBlock == null) {
                firstLoad()
            } else {
                // The rule list is compiled once per list content and cached by its hash; the first page waits for it.
                installAdBlockRules(configuration, adBlock, onReady = firstLoad)
            }
        }
    }

    DisposableEffect(webView) {
        onDispose {
            webView.stopLoading()
            webView.navigationDelegate = null
        }
    }

    UIKitView(
        factory = { webView },
        modifier = modifier,
    )
}

/**
 * Keeps the page view on web pages and watches every response: one that is the file (video, a
 * download, a type WebKit cannot show) is cancelled and handed back with the page's cookies.
 */
@OptIn(ExperimentalForeignApi::class)
private class WebResolverNavigationDelegate(
    private val pageHeaders: Map<String, String>,
    private val sourceUrl: String,
    private val acceptArchives: Boolean,
    private val userAgent: String,
    private val state: WebResolverBrowserState,
    private val adBlock: AdBlockList?,
    private val browser: Boolean,
    private val onCapture: (WebResolverCapture) -> Unit,
) : NSObject(), WKNavigationDelegateProtocol, WKDownloadDelegateProtocol, WKUIDelegateProtocol {

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit,
    ) {
        val urlRequest = decidePolicyForNavigationAction.request
        val url = urlRequest.URL?.absoluteString.orEmpty()
        when {
            // intent-like schemes (itms-apps:, tel:, custom app links) never leave the page view.
            !isAllowedWebUrl(url) -> decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
            // A redirect hop or script navigation to a listed ad host; the typed site is never blocked.
            adBlock?.shouldBlock(url, state.typedUrl) == true -> decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
            // <a download>: WebKit turns it into a WKDownload; didBecomeDownload below reads its size and name.
            browser && decidePolicyForNavigationAction.shouldPerformDownload ->
                decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyDownload)
            // A link that wants a new window (target=_blank) loads in this view instead. The browser does that
            // only for a link the person tapped; any other new window (a script popup) is dropped.
            decidePolicyForNavigationAction.targetFrame == null -> {
                decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
                if (!browser) {
                    webView.loadRequest(urlRequest)
                } else if (decidePolicyForNavigationAction.navigationType == WKNavigationTypeLinkActivated) {
                    // fork:browser:popup: a tapped target=_blank link of this site opens here; a file or another site's link only becomes a candidate.
                    openPopup(webView, urlRequest)
                }
            }
            else -> decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
        }
    }

    /**
     * window.open from a page script. Without a UI delegate WebKit drops it, which is how a file host's Download
     * button (a script that opens the file link in a new window) did nothing. WebKit only calls this for a window
     * opened within a user gesture (javaScriptCanOpenWindowsAutomatically is off), so the link loads in this view,
     * where the capture below takes the file; nothing opens a second web view.
     */
    override fun webView(
        webView: WKWebView,
        createWebViewWithConfiguration: WKWebViewConfiguration,
        forNavigationAction: WKNavigationAction,
        windowFeatures: WKWindowFeatures,
    ): WKWebView? {
        if (browser) openPopup(webView, forNavigationAction.request) // fork:browser:popup
        return null
    }

    /** The one popup rule (see popupAction): same-site loads here, a file or another site's link is only a candidate, an ad is dropped. */
    private fun openPopup(webView: WKWebView, urlRequest: NSURLRequest) {
        val url = urlRequest.URL?.absoluteString.orEmpty()
        when (popupAction(url, webView.URL?.absoluteString, state.typedUrl, adBlock, acceptArchives)) {
            PopupAction.Drop -> Unit
            PopupAction.LoadHere -> webView.loadRequest(urlRequest)
            PopupAction.FileCandidate -> emitCandidate(webView, url, silent = false)
            PopupAction.Candidate -> emitCandidate(webView, url, silent = true)
        }
    }

    private fun emitCandidate(webView: WKWebView, url: String, silent: Boolean) {
        val referer = webView.URL?.absoluteString
        readCookieHeader(webView.configuration.websiteDataStore, NSURL.URLWithString(url)?.host.orEmpty()) { cookie ->
            onCapture(
                WebResolverCapture(
                    url = url,
                    headers = captureHeaders(
                        pageHeaders = pageHeaders,
                        userAgent = userAgent,
                        referer = referer,
                        cookie = cookie,
                        sourceUrl = sourceUrl,
                        targetUrl = url,
                    ),
                    silent = silent,
                ),
            )
        }
    }

    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationResponse: WKNavigationResponse,
        decisionHandler: (WKNavigationResponsePolicy) -> Unit,
    ) {
        val response = decidePolicyForNavigationResponse.response
        val url = response.URL?.absoluteString.orEmpty()
        val disposition = (response as? NSHTTPURLResponse)?.valueForHTTPHeaderField("Content-Disposition")
        val isFile = shouldCaptureResponse(
            WebNavigationResponse(
                url = url,
                mimeType = response.MIMEType,
                contentDisposition = disposition,
                canRender = decidePolicyForNavigationResponse.canShowMIMEType,
                isMainFrame = decidePolicyForNavigationResponse.forMainFrame,
                acceptArchives = acceptArchives,
            ),
        )
        if (!isFile || !isAllowedWebUrl(url)) {
            decisionHandler(WKNavigationResponsePolicy.WKNavigationResponsePolicyAllow)
            return
        }
        decisionHandler(WKNavigationResponsePolicy.WKNavigationResponsePolicyCancel)
        val referer = webView.URL?.absoluteString
        val host = response.URL?.host.orEmpty()
        readCookieHeader(webView.configuration.websiteDataStore, host) { cookie ->
            onCapture(
                WebResolverCapture(
                    url = url,
                    headers = captureHeaders(
                        pageHeaders = pageHeaders,
                        userAgent = userAgent,
                        referer = referer,
                        cookie = cookie,
                        sourceUrl = sourceUrl,
                        targetUrl = url,
                    ),
                    sizeBytes = response.expectedContentLength.takeIf { it > 0 },
                    fileName = contentDispositionFileName(disposition),
                ),
            )
        }
    }

    /** An <a download> link became a WKDownload: read its response header, then drop the transfer. */
    override fun webView(webView: WKWebView, navigationAction: WKNavigationAction, didBecomeDownload: WKDownload) {
        didBecomeDownload.delegate = this
    }

    override fun webView(webView: WKWebView, navigationResponse: WKNavigationResponse, didBecomeDownload: WKDownload) {
        didBecomeDownload.delegate = this
    }

    override fun download(
        download: WKDownload,
        decideDestinationUsingResponse: NSURLResponse,
        suggestedFilename: String,
        completionHandler: (NSURL?) -> Unit,
    ) {
        // No destination and a cancel: nothing is written; the app downloads it itself through its own queue.
        completionHandler(null)
        download.cancel(null)
        val url = decideDestinationUsingResponse.URL?.absoluteString ?: download.originalRequest?.URL?.absoluteString.orEmpty()
        if (!isAllowedWebUrl(url)) return
        val webView = download.webView
        val referer = webView?.URL?.absoluteString
        val store = webView?.configuration?.websiteDataStore ?: return
        readCookieHeader(store, decideDestinationUsingResponse.URL?.host.orEmpty()) { cookie ->
            onCapture(
                WebResolverCapture(
                    url = url,
                    headers = captureHeaders(
                        pageHeaders = pageHeaders,
                        userAgent = userAgent,
                        referer = referer,
                        cookie = cookie,
                        sourceUrl = sourceUrl,
                        targetUrl = url,
                    ),
                    sizeBytes = decideDestinationUsingResponse.expectedContentLength.takeIf { it > 0 },
                    fileName = suggestedFilename.takeIf { it.isNotBlank() },
                ),
            )
        }
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didStartProvisionalNavigation: WKNavigation?) {
        state.loading = true
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didFinishNavigation: WKNavigation?) {
        state.loading = false
        state.canGoBack = webView.canGoBack
        state.title = webView.title
        state.canGoForward = webView.canGoForward
        state.onPageFinished?.invoke()
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didCommitNavigation: WKNavigation?) {
        state.canGoBack = webView.canGoBack
        state.canGoForward = webView.canGoForward
        state.title = webView.title
    }
}

/** Loads [url] in [webView] with [headers]; nothing happens for an address Foundation cannot parse. */
@OptIn(ExperimentalForeignApi::class)
private fun loadWebPage(webView: WKWebView, url: String, headers: Map<String, String>) {
    val target = NSURL.URLWithString(url) ?: return
    val pageRequest = NSMutableURLRequest(
        uRL = target,
        cachePolicy = NSURLRequestUseProtocolCachePolicy,
        timeoutInterval = PAGE_LOAD_TIMEOUT_SECONDS,
    )
    headers.forEach { (name, value) -> pageRequest.setValue(value, forHTTPHeaderField = name) }
    webView.loadRequest(pageRequest)
}

/**
 * Adds the ad rule list to [configuration]: looked up by the list's hash first, compiled only when the
 * store does not hold it yet. [onReady] runs once either way (a failed compile just loads without blocking).
 */
private fun installAdBlockRules(configuration: WKWebViewConfiguration, list: AdBlockList, onReady: () -> Unit) {
    val identifier = "nuvio-adblock-${list.hash}"
    val store = WKContentRuleListStore.defaultStore()
    if (store == null) {
        onReady()
        return
    }
    fun attach(rules: WKContentRuleList?) {
        if (rules != null) configuration.userContentController.addContentRuleList(rules)
        onReady()
    }
    store.lookUpContentRuleListForIdentifier(identifier) { cached: WKContentRuleList?, _: NSError? ->
        if (cached != null) {
            attach(cached)
        } else {
            // fork:browser:adblock-lists: the full list is large; compiling it once can take a while, so the first page
            // does not wait for it. The navigation rules (listed hops, popups) already work; the rule list joins when
            // compiled and is found by its hash from then on.
            onReady()
            store.compileContentRuleListForIdentifier(identifier, list.contentRuleListJson()) { compiled: WKContentRuleList?, _: NSError? ->
                if (compiled != null) configuration.userContentController.addContentRuleList(compiled)
            }
        }
    }
}

/** Cookie header value the store holds for [host], or null; the stored cookies are read asynchronously. */
private fun readCookieHeader(store: WKWebsiteDataStore, host: String, deliver: (String?) -> Unit) {
    store.httpCookieStore.getAllCookies { cookies ->
        val stored = cookies.orEmpty().mapNotNull { it as? NSHTTPCookie }
            .map { Triple(it.domain, it.name, it.value) }
        deliver(cookieHeaderFor(host, stored))
    }
}
