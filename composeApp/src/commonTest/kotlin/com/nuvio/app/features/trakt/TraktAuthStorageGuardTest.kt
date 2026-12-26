package com.nuvio.app.features.trakt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class TraktAuthStorageGuardTest {
    @Test
    fun `missing payload is an empty load, not a failure`() {
        val result = readTraktPayload { null }
        assertEquals("", assertIs<TraktPayloadRead.Loaded>(result).payload)
    }

    @Test
    fun `stored payload is trimmed`() {
        val result = readTraktPayload { "  {\"a\":1}\n" }
        assertEquals("{\"a\":1}", assertIs<TraktPayloadRead.Loaded>(result).payload)
    }

    @Test
    fun `keychain failure is reported as failed, not as signed out`() {
        val result = readTraktPayload { error("OSStatus -25308") }
        assertIs<TraktPayloadRead.Failed>(result)
    }

    @Test
    fun `callback state must match a pending state`() {
        assertTrue(traktCallbackStateMatches("abc", "abc"))
        assertFalse(traktCallbackStateMatches("abc", "bad"))
        assertFalse(traktCallbackStateMatches(null, "abc"))
        assertFalse(traktCallbackStateMatches("", ""))
    }
}
