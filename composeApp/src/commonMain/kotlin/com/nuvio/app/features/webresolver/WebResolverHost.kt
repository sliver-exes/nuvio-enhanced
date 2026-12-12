package com.nuvio.app.features.webresolver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize

private class PendingWebResolver(
    val request: WebResolverRequest,
    val onCaptured: (WebResolverCapture) -> Unit,
    val onClosed: () -> Unit,
)

/**
 * Opens the in-app browser above the whole app, so the player and the downloads list use the same
 * screen. One page is open at a time; the host composable is drawn once in the app's root layout.
 */
internal object WebResolverHost {
    private var pending by mutableStateOf<PendingWebResolver?>(null)

    /** Opens [request]. [onCaptured] gets the file the page led to; [onClosed] runs when the person leaves without one. */
    fun open(
        request: WebResolverRequest,
        onCaptured: (WebResolverCapture) -> Unit,
        onClosed: () -> Unit = {},
    ) {
        pending = PendingWebResolver(request, onCaptured, onClosed)
    }

    @Composable
    fun Content(modifier: Modifier = Modifier.fillMaxSize()) {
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
