package com.nuvio.app.features.discord

import com.nuvio.app.core.storage.StorageRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DiscordTokenLoadGuardTest {
    @Test
    fun `stored token is used`() {
        assertEquals("tok", discordTokenAfterLoad(StorageRead.Loaded("tok"), null))
    }

    @Test
    fun `nothing stored means logged out`() {
        assertNull(discordTokenAfterLoad(StorageRead.Loaded(null), "old"))
        assertNull(discordTokenAfterLoad(StorageRead.Loaded(""), "old"))
    }

    @Test
    fun `failed read keeps the in-memory token`() {
        assertEquals("old", discordTokenAfterLoad(StorageRead.Failed(IllegalStateException("locked")), "old"))
        assertNull(discordTokenAfterLoad(StorageRead.Failed(IllegalStateException("locked")), null))
    }
}
