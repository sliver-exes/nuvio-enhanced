package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun releaseRepoFallsBackToUpstreamWhenUnsetOrMalformed() {
        assertEquals("sliver-exes" to "nuvio-enhanced", parseReleaseRepo(" sliver-exes/nuvio-enhanced "))
        val upstream = "luqmanfadlli" to "NuvioMobile-Enhanced"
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

    private fun select(response: String, channel: UpdateChannel): AppUpdate? =
        AppUpdaterRepository.selectUpdate(response, channel, listOf("arm64-v8a"))
}
