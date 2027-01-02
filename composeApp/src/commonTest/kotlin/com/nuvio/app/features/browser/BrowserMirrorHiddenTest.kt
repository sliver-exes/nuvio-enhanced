package com.nuvio.app.features.browser

import com.nuvio.app.features.webresolver.WebResolverCapture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserMirrorHiddenTest {
    private fun capture(silent: Boolean = false) =
        WebResolverCapture(url = "https://host.example/file.mkv", headers = emptyMap(), silent = silent)

    private fun TestScope.controller() = BrowserMirrorController(
        scope = this,
        http = MirrorProbeHttp { _, _, _, _, _ -> null },
        hiddenTier = null,
    )

    @Test
    fun aCaptureWhileHiddenNeverOpensTheSheetAndOpensItWhenTheBrowserIsBack() = runTest(StandardTestDispatcher()) {
        val controller = controller()
        controller.setHidden(true)
        controller.onCapture(capture())
        assertFalse(controller.state.value.sheetOpen, "no dialog over the player")

        controller.setHidden(false)
        assertTrue(controller.state.value.sheetOpen, "the file found under the player is offered on return")
        controller.dismiss()
    }

    @Test
    fun hidingClosesAnOpenSheet() = runTest(StandardTestDispatcher()) {
        val controller = controller()
        controller.onCapture(capture())
        assertTrue(controller.state.value.sheetOpen)
        controller.setHidden(true)
        assertFalse(controller.state.value.sheetOpen, "the mirror dialog window must not stay above the player")
        controller.setHidden(false)
        assertFalse(controller.state.value.sheetOpen, "nothing new arrived, so nothing reopens")
    }

    @Test
    fun aSilentCaptureWhileHiddenDoesNotQueueTheSheet() = runTest(StandardTestDispatcher()) {
        val controller = controller()
        controller.setHidden(true)
        controller.onCapture(capture(silent = true))
        controller.setHidden(false)
        assertFalse(controller.state.value.sheetOpen)
    }
}
