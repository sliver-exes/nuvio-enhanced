package com.nuvio.app.features.webresolver

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.serialization.json.Json

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal actual fun WebResolverWebView(
    request: WebResolverRequest,
    state: WebResolverBrowserState,
    onCapture: (WebResolverCapture) -> Unit,
    modifier: Modifier,
) {
    val latestOnCapture = rememberUpdatedState(onCapture)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // File hosts often open the file in a new window; popups stay closed and the page itself navigates.
                settings.setSupportMultipleWindows(false)
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                request.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                    ?.let { settings.userAgentString = it.value }
                val cookies = CookieManager.getInstance()
                cookies.setAcceptCookie(true)
                cookies.setAcceptThirdPartyCookies(this, true)

                fun capture(url: String) {
                    stopLoading()
                    cookies.flush()
                    latestOnCapture.value(
                        WebResolverCapture(
                            url = url,
                            headers = captureHeaders(
                                pageHeaders = request.headers,
                                userAgent = settings.userAgentString,
                                referer = this.url,
                                cookie = cookies.getCookie(url),
                                sourceUrl = request.url,
                                targetUrl = url,
                            ),
                        ),
                    )
                }

                fun syncState(view: WebView) {
                    state.canGoBack = view.canGoBack()
                    state.title = view.title
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, webRequest: WebResourceRequest): Boolean {
                        val url = webRequest.url.toString()
                        // intent:, market: and other app schemes never leave the page view.
                        if (!isAllowedWebUrl(url)) return true
                        // A navigation straight to a video file; WebView reports no response type for it.
                        if (webRequest.isForMainFrame && (hasMediaFileName(url) || (request.acceptArchives && hasArchiveFileName(url)))) {
                            capture(url)
                            return true
                        }
                        return false
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        state.loading = true
                        syncState(view)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        state.loading = false
                        syncState(view)
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        syncState(view)
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView, title: String?) {
                        state.title = title
                    }

                    override fun onCreateWindow(
                        view: WebView,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: android.os.Message?,
                    ): Boolean = false
                }
                // Responses the WebView cannot show (attachments, binaries, video the page cannot play) land here.
                setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                    if (isAllowedWebUrl(url) && shouldCaptureResponse(WebNavigationResponse(url, mimeType, contentDisposition, canRender = false, isDownload = true, acceptArchives = request.acceptArchives))) {
                        capture(url)
                    }
                }
                state.goBackAction = { if (canGoBack()) goBack() }
                state.userAgent = settings.userAgentString
                state.currentUrl = { this.url }
                state.readCookieHeader = { target, deliver -> deliver(cookies.getCookie(target)) }
                state.evaluateScript = { script, deliver ->
                    // evaluateJavascript returns the result as JSON text; a string result arrives quoted and escaped.
                    evaluateJavascript(script) { raw ->
                        deliver(raw?.takeIf { it != "null" }?.let { runCatching { Json.decodeFromString<String>(it) }.getOrNull() })
                    }
                }
                loadUrl(request.url, request.headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) })
            }
        },
        onRelease = { webView ->
            webView.stopLoading()
            webView.destroy()
        },
    )
}
