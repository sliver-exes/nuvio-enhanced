package com.nuvio.app.features.updater

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.Test

class VersionUtilsTest {
    @Test
    fun `stable release is newer than its prerelease`() {
        assertTrue(VersionUtils.isRemoteNewer("1.1.0", "1.1.0-rc.2"))
    }

    @Test
    fun `beta identifiers use numeric ordering`() {
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-beta.10", "1.1.0-beta.9"))
    }

    @Test
    fun `prerelease for a later minor is newer than current stable`() {
        assertTrue(VersionUtils.isRemoteNewer("1.1.0-beta.1", "1.0.3"))
    }

    @Test
    fun `stable channel patch is not newer than later minor beta`() {
        assertFalse(VersionUtils.isRemoteNewer("1.0.4", "1.1.0-beta.2"))
    }

    @Test
    fun `version prefix and build metadata do not affect precedence`() {
        assertFalse(VersionUtils.isRemoteNewer("v1.0.0+18", "1.0.0+17"))
    }

    @Test
    fun `invalid remote version is not offered`() {
        assertFalse(VersionUtils.isRemoteNewer("latest", "1.0.0"))
    }

    @Test
    fun `same base version matches stable and prerelease forms`() {
        assertTrue(VersionUtils.isSameBaseVersion("0.5.6-beta", "0.5.6"))
        assertTrue(VersionUtils.isSameBaseVersion("v0.5.6-rc.1", "0.5.6+138"))
        assertFalse(VersionUtils.isSameBaseVersion("0.5.7-beta", "0.5.6"))
        assertFalse(VersionUtils.isSameBaseVersion("not-a-version", "0.5.6"))
    }

    @Test
    fun `current beta naming is recognized as prerelease`() {
        assertTrue(VersionUtils.isPrerelease("0.8.12-beta"))
    }

    @Test
    fun `major bump is newer than any 1_x release`() {
        assertTrue(VersionUtils.isRemoteNewer("2.0.0", "1.3.7"))
        assertTrue(VersionUtils.isRemoteNewer("v2.0.0", "1.3.1"))
        assertTrue(VersionUtils.isRemoteNewer("2.0.0", "1.10.0"))
        assertFalse(VersionUtils.isRemoteNewer("1.10.0", "2.0.0"))
    }

    @Test
    fun `minor and patch compare numerically not as text`() {
        assertTrue(VersionUtils.isRemoteNewer("1.10.0", "1.9.9"))
        assertTrue(VersionUtils.isRemoteNewer("1.3.10", "1.3.9"))
    }

    @Test
    fun `revision suffix is a re-release and not a prerelease`() {
        assertFalse(VersionUtils.isPrerelease("2.0.0-r2"))
        assertTrue(VersionUtils.isRemoteNewer("2.0.0-r2", "2.0.0"))
        assertTrue(VersionUtils.isRemoteNewer("2.0.0-r2", "2.0.0-r1"))
        assertTrue(VersionUtils.isRemoteNewer("2.0.0-r10", "2.0.0-r9"))
        assertFalse(VersionUtils.isRemoteNewer("2.0.0", "2.0.0-r2"))
        assertTrue(VersionUtils.isRemoteNewer("2.0.0-r2", "1.3.7"))
        assertFalse(VersionUtils.isRemoteNewer("1.3.7-r2", "2.0.0"))
    }

    @Test
    fun `release candidate stays below its final and revision tag is not rc`() {
        assertTrue(VersionUtils.isPrerelease("2.0.0-rc.1"))
        assertTrue(VersionUtils.isRemoteNewer("2.0.0", "2.0.0-rc.1"))
        assertTrue(VersionUtils.isRemoteNewer("2.0.0-rc.1", "1.3.7"))
    }

    @Test
    fun `build metadata is ignored and bundle versions parse`() {
        assertFalse(VersionUtils.isRemoteNewer("1.3.7", "1.3.7+180"))
        assertEquals(VersionUtils.parse("1.3.7")?.compareTo(VersionUtils.parse("1.3.7+180")!!), 0)
    }

    @Test
    fun `nightly versions sort between stable releases`() {
        val order = listOf("3.3.1", "3.4.0-nightly-1", "3.4.0-nightly-2", "3.4.0-nightly-10", "3.4.0")
        for (low in order.indices) {
            for (high in order.indices) {
                assertEquals(
                    low < high,
                    VersionUtils.isRemoteNewer(order[high], order[low]),
                    "${order[high]} newer than ${order[low]}",
                )
            }
        }
    }

    @Test
    fun `nightly counts as a prerelease`() {
        assertTrue(VersionUtils.isPrerelease("3.4.0-nightly-1"))
        assertTrue(VersionUtils.isPrerelease("v3.4.0-nightly-12"))
        assertFalse(VersionUtils.isPrerelease("3.4.0"))
    }

    @Test
    fun `trailing prerelease number compares numerically for dot and hyphen`() {
        listOf("nightly", "rc").forEach { word ->
            assertTrue(VersionUtils.isRemoteNewer("3.4.0-$word.10", "3.4.0-$word.2"))
            assertTrue(VersionUtils.isRemoteNewer("3.4.0-$word-10", "3.4.0-$word-2"))
            assertFalse(VersionUtils.isRemoteNewer("3.4.0-$word-2", "3.4.0-$word-10"))
            assertTrue(VersionUtils.isRemoteNewer("3.4.0-$word-2", "3.3.1"))
            assertTrue(VersionUtils.isRemoteNewer("3.4.0", "3.4.0-$word-10"))
            assertTrue(VersionUtils.isPrerelease("3.4.0-$word-1"))
        }
    }

    @Test
    fun `same version with a higher remote build is newer`() {
        assertTrue(VersionUtils.isRemoteNewer("v4.2.1", "4.2.1", remoteBuild = 222, localBuild = 221))
    }

    @Test
    fun `same version with equal builds is not newer so the offer ends after the install`() {
        assertFalse(VersionUtils.isRemoteNewer("v4.2.1", "4.2.1", remoteBuild = 222, localBuild = 222))
    }

    @Test
    fun `same version with a lower remote build is not newer`() {
        assertFalse(VersionUtils.isRemoteNewer("v4.2.1", "4.2.1", remoteBuild = 220, localBuild = 221))
    }

    @Test
    fun `same version with the remote build missing is not newer`() {
        assertFalse(VersionUtils.isRemoteNewer("v4.2.1", "4.2.1", remoteBuild = null, localBuild = 221))
        assertFalse(VersionUtils.isRemoteNewer("v4.2.1", "4.2.1", remoteBuild = 222, localBuild = null))
    }

    @Test
    fun `a newer name wins whatever the builds say`() {
        assertTrue(VersionUtils.isRemoteNewer("4.3.0", "4.2.1", remoteBuild = 100, localBuild = 221))
        assertTrue(VersionUtils.isRemoteNewer("4.3.0", "4.2.1"))
        assertFalse(VersionUtils.isRemoteNewer("4.2.0", "4.2.1", remoteBuild = 999, localBuild = 1))
    }

    @Test
    fun `build comes from the last Updated build line of the notes`() {
        assertEquals(222, VersionUtils.buildFromNotes("## Fixes\n- x\n\nUpdated build 222.\n"))
        assertEquals(223, VersionUtils.buildFromNotes("Updated build 222.\nmore\nUpdated build 223."))
        assertEquals(null, VersionUtils.buildFromNotes("## Fixes\n- Updated build 5.5 times faster"))
        assertEquals(null, VersionUtils.buildFromNotes(null))
    }
}
