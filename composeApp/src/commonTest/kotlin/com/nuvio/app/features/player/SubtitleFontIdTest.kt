package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SubtitleFontIdTest {
    @Test
    fun sameBytesGiveTheSameId() {
        val bytes = ByteArray(64) { it.toByte() }
        assertEquals(subtitleFontId(bytes), subtitleFontId(bytes.copyOf()))
    }

    @Test
    fun differentBytesGiveDifferentIds() {
        assertNotEquals(subtitleFontId(ByteArray(64)), subtitleFontId(ByteArray(64) { 1 }))
    }

    @Test
    fun idPassesTheInstalledFilterAndMarksVersion8() {
        val id = subtitleFontId(ByteArray(32) { 7 })
        assertTrue(id.matches(Regex("custom-[a-f0-9-]{36}")))
        assertEquals('8', id["custom-".length + 14])
    }

    @Test
    fun builtInAndUnknownIdsPassThroughCurrentId() {
        assertEquals("serif", SubtitleFonts.currentId("serif"))
    }
}
