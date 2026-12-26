package com.nuvio.app.features.simkl

import com.nuvio.app.core.storage.StorageRead
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SimklTokenLoadGuardTest {
    @Test
    fun `successful read is authoritative`() {
        assertEquals("new", simklTokenAfterLoad(StorageRead.Loaded("new"), "old"))
    }

    @Test
    fun `nothing stored clears the in-memory token`() {
        assertNull(simklTokenAfterLoad(StorageRead.Loaded(null), "old"))
        assertNull(simklTokenAfterLoad(StorageRead.Loaded("  "), "old"))
    }

    @Test
    fun `failed read keeps the in-memory token`() {
        assertEquals("old", simklTokenAfterLoad(StorageRead.Failed(IllegalStateException("locked")), "old"))
    }

    @Test
    fun `failed read with nothing in memory stays empty`() {
        assertNull(simklTokenAfterLoad(StorageRead.Failed(IllegalStateException("locked")), null))
    }
}
