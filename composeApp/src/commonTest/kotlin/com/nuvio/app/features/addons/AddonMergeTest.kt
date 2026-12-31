package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals

class AddonMergeTest {
    @Test
    fun `local additions are kept after the remote list`() {
        assertEquals(
            listOf("a", "b", "c"),
            mergeAddonUrls(remote = listOf("a", "b"), local = listOf("c", "a"), baseline = listOf("a", "b")),
        )
    }

    @Test
    fun `remote deletions still apply`() {
        assertEquals(
            listOf("a"),
            mergeAddonUrls(remote = listOf("a"), local = listOf("a", "b"), baseline = listOf("a", "b")),
        )
    }

    @Test
    fun `remote order wins`() {
        assertEquals(
            listOf("b", "a"),
            mergeAddonUrls(remote = listOf("b", "a"), local = listOf("a", "b"), baseline = listOf("a", "b")),
        )
    }

    @Test
    fun `missing baseline gives the union`() {
        assertEquals(
            listOf("a", "x", "y"),
            mergeAddonUrls(remote = listOf("a"), local = listOf("x", "a", "y"), baseline = emptyList()),
        )
    }

    @Test
    fun `remote addons missing locally are added`() {
        assertEquals(
            listOf("a", "b"),
            mergeAddonUrls(remote = listOf("a", "b"), local = listOf("a"), baseline = listOf("a")),
        )
    }

    @Test
    fun `empty remote with a synced baseline removes everything synced`() {
        assertEquals(
            listOf("n"),
            mergeAddonUrls(remote = emptyList(), local = listOf("a", "n"), baseline = listOf("a")),
        )
    }
}

class AddonPullPlanTest {
    private fun row(url: String) = AddonRow(url)

    @Test
    fun `an unsynced local add-on survives the first pull after the upgrade`() {
        val plan = reconcileAddonPull(
            afterEdits = listOf(row("https://a/manifest.json")),
            local = listOf(row("https://a/manifest.json"), row("https://local/manifest.json")),
            baseline = listOf("https://a/manifest.json"),
            dirty = false,
        )
        assertEquals(listOf("https://a/manifest.json", "https://local/manifest.json"), plan.rows.map { it.manifestUrl })
        assertEquals(true, plan.push)
    }

    @Test
    fun `an empty server never wipes a never-synced local list`() {
        val plan = reconcileAddonPull(emptyList(), listOf(row("https://x/manifest.json")), emptyList(), dirty = false)
        assertEquals(listOf("https://x/manifest.json"), plan.rows.map { it.manifestUrl })
        assertEquals(true, plan.push)
    }

    @Test
    fun `the dirty flag makes the local list win`() {
        val plan = reconcileAddonPull(
            afterEdits = listOf(row("https://a/manifest.json"), row("https://b/manifest.json")),
            local = listOf(row("https://a/manifest.json")),
            baseline = listOf("https://a/manifest.json", "https://b/manifest.json"),
            dirty = true,
        )
        assertEquals(listOf("https://a/manifest.json"), plan.rows.map { it.manifestUrl })
        assertEquals(true, plan.push)
    }

    @Test
    fun `a synced device follows the server including an empty list`() {
        val plan = reconcileAddonPull(emptyList(), listOf(row("https://a/manifest.json")), listOf("https://a/manifest.json"), dirty = false)
        assertEquals(emptyList(), plan.rows)
        assertEquals(false, plan.push)
    }
}
