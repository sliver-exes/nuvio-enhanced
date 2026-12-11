package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppUpdaterRepositoryTest {
    @Test
    fun channelsUseTheSameReleaseEndpointsAsTv() {
        assertEquals("releases/latest", AppUpdaterRepository.releasePath(UpdateChannel.STABLE))
        assertEquals("releases?per_page=100", AppUpdaterRepository.releasePath(UpdateChannel.BETA))
    }

    @Test
    fun stableAcceptsReleasesFromAnyBranch() {
        listOf("main", "master", "cmp-rewrite", "1234567").forEach { branch ->
            val response = """{
                "tag_name": "v1.1.0", "target_commitish": "$branch",
                "assets": [{"name": "app.apk", "browser_download_url": "https://example.com/app.apk"}]
            }"""
            assertEquals("v1.1.0", select(response, UpdateChannel.STABLE)?.tag)
        }
    }

    @Test
    fun stableRejectsLegacyBetaNamesEvenIfGithubMarksThemStable() {
        val response = """{
            "tag_name": "1.1.0", "name": "Beta 1.1.0 Hotfix",
            "assets": [{"name": "app.apk", "browser_download_url": "https://example.com/app.apk"}]
        }"""
        assertNull(select(response, UpdateChannel.STABLE))
    }

    @Test
    fun betaSkipsReleasesWithoutAnApkAndSortsByVersion() {
        val response = """[
            {"tag_name": "1.1.0-beta.9", "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/beta9.apk"}]},
            {"tag_name": "1.2.0", "assets": [
                {"name": "app.ipa", "browser_download_url": "https://example.com/app.ipa"}]},
            {"tag_name": "1.1.0-beta.10", "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/beta10.apk"}]}
        ]"""
        assertEquals("1.1.0-beta.10", select(response, UpdateChannel.BETA)?.tag)
    }

    @Test
    fun stableUserOnANightlyIsNeverOfferedTheNextNightly() {
        val nightly2 = """{
            "tag_name": "v3.4.0-nightly-2", "prerelease": true,
            "assets": [{"name": "app.apk", "browser_download_url": "https://example.com/n2.apk"}]
        }"""
        assertNull(select(nightly2, UpdateChannel.STABLE))
        val list = "[$nightly2]"
        assertEquals("v3.4.0-nightly-2", select(list, UpdateChannel.BETA)?.tag)
        assertEquals(UpdateChannel.STABLE, UpdateChannel.defaultForVersion("3.4.0-nightly-1"))
    }

    @Test
    fun betaReceivesFinalPromotion() {
        val response = """[
            {"tag_name": "1.1.0-beta.10", "prerelease": true, "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/beta.apk"}]},
            {"tag_name": "1.1.0", "assets": [
                {"name": "app.apk", "browser_download_url": "https://example.com/stable.apk"}]}
        ]"""
        assertEquals("1.1.0", select(response, UpdateChannel.BETA)?.tag)
    }

    @Test
    fun apkSelectionPreservesDeviceAbiPreference() {
        val response = """{
            "tag_name": "1.1.0", "assets": [
                {"name": "app-universal.apk", "browser_download_url": "https://example.com/universal.apk"},
                {"name": "app-arm64-v8a.apk", "browser_download_url": "https://example.com/arm64.apk"},
                {"name": "app-x86_64.apk", "browser_download_url": "https://example.com/x86.apk"}
            ]
        }"""
        assertEquals("app-arm64-v8a.apk", select(response, UpdateChannel.STABLE)?.assetName)
        assertEquals(
            "app-universal.apk",
            AppUpdaterRepository.selectUpdate(response, UpdateChannel.STABLE, listOf("armeabi-v7a"))?.assetName,
        )
    }

    @Test
    fun releaseRepoFallsBackToDefaultWhenUnsetOrMalformed() {
        assertEquals("sliver-exes" to "nuvio-enhanced", parseReleaseRepo(" sliver-exes/nuvio-enhanced "))
        val upstream = "sliver-exes" to "nuvio-enhanced"
        listOf("", "nuvio", "a/b/c", "/repo", "owner/").forEach { assertEquals(upstream, parseReleaseRepo(it)) }
    }

    @Test
    fun authHeaderIsSentOnlyWithAToken() {
        assertFalse(githubApiHeaders(token = "").containsKey("Authorization"))
        assertFalse(githubApiHeaders(token = "  ").containsKey("Authorization"))
        assertEquals("Bearer abc123", githubApiHeaders(token = "abc123")["Authorization"])
    }

    @Test
    fun assetsUseTheApiUrlOnlyWhenRequested() {
        val response = """{
            "tag_name": "1.1.0", "assets": [
                {"id": 42, "name": "app.apk", "browser_download_url": "https://example.com/app.apk"}
            ]
        }"""
        val abis = listOf("arm64-v8a")
        assertEquals(
            "https://example.com/app.apk",
            AppUpdaterRepository.selectUpdate(response, UpdateChannel.STABLE, abis, useApiAssetUrl = false)?.assetUrl,
        )
        val apiUrl = AppUpdaterRepository.selectUpdate(response, UpdateChannel.STABLE, abis, useApiAssetUrl = true)?.assetUrl
        assertTrue(apiUrl!!.startsWith("$GITHUB_API_BASE/repos/"))
        assertTrue(apiUrl.endsWith("/releases/assets/42"))
    }

    private val apk = """{"name": "app.apk", "browser_download_url": "https://example.com/app.apk"}"""
    private val ipaAsset = """{"name": "app.ipa", "browser_download_url": "https://example.com/app.ipa"}"""

    private fun iosSelect(response: String, installed: String): AppUpdate? =
        AppUpdaterRepository.selectUpdate(
            response, UpdateChannel.STABLE, listOf("arm64-v8a"), useApiAssetUrl = false, ipa = true, installedVersion = installed,
        )

    @Test
    fun iosStableUsesTheReleaseListAndAndroidKeepsLatest() {
        assertEquals("releases?per_page=20", AppUpdaterRepository.releasePath(UpdateChannel.STABLE, ipa = true))
        assertEquals("releases/latest", AppUpdaterRepository.releasePath(UpdateChannel.STABLE, ipa = false))
    }

    @Test
    fun iosFallsBackToPreviousReleaseWhenLatestHasNoIpa() {
        val response = """[
            {"tag_name": "v1.3.7", "assets": [$apk]},
            {"tag_name": "v1.3.6", "assets": [$apk, $ipaAsset]}
        ]"""
        val update = iosSelect(response, "1.3.5")
        assertEquals("v1.3.6", update?.tag)
        assertEquals("app.ipa", update?.assetName)
    }

    @Test
    fun iosReportsPendingBuildWhenInstalledIsThePreviousRelease() {
        val response = """[
            {"tag_name": "v1.3.7", "assets": [$apk]},
            {"tag_name": "v1.3.6", "assets": [$apk, $ipaAsset]}
        ]"""
        val error = assertFailsWith<IosBuildPendingException> { iosSelect(response, "1.3.6") }
        assertEquals("v1.3.7", error.tag)
    }

    @Test
    fun iosIsNotPendingWhenNothingIsNewer() {
        val response = """[{"tag_name": "v1.3.6", "assets": [$apk, $ipaAsset]}]"""
        assertEquals("v1.3.6", iosSelect(response, "1.3.5")?.tag)
        assertEquals("v1.3.6", iosSelect(response, "1.3.6")?.tag)
    }

    @Test
    fun iosIgnoresPrereleasesAndEngineBuilds() {
        val response = """[
            {"tag_name": "engine/1.3.8", "name": "engine 1.3.8", "prerelease": true, "assets": [$ipaAsset]},
            {"tag_name": "v1.4.0-beta.1", "prerelease": true, "assets": [$ipaAsset]},
            {"tag_name": "test-build", "name": "test build", "prerelease": true, "assets": [$ipaAsset]},
            {"tag_name": "v1.3.6", "assets": [$apk, $ipaAsset]}
        ]"""
        assertEquals("v1.3.6", iosSelect(response, "1.3.5")?.tag)
        assertEquals("v1.3.6", iosSelect(response, "1.3.6")?.tag)
    }

    private fun select(response: String, channel: UpdateChannel): AppUpdate? =
        AppUpdaterRepository.selectUpdate(response, channel, listOf("arm64-v8a"))
}
