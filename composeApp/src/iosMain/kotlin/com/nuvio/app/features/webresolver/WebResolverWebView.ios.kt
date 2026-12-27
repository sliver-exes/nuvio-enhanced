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
import platform.Foundation.NSHTTPCookie
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestUseProtocolCachePolicy
import platform.Foundation.setValue
import platform.Foundation.valueForHTTPHeaderField
import platform.WebKit.WKNavigation
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationResponse
import platform.WebKit.WKNavigationResponsePolicy
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.WebKit.WKWebsiteDataStore
import platform.darwin.NSObject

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
            onCapture = { latestOnCapture.value(it) },
        )
    }
    val webView = remember(request) {
        WKWebView(
            frame = CGRectZero.readValue(),
            configuration = WKWebViewConfiguration().apply {
                websiteDataStore = WKWebsiteDataStore.defaultDataStore()
                preferences.javaScriptCanOpenWindowsAutomatically = false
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
            state.goBackAction = { if (canGoBack) goBack() }
            state.currentUrl = { URL?.absoluteString }
            state.readCookieHeader = { target, deliver ->
                readCookieHeader(configuration.websiteDataStore, NSURL.URLWithString(target)?.host.orEmpty(), deliver)
            }
            state.evaluateScript = { script, deliver ->
                evaluateJavaScript(script) { result, _ -> deliver(result as? String) }
            }
            NSURL.URLWithString(request.url)?.let { url ->
                val pageRequest = NSMutableURLRequest(
                    uRL = url,
                    cachePolicy = NSURLRequestUseProtocolCachePolicy,
                    timeoutInterval = PAGE_LOAD_TIMEOUT_SECONDS,
                )
                request.headers
                    .filterKeys { !it.equals("User-Agent", ignoreCase = true) }
                    .forEach { (name, value) -> pageRequest.setValue(value, forHTTPHeaderField = name) }
                loadRequest(pageRequest)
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
    private val onCapture: (WebResolverCapture) -> Unit,
) : NSObject(), WKNavigationDelegateProtocol {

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
            // A link that wants a new window (target=_blank) loads in this view instead.
            // A link that wants a new window (target=_blank, or window.open the page script lets through after a tap) loads in this view.
            decidePolicyForNavigationAction.targetFrame == null -> {
                decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
                webView.loadRequest(urlRequest)
            }
            else -> decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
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
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, didCommitNavigation: WKNavigation?) {
        state.canGoBack = webView.canGoBack
        state.title = webView.title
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
