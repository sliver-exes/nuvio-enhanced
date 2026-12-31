package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals

// customAddonName was dropped (OVL-5): upstream's ManagedAddon.displayTitle ignores a name equal to the manifest name.
class AddonCustomNameTest {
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
        assertEquals("Addon", addon(" ").displayTitle)
    }

    @Test
    fun differingNameIsKept() {
        assertEquals("Mine", addon("Mine").displayTitle)
    }
}
