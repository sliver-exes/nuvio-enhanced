package com.nuvio.app.features.profiles

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ProfilePinCacheTest {
    @Test
    fun `salt is 256 random bits as lowercase hex`() {
        val salt = generateProfilePinSalt()
        assertEquals(64, salt.length)
        assertTrue(salt.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun `salts do not repeat`() {
        val salts = (1..50).map { generateProfilePinSalt() }.toSet()
        assertEquals(50, salts.size)
    }

    @Test
    fun `secure random returns the requested number of bytes and rejects zero`() {
        assertEquals(32, ProfilePinCrypto.secureRandomBytes(32).size)
        assertNotEquals(ProfilePinCrypto.secureRandomBytes(16).toList(), ProfilePinCrypto.secureRandomBytes(16).toList())
        val failed = runCatching { ProfilePinCrypto.secureRandomBytes(0) }.isFailure
        assertTrue(failed)
    }

    @Test
    fun `digest depends on profile, salt and pin`() {
        val base = hashProfilePin(1, "aa", "1234")
        assertNotEquals(base, hashProfilePin(2, "aa", "1234"))
        assertNotEquals(base, hashProfilePin(1, "bb", "1234"))
        assertNotEquals(base, hashProfilePin(1, "aa", "1235"))
        assertEquals(base, hashProfilePin(1, "aa", "1234"))
    }
}
