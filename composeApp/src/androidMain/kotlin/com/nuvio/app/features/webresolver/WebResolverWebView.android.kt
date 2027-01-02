package com.nuvio.app.features.webresolver

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.nuvio.app.features.browser.BROWSER_BLANK_PAGE
import com.nuvio.app.features.fork.ForkBrowserScripts
import com.nuvio.app.features.fork.PopupAction
import com.nuvio.app.features.fork.popupAction
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream

/** A page video shown fullscreen: [leave] takes its window view away and tells the page it was closed (once). */
private class FullscreenVideo(
    private val decor: ViewGroup,
    private val holder: FrameLayout,
    private val callback: WebChromeClient.CustomViewCallback,
) {
    var left = false
        private set

    fun leave() {
        if (left) return
        left = true
        decor.removeView(holder)
        callback.onCustomViewHidden()
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal actual fun WebResolverWebView(
    request: WebResolverRequest,
    state: WebResolverBrowserState,
    onCapture: (WebResolverCapture) -> Unit,
    modifier: Modifier,
    hidden: Boolean,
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
                // The browser lets a target=_blank link open after a tap (see onCreateWindow); scripts never do.
                settings.setSupportMultipleWindows(request.browser)
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                request.headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                    ?.let { settings.userAgentString = it.value }
                val cookies = CookieManager.getInstance()
                cookies.setAcceptCookie(true)
                cookies.setAcceptThirdPartyCookies(this, true)

                val adBlock = request.adBlock?.takeIf { request.browser }
                if (request.browser && request.url != BROWSER_BLANK_PAGE) state.typedUrl = request.url

                fun capture(url: String, sizeBytes: Long? = null, fileName: String? = null) {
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
                            sizeBytes = sizeBytes,
                            fileName = fileName,
                        ),
                    )
                }

                // A link a popup asked for: it joins the file finder's candidates, the page view is left alone. // fork:browser:popup
                fun candidate(url: String, silent: Boolean) {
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
                            silent = silent,
                        ),
                    )
                }

                var fullscreen: FullscreenVideo? = null

                fun injectCosmetics(view: WebView) { // fork:browser:cosmetic
                    if (adBlock != null) view.evaluateJavascript(ForkBrowserScripts.COSMETIC_SCRIPT, null)
                }

                fun syncState(view: WebView) {
                    state.canGoBack = view.canGoBack()
                    state.canGoForward = view.canGoForward()
                    state.title = view.title
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, webRequest: WebResourceRequest): Boolean {
                        val url = webRequest.url.toString()
                        // intent:, market: and other app schemes never leave the page view.
                        if (!isAllowedWebUrl(url)) return true
                        // A redirect hop or script navigation to a listed ad host; the typed site is never blocked.
                        if (adBlock?.shouldBlock(url, state.typedUrl) == true) return true
                        // A navigation straight to a video file; WebView reports no response type for it.
                        if (webRequest.isForMainFrame && (hasMediaFileName(url) || (request.acceptArchives && hasArchiveFileName(url)))) {
                            capture(url)
                            return true
                        }
                        return false
                    }

                    override fun shouldInterceptRequest(view: WebView, webRequest: WebResourceRequest): WebResourceResponse? {
                        if (adBlock == null) return null
                        val url = webRequest.url.toString()
                        // The typed page itself is never blocked; sub-resources and frames of listed hosts get an empty reply.
                        if (webRequest.isForMainFrame && url == state.typedUrl) return null
                        if (!adBlock.shouldBlock(url, state.typedUrl)) return null
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        state.loading = true
                        syncState(view)
                        injectCosmetics(view)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        state.loading = false
                        syncState(view)
                        injectCosmetics(view)
                        state.onPageFinished?.invoke()
                    }

                    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                        syncState(view)
                    }
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onReceivedTitle(view: WebView, title: String?) {
                        state.title = title
                    }

                    override fun onProgressChanged(view: WebView, newProgress: Int) {
                        if (newProgress in 20..90) injectCosmetics(view)
                    }

                    // A page video's fullscreen button: the video view covers the window until it is left, hidden or released.
                    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                        val decor = (context.findActivity()?.window?.decorView as? ViewGroup)
                        if (decor == null) {
                            callback.onCustomViewHidden()
                            return
                        }
                        fullscreen?.leave()
                        val holder = FrameLayout(context).apply {
                            setBackgroundColor(Color.BLACK)
                            addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                        }
                        decor.addView(holder, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                        fullscreen = FullscreenVideo(decor, holder, callback)
                    }

                    override fun onHideCustomView() {
                        fullscreen?.leave()
                    }

                    override fun onCreateWindow(
                        view: WebView,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: android.os.Message?,
                    ): Boolean {
                        // Only a link the person tapped (target=_blank) opens, and it opens in this view.
                        if (!request.browser || !isUserGesture || isDialog || resultMsg == null) return false
                        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
                        val popup = WebView(view.context)
                        popup.settings.javaScriptEnabled = false
                        var handled = false
                        fun forward(target: String?) {
                            if (handled || target == null || target.startsWith("about:")) return
                            handled = true
                            Handler(Looper.getMainLooper()).post {
                                popup.stopLoading()
                                popup.destroy()
                                // A tap anywhere (an ad overlay too) is a user gesture, so the address decides: a link of
                                // this site opens here; a file or another site's link only becomes a candidate, never a page.
                                when (popupAction(target, view.url, state.typedUrl, adBlock, request.acceptArchives)) {
                                    PopupAction.Drop -> Unit
                                    PopupAction.LoadHere -> {
                                        // The opened link keeps the page it came from as Referer, as a real new window would.
                                        val from = view.url
                                        if (from.isNullOrBlank()) view.loadUrl(checkNotNull(target)) else view.loadUrl(checkNotNull(target), mapOf("Referer" to from))
                                    }
                                    PopupAction.FileCandidate -> candidate(checkNotNull(target), silent = false)
                                    PopupAction.Candidate -> candidate(checkNotNull(target), silent = true)
                                }
                            }
                        }
                        popup.webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                                forward(r.url.toString())
                                return true
                            }

                            override fun onPageStarted(v: WebView, url: String?, favicon: Bitmap?) {
                                forward(url)
                            }
                        }
                        transport.webView = popup
                        // A window that never names an address (about:blank) is dropped after a moment.
                        Handler(Looper.getMainLooper()).postDelayed({
                            if (!handled) {
                                handled = true
                                popup.stopLoading()
                                popup.destroy()
                            }
                        }, 3_000L)
                        resultMsg.sendToTarget()
                        return true
                    }
                }
                // Responses the WebView cannot show (attachments, binaries, video the page cannot play) land here.
                setDownloadListener { url, _, contentDisposition, mimeType, contentLength ->
                    if (isAllowedWebUrl(url) && shouldCaptureResponse(WebNavigationResponse(url, mimeType, contentDisposition, canRender = false, isDownload = true, acceptArchives = request.acceptArchives))) {
                        capture(
                            url,
                            sizeBytes = contentLength.takeIf { it > 0 },
                            fileName = contentDispositionFileName(contentDisposition),
                        )
                    }
                }
                state.exitFullscreen = {
                    val showing = fullscreen?.takeIf { !it.left }
                    showing?.leave()
                    showing != null
                }
                state.goBackAction = { if (canGoBack()) goBack() }
                state.goForwardAction = { if (canGoForward()) goForward() }
                state.reloadAction = { reload() }
                state.stopAction = { stopLoading() }
                state.setMediaPaused = { paused -> if (paused) onPause() else onResume() }
                state.loadUrlAction = { target -> loadUrl(target) }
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
        // Zero size on the Compose node is not enough: the native view must be told, or a stale frame stays drawn over the player.
        update = { webView ->
            // Hidden under the player: the native view is really invisible (not just zero-sized) and a fullscreen video is left.
            if (hidden || state.hidden) {
                state.exitFullscreen?.invoke()
                if (webView.visibility != View.INVISIBLE) webView.visibility = View.INVISIBLE
            } else if (webView.visibility != View.VISIBLE) {
                webView.visibility = View.VISIBLE
            }
        },
        onRelease = { webView ->
            state.exitFullscreen?.invoke()
            state.exitFullscreen = null
            webView.stopLoading()
            webView.destroy()
        },
    )
}
