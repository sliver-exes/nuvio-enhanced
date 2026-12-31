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

    @Test
    fun foldQueuesRemoveForTheDroppedUrlAndInstallForTheKeptOne() {
        val list = listOf(
            addon("x", "a/manifest.json", name = "Mine"),
            addon("y", "c/manifest.json"),
            addon("x", "b/manifest.json"),
        )
        val fold = foldDuplicateAddons(list)
        assertEquals(listOf("b/manifest.json", "c/manifest.json"), fold.addons.map { it.manifestUrl })
        assertEquals(
            listOf(AddonEdit.Install("b/manifest.json", "Mine"), AddonEdit.Remove("a/manifest.json")),
            fold.edits,
        )
        // the folded edits applied to a server holding both urls leave one row for the id
        val server = listOf(AddonRow("a/manifest.json"), AddonRow("c/manifest.json"), AddonRow("b/manifest.json"))
        assertEquals(listOf("c/manifest.json", "b/manifest.json"), server.applyEdits(fold.edits).map { it.manifestUrl })
    }

    @Test
    fun foldWithoutDuplicatesQueuesNothing() {
        val list = listOf(addon("x", "a/manifest.json"), addon("y", "c/manifest.json"))
        val fold = foldDuplicateAddons(list)
        assertEquals(list, fold.addons)
        assertEquals(emptyList(), fold.edits)
    }
}
