package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShouldOfferUpdateTest {
    @Test
    fun offersWhenNothingIsSkipped() {
        assertTrue(shouldOfferUpdate("1.2.0", null, force = false))
    }

    @Test
    fun hidesTheSkippedTagOnAutomaticChecks() {
        assertFalse(shouldOfferUpdate("1.2.0", "1.2.0", force = false))
    }

    @Test
    fun offersANewerTagAfterASkip() {
        assertTrue(shouldOfferUpdate("1.3.0", "1.2.0", force = false))
    }

    @Test
    fun manualChecksStillOfferTheSkippedTag() {
        assertTrue(shouldOfferUpdate("1.2.0", "1.2.0", force = true))
    }
}
