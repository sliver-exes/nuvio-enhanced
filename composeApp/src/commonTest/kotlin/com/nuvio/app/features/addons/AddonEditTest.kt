package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals

class AddonEditTest {
    private val first = AddonRow("https://one.test/?id=42", "Custom", enabled = false)
    private val second = AddonRow("https://two.test/manifest.json")
    private val third = AddonRow("https://three.test/manifest.json")
    private val remote = listOf(first, second, third)

    @Test
    fun repeatedInstallPreservesRemoteUrlNameAndEnabledState() {
        val install = AddonEdit.Install("https://one.test/manifest.json?id=42", "New name")
        assertEquals(remote, remote.applyEdits(listOf(install)))
    }

    @Test
    fun movesUseTheDestinationUrlAndPreserveUnseenRows() {
        val after = AddonEdit.Move(first.manifestUrl, third.manifestUrl, after = true)
        val before = AddonEdit.Move(third.manifestUrl, first.manifestUrl, after = false)
        assertEquals(listOf(second, third, first), remote.applyEdits(listOf(after, after)))
        assertEquals(listOf(third, first, second), remote.applyEdits(listOf(before, before)))
    }

    @Test
    fun editsCannotRestoreAnAddonRemovedOnAnotherDevice() {
        val edits = listOf(
            AddonEdit.SetEnabled(third.manifestUrl, false),
            AddonEdit.Move(first.manifestUrl, third.manifestUrl, after = true),
            AddonEdit.Move(third.manifestUrl, second.manifestUrl, after = false),
        )
        assertEquals(remote.take(2), remote.take(2).applyEdits(edits))
    }

    @Test
    fun aBatchCanInstallToggleMoveAndRemoveWithoutChangingOtherRows() {
        val edits = listOf(
            AddonEdit.Install(third.manifestUrl, "New"),
            AddonEdit.SetEnabled(third.manifestUrl, false),
            AddonEdit.Move(third.manifestUrl, first.manifestUrl, after = false),
            AddonEdit.Remove(second.manifestUrl),
        )
        val merged = remote.take(2).applyEdits(edits)
        assertEquals(listOf(third.copy(name = "New", enabled = false), first), merged)
        assertEquals(merged, merged.applyEdits(edits))
    }

    // Replaces the fork's mergeAddonUrls duplicate test (OVL-5 DROP): a replaced URL is a Remove + Install + Move batch.
    @Test
    fun replacedUrlKeepsItsSlotAndTheOldUrlDoesNotComeBack() {
        val replacement = "https://one-new.test/manifest.json"
        val edits = listOf(
            AddonEdit.Remove(first.manifestUrl),
            AddonEdit.Install(replacement, "Custom"),
            AddonEdit.Move(replacement, second.manifestUrl, after = false),
        )
        val merged = remote.applyEdits(edits)
        assertEquals(listOf(replacement, second.manifestUrl, third.manifestUrl), merged.map { it.manifestUrl })
        assertEquals(merged, merged.applyEdits(edits))
    }
}
