package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals

class AddonDuplicateMergeTest {
    private fun manifest(id: String, url: String) = AddonManifest(
        id = id, name = id, description = "", version = "1",
        resources = emptyList(), types = emptyList(), transportUrl = url,
    )

    private fun addon(id: String, url: String, enabled: Boolean = true, name: String? = null) =
        ManagedAddon(manifestUrl = url, manifest = manifest(id, url), enabled = enabled, userSetName = name)

    private val ids = mapOf("a/manifest.json" to "x", "b/manifest.json" to "x", "c/manifest.json" to "y")

    @Test
    fun baselineMergeWithoutIdsIsUnchanged() {
        assertEquals(listOf("r", "l"), mergeAddonUrls(listOf("r"), listOf("r", "l"), listOf("r")))
    }

    @Test
    fun replacedUrlDoesNotComeBackFromTheServer() {
        // server still has the old URL, this device replaced it with the new one
        val merged = mergeAddonUrls(
            remote = listOf("a/manifest.json", "c/manifest.json"),
            local = listOf("b/manifest.json", "c/manifest.json"),
            baseline = listOf("a/manifest.json", "c/manifest.json"),
        ) { ids[it] }
        assertEquals(listOf("b/manifest.json", "c/manifest.json"), merged)
    }

    @Test
    fun serverDuplicatesKeepNewestUrlAtFirstPosition() {
        val merged = mergeAddonUrls(
            remote = listOf("a/manifest.json", "c/manifest.json", "b/manifest.json"),
            local = emptyList(),
            baseline = emptyList(),
        ) { ids[it] }
        assertEquals(listOf("b/manifest.json", "c/manifest.json"), merged)
    }

    @Test
    fun duplicateAddonsFoldKeepingPositionAndEnabledState() {
        val list = listOf(
            addon("x", "a/manifest.json", enabled = false, name = "Mine"),
            addon("y", "c/manifest.json"),
            addon("x", "b/manifest.json"),
        )
        val folded = mergeDuplicateAddons(list)
        assertEquals(listOf("b/manifest.json", "c/manifest.json"), folded.map { it.manifestUrl })
        assertEquals(false, folded[0].enabled)
        assertEquals("Mine", folded[0].userSetName)
    }

    @Test
    fun addonsWithoutManifestAreNeverFolded() {
        val list = listOf(ManagedAddon("p"), ManagedAddon("q"))
        assertEquals(2, mergeDuplicateAddons(list).size)
    }
}
