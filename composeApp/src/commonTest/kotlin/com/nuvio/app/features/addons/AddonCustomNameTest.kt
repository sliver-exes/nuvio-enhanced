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

// Upstream's own rule for the title shown: a name equal to the manifest name is not a custom one.
class AddonDisplayTitleTest {
    private fun addon(userSetName: String?) = ManagedAddon(
        manifestUrl = "https://a.test/manifest.json",
        manifest = AddonManifest(
            id = "a", name = "Addon", description = "", version = "1",
            resources = emptyList(), types = emptyList(), transportUrl = "https://a.test/manifest.json",
        ),
        userSetName = userSetName,
    )

    @Test
    fun nameEqualToManifestNameIsNotCustom() {
        assertEquals("Addon", addon("Addon").displayTitle)
    }

    @Test
    fun blankNameFallsBackToManifestName() {
        assertEquals("Addon", addon(null).displayTitle)
        assertEquals("Addon", addon("").displayTitle)
    }

    @Test
    fun differingNameIsKept() {
        assertEquals("Mine", addon("Mine").displayTitle)
    }
}
