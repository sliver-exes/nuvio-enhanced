package com.nuvio.app.features.party

import kotlin.test.Test
import kotlin.test.assertEquals

class PartyAvatarInitialTest {
    @Test
    fun `plain letter is taken as is`() {
        assertEquals("S", firstCharacter("Sam"))
    }

    @Test
    fun `emoji surrogate pair stays whole`() {
        assertEquals("🎬", firstCharacter("🎬 Sam"))
    }

    @Test
    fun `empty text gives empty initial`() {
        assertEquals("", firstCharacter(""))
    }
}
