package com.nuvio.app.core.storage

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class StorageReadTest {
    @Test
    fun `missing value is loaded as null`() {
        assertNull(assertIs<StorageRead.Loaded<String>>(readStorage<String> { null }).value)
    }

    @Test
    fun `stored value is loaded`() {
        assertEquals("t", assertIs<StorageRead.Loaded<String>>(readStorage { "t" }).value)
    }

    @Test
    fun `read error is failed, not empty`() {
        assertIs<StorageRead.Failed>(readStorage<String> { error("OSStatus -25308") })
    }
}
