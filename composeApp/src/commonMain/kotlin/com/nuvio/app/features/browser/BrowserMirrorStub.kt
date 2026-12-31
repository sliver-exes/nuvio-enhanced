package com.nuvio.app.features.browser

import androidx.compose.runtime.Composable
import com.nuvio.app.features.webresolver.WebResolverBrowserState
import com.nuvio.app.features.webresolver.WebResolverCapture

/**
 * Part A hooks for Part B (mirror probing). Part B replaces this file with the real controller, pill
 * and sheet under the same names; the browser shell only calls the four members below.
 */
internal class BrowserMirrorController(val state: WebResolverBrowserState) {
    /** A file the page led to (a download or a direct media link). Stays in the browser afterwards. */
    fun onCapture(capture: WebResolverCapture) = Unit

    /** Called after each page load finishes: scan the page for file links (no network). */
    fun scanPage() = Unit
}

@Composable
internal fun BrowserMirrorPill(controller: BrowserMirrorController) = Unit

@Composable
internal fun BrowserMirrorSheet(controller: BrowserMirrorController) = Unit
