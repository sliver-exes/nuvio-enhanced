package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class UpdatePickingTest {
    private val apk = """{"name": "app.apk", "browser_download_url": "https://example.com/app.apk"}"""
    private fun ipa(tag: String) =
        """{"name": "nuvio-$tag.ipa", "browser_download_url": "https://example.com/$tag.ipa"}"""

    private fun release(tag: String, vararg assets: String, extra: String = "") =
        """{"tag_name": "$tag", $extra "assets": [${assets.joinToString(",")}]}"""

    private fun releases(vararg items: String) = items.joinToString(prefix = "[", postfix = "]")

    private fun pick(
        body: String,
        installed: String,
        channel: UpdateChannel = UpdateChannel.STABLE,
    ): AppUpdate? = AppUpdaterRepository.selectUpdate(
        body, channel, listOf("arm64-v8a"), useApiAssetUrl = false, ipa = true, installedVersion = installed,
    )

    // 1.3.7 has no IPA yet, like the live release list.
    private val live = releases(
        release("v1.3.7", apk),
        release("v1.3.6", apk, ipa("1.3.6")),
        release("v1.3.5", apk, ipa("1.3.5")),
        release("v1.3.1", apk, ipa("1.3.1")),
    )

    @Test
    fun installed131GetsTheNewestReleaseThatHasAnIpa() {
        val update = pick(live, "1.3.1")
        assertEquals("v1.3.6", update?.tag)
        assertEquals("https://example.com/1.3.6.ipa", update?.assetUrl)
        assertEquals(true, VersionUtils.isRemoteNewer(update?.tag, "1.3.1"))
    }

    @Test
    fun installed135GetsTheNewestReleaseThatHasAnIpa() {
        assertEquals("v1.3.6", pick(live, "1.3.5")?.tag)
    }

    @Test
    fun installedNewestIpaWithApkOnlyLatestReportsPending() {
        val error = assertFailsWith<IosBuildPendingException> { pick(live, "1.3.6") }
        assertEquals("v1.3.7", error.tag)
        assertEquals("1.3.6", error.installed)
    }

    @Test
    fun installedLatestIsNotNewerThanAnything() {
        val update = pick(live, "1.3.7")
        assertEquals(false, VersionUtils.isRemoteNewer(update?.tag, "1.3.7"))
    }

    @Test
    fun releasesWithoutAnIpaAreNeverOffered() {
        val error = assertFailsWith<IosBuildPendingException> {
            pick(releases(release("v1.3.7", apk)), "1.3.1")
        }
        assertEquals("v1.3.7", error.tag)
        assertNull(pick(releases(release("v1.3.7", apk)), "1.3.7"))
    }

    @Test
    fun draftsAreSkipped() {
        val body = releases(
            release("v1.3.8", ipa("1.3.8"), extra = "\"draft\": true,"),
            release("v1.3.6", ipa("1.3.6")),
        )
        assertEquals("v1.3.6", pick(body, "1.3.1")?.tag)
    }

    @Test
    fun stableSkipsPrereleaseEvenWithAnIpa() {
        val body = releases(
            release("v1.4.0-beta.1", ipa("1.4.0-beta.1"), extra = "\"prerelease\": true,"),
            release("v1.3.6", ipa("1.3.6")),
        )
        assertEquals("v1.3.6", pick(body, "1.3.1")?.tag)
        assertEquals("v1.3.6", pick(body, "1.3.6")?.tag)
    }

    @Test
    fun betaTakesThePrereleaseWithAnIpaAndReportsPendingWithout() {
        val withIpa = releases(
            release("v1.4.0-beta.1", ipa("b1"), extra = "\"prerelease\": true,"),
            release("v1.3.6", ipa("1.3.6")),
        )
        assertEquals("v1.4.0-beta.1", pick(withIpa, "1.3.6", UpdateChannel.BETA)?.tag)

        val pending = releases(
            release("v1.4.0-beta.2", apk, extra = "\"prerelease\": true,"),
            release("v1.4.0-beta.1", ipa("b1"), extra = "\"prerelease\": true,"),
        )
        val error = assertFailsWith<IosBuildPendingException> {
            pick(pending, "1.4.0-beta.1", UpdateChannel.BETA)
        }
        assertEquals("v1.4.0-beta.2", error.tag)
    }

    @Test
    fun installedOneThreeXSeesTwoZeroZeroAsUpdate() {
        val body = releases(
            release("v2.0.0", apk, ipa("2.0.0")),
            release("v1.10.0", apk, ipa("1.10.0")),
            release("v1.3.7", apk),
        )
        listOf("1.3.1", "1.3.5", "1.3.7").forEach { installed ->
            val update = pick(body, installed)
            assertEquals("v2.0.0", update?.tag)
            assertEquals(true, VersionUtils.isRemoteNewer(update?.tag, installed))
        }
    }

    @Test
    fun twoZeroZeroWithoutIpaIsPendingForOneThreeX() {
        val body = releases(release("v2.0.0", apk), release("v1.10.0", ipa("1.10.0")))
        assertEquals("v2.0.0", assertFailsWith<IosBuildPendingException> { pick(body, "1.10.0") }.tag)
        assertEquals("v1.10.0", pick(body, "1.3.7")?.tag)
    }

    @Test
    fun revisionReleaseOutranksItsBase() {
        val body = releases(release("v2.0.0-r2", ipa("r2")), release("v2.0.0", ipa("2.0.0")))
        assertEquals("v2.0.0-r2", pick(body, "2.0.0")?.tag)
        assertEquals("v2.0.0-r2", pick(body, "1.3.7")?.tag)
    }

    @Test
    fun androidOnlyNightlyIsNeverOfferedOnIos() {
        val body = releases(
            release("v3.4.0-nightly-2", apk, extra = "\"prerelease\": true,"),
            release("v3.3.1", apk, ipa("3.3.1")),
        )
        // Installed is the newest IPA release: the nightly without an IPA is pending, never returned as an update.
        assertEquals(
            "v3.4.0-nightly-2",
            assertFailsWith<IosBuildPendingException> { pick(body, "3.3.1", UpdateChannel.BETA) }.tag,
        )
        // An older install still gets the IPA release, never the APK-only nightly.
        val update = pick(body, "3.3.0", UpdateChannel.BETA)
        assertEquals("v3.3.1", update?.tag)
        assertEquals(true, update?.hasIpaAsset())
    }
}
