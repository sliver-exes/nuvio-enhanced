package com.nuvio.app.features.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/** How long a hidden browser waits for the player route to show up before it comes back (Back must never be stuck). */
internal const val PLAYER_START_TIMEOUT_MS = 3_000L

/**
 * Whether the in-app browser is open, and whether it is out of sight because the player sits on top of it.
 *
 * The browser is drawn above the whole app, so while the player plays it has to step aside. It is only hidden,
 * never closed: its web view stays composed (at zero size) and keeps its page, history and scroll, and it comes
 * back when the player route is left.
 */
internal class BrowserOverlayState {
    class Opening(val url: String?, val title: WebTitleContext? = null) // fork:poster:artwork

    var opening by mutableStateOf<Opening?>(null)
        private set

    /** True while the player covers the browser: the browser keeps its page but takes no space and no input. */
    var hidden by mutableStateOf(false)
        private set

    // The player route is pushed a moment after the hand-off, so "not open" alone does not mean "left".
    private var sawPlayer = false

    // Whether the player route is on top right now (fed by onPlayerOpen whatever the browser is doing).
    private var playerOnTop = false

    // A page asked for while the player is on top (an external link): shown once the player is left, never over it.
    private var queued: Opening? = null

    fun open(url: String?, title: WebTitleContext? = null) {
        val next = Opening(url, title)
        if (playerOnTop) {
            queued = next
            return
        }
        show(next)
    }

    private fun show(next: Opening) {
        queued = null
        opening = next
        hidden = false
        sawPlayer = false
    }

    fun close() {
        queued = null
        opening = null
        hidden = false
        sawPlayer = false
    }

    /** Play was chosen in the browser: keep the page alive and step aside for the player. */
    fun hideForPlayback() {
        if (opening == null) return
        hidden = true
        sawPlayer = false
    }

    /** Fed with whether the player route is on top; shows the browser again once a player that was open is gone. */
    fun onPlayerOpen(open: Boolean) {
        playerOnTop = open
        if (!open) queued?.let { show(it); return }
        if (!hidden) return
        if (open) {
            sawPlayer = true
        } else if (sawPlayer) {
            hidden = false
            sawPlayer = false
        }
    }

    /**
     * Run while [hidden]: when the player route has not appeared within [timeoutMs] of Play (navigation refused, or
     * the route came and went inside one frame, so [onPlayerOpen] never saw it), the browser is shown again.
     */
    suspend fun watchPlayerStart(timeoutMs: Long = PLAYER_START_TIMEOUT_MS) {
        if (!hidden) return
        delay(timeoutMs)
        if (hidden && !sawPlayer) {
            hidden = false
        }
    }
}
