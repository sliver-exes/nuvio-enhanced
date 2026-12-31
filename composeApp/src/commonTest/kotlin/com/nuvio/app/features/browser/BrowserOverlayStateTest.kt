package com.nuvio.app.features.browser

import androidx.compose.ui.graphics.vector.ImageVector
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.home.components.posterPlaceholderGlyph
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
}
