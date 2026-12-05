package com.nuvio.app.features.streams

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnimePreferredAddonTest {
    private fun stream(name: String, addonId: String, size: Long = 1_000_000_000L, height: String = "1080p") = StreamItem(
        name = "$name $height",
        url = "https://example.com/$name.mkv",
        addonName = name,
        addonId = addonId,
        behaviorHints = StreamBehaviorHints(videoSize = size),
    )

    private val any = stream("AnyScraper", "addon:org.anyscraper:https://a/manifest.json", size = 3_000_000_000L)
    private val other = stream("Other", "addon:other:https://o/manifest.json", size = 1_000_000_000L)

    @Test
    fun blankDefaultsToAnyScraperOnly() {
        assertTrue(animeAddonMatches(null, any.addonId, any.addonName))
        assertTrue(animeAddonMatches("", "addon:x:u", "AnyScraper"))
        assertFalse(animeAddonMatches("", other.addonId, other.addonName))
    }

    @Test
    fun defaultAlsoMatchesAniScraperWithASuffix() {
        assertTrue(animeAddonMatches(null, "addon:org.ani:u", "AniScraper [Nyaa]"))
        assertFalse(animeAddonMatches("none", "addon:org.ani:u", "AniScraper [Nyaa]"))
    }

    @Test
    fun explicitChoiceMatchesByManifestId() {
        assertTrue(animeAddonMatches("other", other.addonId, other.addonName))
        assertFalse(animeAddonMatches("other", any.addonId, any.addonName))
        assertFalse(animeAddonMatches("none", any.addonId, any.addonName))
    }

    @Test
    fun onlyAnimeTitlesGetAMatcher() {
        assertNotNull(animePreferenceMatcher(null, "kitsu:1:1", "kitsu:1", emptyList(), null))
        assertNotNull(animePreferenceMatcher(null, "tt1", "tt1", listOf("Animation"), "Japan"))
        assertNull(animePreferenceMatcher(null, "tt2", "tt2", listOf("Drama"), "US"))
        assertNull(animePreferenceMatcher("none", "kitsu:1:1", "kitsu:1", emptyList(), null))
    }

    @Test
    fun preferredStreamsSortFirstAndOthersKeepOrder() {
        val matcher = animePreferenceMatcher(null, "kitsu:1:1", "kitsu:1", emptyList(), null)
        val third = stream("Third", "addon:third:u")
        assertEquals(listOf(any, other, third), listOf(other, any, third).preferringAddon(matcher))
        assertEquals(listOf(other, any), listOf(other, any).preferringAddon(null))
    }

    @Test
    fun batchSelectionPrefersTheAddonThenFallsBack() {
        val matcher = animePreferenceMatcher(null, "kitsu:1:1", "kitsu:1", emptyList(), null)
        // Other is smaller, which the plain selector would pick.
        assertEquals(other.addonId, StreamSourcePrefillSelector.selectForBatch(listOf(any, other))?.stream?.addonId)
        assertEquals(any.addonId, StreamSourcePrefillSelector.selectForBatch(listOf(any, other), preferAddon = matcher)?.stream?.addonId)
        assertEquals(other.addonId, StreamSourcePrefillSelector.selectForBatch(listOf(other), preferAddon = matcher)?.stream?.addonId)
    }
}
