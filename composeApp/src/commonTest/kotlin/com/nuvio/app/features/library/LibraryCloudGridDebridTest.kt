package com.nuvio.app.features.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LibraryCloudGridDebridTest {
    @Test
    fun anRcloneUserWithoutTorboxStillGetsTheConnectSectionBelowTheGrid() {
        // not connected: 4.1.2's cloudLibraryContent showed the "Connect Torbox" prompt; the grid must too
        val plan = cloudGridDebridPlan(isEnabled = true, hasConnectedProvider = false)
        assertTrue(plan.showSection)
        assertFalse(plan.header, "the prompt stands alone, with no Debrid header")
    }

    @Test
    fun theSectionShowsInEveryStateAndTheHeaderOnlyWithAConnectedProvider() {
        for (enabled in listOf(true, false)) {
            for (connected in listOf(true, false)) {
                val plan = cloudGridDebridPlan(enabled, connected)
                assertTrue(plan.showSection, "enabled=$enabled connected=$connected")
                assertEquals(enabled && connected, plan.header, "enabled=$enabled connected=$connected")
            }
        }
    }
}
