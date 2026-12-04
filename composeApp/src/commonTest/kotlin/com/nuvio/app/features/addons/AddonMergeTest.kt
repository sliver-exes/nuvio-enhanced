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
