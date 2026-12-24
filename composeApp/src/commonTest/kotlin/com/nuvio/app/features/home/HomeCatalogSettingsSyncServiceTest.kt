package com.nuvio.app.features.home

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class HomeCatalogSettingsSyncServiceTest {
    @Test
    fun `shared settings merge preserves unknown remote fields`() {
        val remote = buildJsonObject {
            put("future_setting", "preserved")
            put("show_catalog_type", false)
        }
        val local = buildJsonObject {
            put("show_catalog_type", true)
            put("hide_unreleased_content", true)
        }

        val merged = mergeHomeCatalogSettingsJson(remoteJson = remote, localJson = local)

        assertEquals("preserved", merged.getValue("future_setting").jsonPrimitive.content)
        assertEquals(true, merged.getValue("show_catalog_type").jsonPrimitive.content.toBoolean())
        assertEquals(true, merged.getValue("hide_unreleased_content").jsonPrimitive.content.toBoolean())
    }

    private val syncJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @Test
    fun `hero sources are left out of the payload until chosen`() {
        val encoded = syncJson.encodeToString(SyncHomeCatalogPayload.serializer(), SyncHomeCatalogPayload())
        assertFalse("mobile_hero_sources" in encoded)
    }

    @Test
    fun `hero sources round trip including an empty selection`() {
        val payload = SyncHomeCatalogPayload(heroSources = mapOf("a:movie:a1" to false, "a:movie:a2" to false))
        val decoded = syncJson.decodeFromString(
            SyncHomeCatalogPayload.serializer(),
            syncJson.encodeToString(SyncHomeCatalogPayload.serializer(), payload),
        )
        assertEquals(payload.heroSources, decoded.heroSources)
    }

    @Test
    fun `settings saved by older versions decode without hero sources`() {
        val decoded = syncJson.decodeFromString(
            SyncHomeCatalogPayload.serializer(),
            """{"show_catalog_type":false,"items":[{"addon_id":"a","type":"movie","catalog_id":"a1"}]}""",
        )
        assertNull(decoded.heroSources)
        assertEquals(1, decoded.items.size)
    }
}
