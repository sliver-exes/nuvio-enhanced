package com.nuvio.app.features.settings

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsImportP2pTest {
    @Test
    fun `import never switches P2P flags on without consent`() {
        assertFalse(importedP2pFlagAllowed(imported = true, current = null))
        assertFalse(importedP2pFlagAllowed(imported = true, current = false))
    }

    @Test
    fun `import may switch flags off or keep them on`() {
        assertTrue(importedP2pFlagAllowed(imported = false, current = true))
        assertTrue(importedP2pFlagAllowed(imported = false, current = null))
        assertTrue(importedP2pFlagAllowed(imported = true, current = true))
    }
}
