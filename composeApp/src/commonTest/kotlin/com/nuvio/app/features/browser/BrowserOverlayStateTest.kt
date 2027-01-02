package com.nuvio.app.features.browser

import androidx.compose.ui.graphics.vector.ImageVector
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.posterPlaceholderGlyph
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BrowserOverlayStateTest {
    @Test
    fun playHidesTheBrowserWithoutClosingItAndTheSameOpeningComesBack() {
        val overlay = BrowserOverlayState()
        overlay.open("https://example.org/page")
        val opening = assertNotNull(overlay.opening)

        overlay.hideForPlayback()
        assertTrue(overlay.hidden)
        assertSame(opening, overlay.opening, "the page's owner is kept: the web view is not recreated")

        // The route is pushed a moment after the hand-off: "no player yet" must not bring the browser back.
        overlay.onPlayerOpen(false)
        assertTrue(overlay.hidden)

        overlay.onPlayerOpen(true)
        assertTrue(overlay.hidden, "stays hidden while the player is on top")

        overlay.onPlayerOpen(false)
        assertFalse(overlay.hidden, "back from the player returns to the same live page")
        assertSame(opening, overlay.opening)
    }

    @Test
    fun aPlayerThatWasNeverHiddenForDoesNotTouchTheBrowser() {
        val overlay = BrowserOverlayState()
        overlay.onPlayerOpen(true)
        overlay.onPlayerOpen(false)
        assertNull(overlay.opening)
        assertFalse(overlay.hidden)

        overlay.open(null)
        overlay.onPlayerOpen(true)
        overlay.onPlayerOpen(false)
        assertFalse(overlay.hidden)
        assertNotNull(overlay.opening)
    }

    @Test
    fun closeAndReopenAlwaysStartVisible() {
        val overlay = BrowserOverlayState()
        overlay.open("https://a")
        overlay.hideForPlayback()
        overlay.close()
        assertNull(overlay.opening)
        assertFalse(overlay.hidden)

        overlay.hideForPlayback()
        assertFalse(overlay.hidden, "nothing to hide when the browser is closed")

        overlay.open("https://a")
        overlay.hideForPlayback()
        overlay.open("https://b")
        assertFalse(overlay.hidden, "opening a page while hidden shows the browser")
        assertEquals("https://b", overlay.opening?.url)
    }

    @Test
    fun browserDownloadsGetAFilmGlyphAndPlainTitlesKeepTheirLook() {
        fun preview(id: String) = MetaPreview(id = id, type = "movie", name = "x", poster = null)
        val glyph: ImageVector? = posterPlaceholderGlyph(preview("browser:42"))
        assertNotNull(glyph, "a browser download has a poster glyph")
        assertNull(posterPlaceholderGlyph(preview("tt0000001")))
    }

    @Test
    fun aPlayerRouteThatNeverComesBringsTheBrowserBackAfterThreeSeconds() = runTest {
        val overlay = BrowserOverlayState()
        overlay.open("https://a")
        overlay.hideForPlayback()
        val watch = launch { overlay.watchPlayerStart() }
        advanceTimeBy(PLAYER_START_TIMEOUT_MS - 1)
        assertTrue(overlay.hidden, "still waiting for the route")
        advanceTimeBy(2)
        watch.join()
        assertFalse(overlay.hidden, "the browser is back, so Back works")
    }

    @Test
    fun aPlayerRouteThatCameAndWentInOneFrameIsNotStuckHidden() = runTest {
        // The route flips true -> false before the host sees true: onPlayerOpen only ever gets false.
        val overlay = BrowserOverlayState()
        overlay.open("https://a")
        overlay.hideForPlayback()
        val watch = launch { overlay.watchPlayerStart() }
        overlay.onPlayerOpen(false)
        assertTrue(overlay.hidden)
        watch.join()
        assertFalse(overlay.hidden)
    }

    @Test
    fun aPlayerThatOpenedInTimeKeepsTheBrowserHiddenUntilItLeaves() = runTest {
        val overlay = BrowserOverlayState()
        overlay.open("https://a")
        overlay.hideForPlayback()
        val watch = launch { overlay.watchPlayerStart() }
        advanceTimeBy(500)
        overlay.onPlayerOpen(true)
        watch.join()
        assertTrue(overlay.hidden, "the player is up: the timeout does nothing")
        overlay.onPlayerOpen(false)
        assertFalse(overlay.hidden)
    }

    @Test
    fun aLinkOpenedWhileThePlayerIsOnTopWaitsUntilThePlayerIsLeft() {
        val overlay = BrowserOverlayState()
        overlay.onPlayerOpen(true)
        overlay.open("https://late")
        assertNull(overlay.opening, "nothing is drawn over the playing player")

        overlay.onPlayerOpen(false)
        assertEquals("https://late", overlay.opening?.url)
        assertFalse(overlay.hidden)
    }

    @Test
    fun aQueuedLinkReplacesTheHiddenBrowserAndCloseDropsIt() {
        val overlay = BrowserOverlayState()
        overlay.open("https://a")
        overlay.hideForPlayback()
        overlay.onPlayerOpen(true)
        overlay.open("https://b")
        assertEquals("https://a", overlay.opening?.url)
        overlay.onPlayerOpen(false)
        assertEquals("https://b", overlay.opening?.url)
        assertFalse(overlay.hidden)

        overlay.onPlayerOpen(true)
        overlay.open("https://c")
        overlay.close()
        overlay.onPlayerOpen(false)
        assertNull(overlay.opening, "a closed browser does not bring the queued link back")
    }

    @Test
    fun openingWhileOpenGivesANewOpeningSoTheHostStartsAFreshPage() {
        val overlay = BrowserOverlayState()
        overlay.open("https://a")
        val first = assertNotNull(overlay.opening)
        overlay.open("https://b")
        assertTrue(first !== overlay.opening, "the host keys the screen on the opening")
        assertEquals("https://b", overlay.opening?.url)
    }
}
