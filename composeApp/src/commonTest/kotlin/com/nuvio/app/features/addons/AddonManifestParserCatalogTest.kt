package com.nuvio.app.features.addons

import com.nuvio.app.features.home.shouldShowOnHome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AddonManifestParserCatalogTest {
    private fun parseCatalogs(catalogsJson: String): List<AddonCatalog> =
        AddonManifestParser.parse(
            manifestUrl = "https://example.test/manifest.json",
            payload = """
                {
                  "id": "test.addon",
                  "name": "Test",
                  "version": "1.0.0",
                  "resources": ["catalog"],
                  "types": ["movie"],
                  "catalogs": $catalogsJson
                }
            """.trimIndent(),
        ).catalogs

    @Test
    fun `parses showInHome extraRequired and string or number defaults`() {
        val catalogs = parseCatalogs(
            """
            [
              {
                "type": "movie", "id": "by-genre", "name": "By genre", "showInHome": true,
                "extra": [{ "name": "genre", "options": ["Action"], "isRequired": true, "default": "Action" }],
                "extraRequired": ["genre"]
              },
              {
                "type": "movie", "id": "flagged", "name": "Flagged",
                "extra": [{ "name": "genre", "default": true }, { "name": "year", "default": 2025 }]
              }
            ]
            """.trimIndent(),
        )
        val byGenre = catalogs[0]
        assertEquals(true, byGenre.showInHome)
        assertEquals(listOf("genre"), byGenre.extraRequired)
        assertEquals("Action", byGenre.extra.single().defaultValue)
        val flagged = catalogs[1]
        assertNull(flagged.showInHome)
        assertNull(flagged.extra[0].defaultValue)
        assertEquals("2025", flagged.extra[1].defaultValue)
    }

    @Test
    fun `home eligibility honors showInHome and required extras`() {
        assertTrue(AddonCatalog(type = "movie", id = "a", name = "A").shouldShowOnHome())
        assertFalse(AddonCatalog(type = "movie", id = "a", name = "A", showInHome = false).shouldShowOnHome())
        assertFalse(AddonCatalog(type = "movie", id = "a", name = "A", extraRequired = listOf("genre")).shouldShowOnHome())
        assertTrue(
            AddonCatalog(
                type = "movie", id = "a", name = "A", extraRequired = listOf("genre"),
                extra = listOf(AddonExtraProperty(name = "genre", defaultValue = "Action")),
            ).shouldShowOnHome(),
        )
        assertFalse(
            AddonCatalog(
                type = "movie", id = "a", name = "A",
                extra = listOf(AddonExtraProperty(name = "search", isRequired = true)),
                showInHome = true,
            ).shouldShowOnHome(),
        )
    }

    @Test
    fun `a null behaviorHints falls back to the default hints`() {
        val manifest = AddonManifestParser.parse(
            manifestUrl = "https://example.test/manifest.json",
            payload = """
                {
                  "id": "test.addon",
                  "name": "Test",
                  "version": "1.0.0",
                  "resources": ["catalog"],
                  "types": ["movie"],
                  "catalogs": [],
                  "behaviorHints": null
                }
            """.trimIndent(),
        )
        assertEquals(AddonBehaviorHints(), manifest.behaviorHints)
    }
}
