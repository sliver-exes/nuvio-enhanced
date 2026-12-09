package com.nuvio.app.features.settings

import com.nuvio.app.features.home.HomeCatalogRowPlacement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsBackupRowPlacementTest {
    @Test
    fun `pinned placements survive an export and import round trip`() {
        val original = mapOf(
            "addon:movie:top" to HomeCatalogRowPlacement.PINNED_TOP,
            "addon:movie:bottom" to HomeCatalogRowPlacement.PINNED_BOTTOM,
            "addon:movie:plain" to HomeCatalogRowPlacement.NORMAL,
        )

        val restored = parseRowPlacements(rowPlacementsToJson(original))

        assertEquals(
            mapOf(
                "addon:movie:top" to HomeCatalogRowPlacement.PINNED_TOP,
                "addon:movie:bottom" to HomeCatalogRowPlacement.PINNED_BOTTOM,
            ),
            restored,
        )
    }

    @Test
    fun `normal rows are left out of the backup`() {
        val json = rowPlacementsToJson(mapOf("a" to HomeCatalogRowPlacement.NORMAL))

        assertTrue(json.isEmpty())
    }

    @Test
    fun `unknown or malformed entries fall back instead of failing the import`() {
        val payload = buildJsonObject {
            put("a", "pinned_top")
            put("b", "something_new")
            put("c", JsonObject(emptyMap()))
        }

        assertEquals(
            mapOf("a" to HomeCatalogRowPlacement.PINNED_TOP, "b" to HomeCatalogRowPlacement.NORMAL),
            parseRowPlacements(payload),
        )
    }
}
