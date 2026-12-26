package com.nuvio.app.features.publicmetadb

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PublicMetaDbAuthStoreReadFailureTest {
    private class FakePersistence : PublicMetaDbAuthPersistence {
        val values = mutableMapOf<Int, String>()
        var failReads = false
        var writes = 0
        override fun read(profileId: Int): String? {
            if (failReads) error("OSStatus -25308")
            return values[profileId]
        }
        override fun write(profileId: Int, value: String?) {
            writes++
            if (value == null) values.remove(profileId) else values[profileId] = value
        }
        override fun clear() = values.clear()
    }

    private fun seeded(): FakePersistence {
        val persistence = FakePersistence()
        val store = PublicMetaDbAuthStore(persistence)
        assertTrue(store.authorize("pmdb-secret-key", 1L, store.scope()))
        return persistence
    }

    @Test
    fun `credential is found once the store becomes readable`() {
        val persistence = seeded()
        persistence.failReads = true
        val store = PublicMetaDbAuthStore(persistence)
        assertEquals(null, store.apiKey())
        persistence.failReads = false
        assertEquals("pmdb-secret-key", store.apiKey())
        assertTrue(store.state.value.isAuthenticated)
    }

    @Test
    fun `automatic clear does not touch an unreadable credential`() {
        val persistence = seeded()
        persistence.failReads = true
        val store = PublicMetaDbAuthStore(persistence)
        val writesBefore = persistence.writes
        assertFalse(store.clearAuth(expectedApiKey = "pmdb-secret-key"))
        assertEquals(writesBefore, persistence.writes)
        assertTrue(persistence.values.isNotEmpty())
    }
}
