package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AddonCustomNameTest {
    @Test
    fun serverNameEqualToManifestNameIsNotCustom() {
        assertNull(customAddonName("Addon", null, "Addon"))
    }

    @Test
    fun staleLocalNameEqualToManifestNameIsCleared() {
        assertNull(customAddonName(null, "Addon", "Addon"))
        assertNull(customAddonName("", "Addon", "Addon"))
    }

    @Test
    fun differingServerNameIsKept() {
        assertEquals("Mine", customAddonName("Mine", null, "Addon"))
    }

    @Test
    fun localNameIsKeptWhenServerHasNone() {
        assertEquals("Mine", customAddonName(null, "Mine", "Addon"))
        assertEquals("Mine", customAddonName(" ".trim(), "Mine", null))
    }
}
