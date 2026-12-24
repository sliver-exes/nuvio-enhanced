package com.nuvio.app.features.plugins

import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PluginSyncStateTest {
    private fun scraper(id: String, enabled: Boolean, manifestEnabled: Boolean = true) = PluginScraper(
        id = id,
        repositoryUrl = "https://plugins.example/manifest.json",
        name = id,
        description = "",
        version = "1.0.0",
        filename = "$id.js",
        supportedTypes = listOf("movie"),
        enabled = enabled,
        manifestEnabled = manifestEnabled,
        code = "",
    )

    @Test
    fun exportRoundTripsChoicesOntoFreshState() {
        val local = PluginsUiState(
            pluginsEnabled = false,
            groupStreamsByRepository = true,
            scrapers = listOf(scraper("a", enabled = false), scraper("b", enabled = true)),
        )
        val fresh = PluginsUiState(scrapers = listOf(scraper("a", enabled = true), scraper("b", enabled = true)))

        val applied = fresh.withSyncState(local.toSyncState())

        assertFalse(applied.pluginsEnabled)
        assertTrue(applied.groupStreamsByRepository)
        assertEquals(listOf(false, true), applied.scrapers.map { it.enabled })
    }

    @Test
    fun choicesForScrapersNotInstalledYetAreKept() {
        val signedOut = PluginsUiState()
        val remote = PluginsUiState(scrapers = listOf(scraper("a", enabled = false))).toSyncState()

        val applied = signedOut.withSyncState(remote)

        assertEquals(mapOf("a" to false), applied.scraperStateOverrides)
    }

    @Test
    fun emptyBlobChangesNothing() {
        val state = PluginsUiState(pluginsEnabled = false, scrapers = listOf(scraper("a", enabled = false)))
        assertEquals(state, state.withSyncState(JsonObject(emptyMap())))
    }

    @Test
    fun scraperDisabledByManifestStaysDisabled() {
        val remote = PluginsUiState(scrapers = listOf(scraper("a", enabled = true))).toSyncState()
        val state = PluginsUiState(scrapers = listOf(scraper("a", enabled = false, manifestEnabled = false)))
        assertFalse(state.withSyncState(remote).scrapers.single().enabled)
    }

    @Test
    fun exportIsStableRegardlessOfOrder() {
        val one = PluginsUiState(scrapers = listOf(scraper("a", true), scraper("b", false)))
        val two = PluginsUiState(scrapers = listOf(scraper("b", false), scraper("a", true)))
        assertEquals(one.toSyncState(), two.toSyncState())
    }
}
