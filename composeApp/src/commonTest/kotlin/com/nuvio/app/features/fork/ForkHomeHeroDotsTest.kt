package com.nuvio.app.features.fork

import com.nuvio.app.fork.ForkHomeHeroHooks
import kotlin.test.Test
import kotlin.test.assertEquals

class ForkHomeHeroDotsTest {
    @Test
    fun `the dot of the page in view is fully active and the others are not`() {
        assertEquals(1f, ForkHomeHeroHooks.dotActiveFraction(83, 0f, 3, 8), 0.001f)
        assertEquals(0f, ForkHomeHeroHooks.dotActiveFraction(83, 0f, 4, 8), 0.001f)
    }

    @Test
    fun `dots hand over while the pager is dragged`() {
        assertEquals(0.75f, ForkHomeHeroHooks.dotActiveFraction(83, 0.25f, 3, 8), 0.001f)
        assertEquals(0.25f, ForkHomeHeroHooks.dotActiveFraction(83, 0.25f, 4, 8), 0.001f)
    }

}
