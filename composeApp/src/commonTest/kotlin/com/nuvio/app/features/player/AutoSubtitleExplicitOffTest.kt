package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoSubtitleExplicitOffTest {

    @Test
    fun explicitNoneIsOff() {
        assertTrue(isSubtitleExplicitlyOff(true, -1, null))
    }

    @Test
    fun autoSelectedNoneIsNotExplicit() {
        assertFalse(isSubtitleExplicitlyOff(false, -1, null))
    }

    @Test
    fun anyActiveTrackIsNotOff() {
        assertFalse(isSubtitleExplicitlyOff(true, 2, null))
        assertFalse(isSubtitleExplicitlyOff(true, -1, "addon:en"))
    }
}
