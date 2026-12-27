package com.nuvio.app.features.rclone

import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RcloneConfigTextTest {
    // "???" and an accent make the base64 use '/', '+' and multi-byte UTF-8, so the URL-safe form differs from the standard one.
    private val conf = "[box]\ntype = dropbox\ntoken = {\"access_token\":\"???>>>~~~\"}\n\n" +
        "[café]\ntype = webdav\nurl = https://example.test/dav?a=1&b=2\n"

    private val standard = Base64.Default.encode(conf.encodeToByteArray())
    private val urlSafe = Base64.UrlSafe.encode(conf.encodeToByteArray())
    private val encrypted = "RCLONE_ENCRYPT_V0:\nZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXp7XPSdqjJRfnI1Q2e3g+v3TXrRksMxxaywREMho2sFp3bqCSXw\n"

    @Test
    fun fixtureUsesTheCharactersThatDifferBetweenAlphabets() {
        assertTrue('+' in standard || '/' in standard)
        assertTrue('-' in urlSafe || '_' in urlSafe)
    }

    @Test
    fun plainConfIsKeptAsIs() {
        assertEquals(conf, RcloneConfigText.resolve(conf))
        assertEquals(conf, RcloneConfigText.resolve("﻿$conf"))
    }

    @Test
    fun standardBase64IsDecoded() {
        assertEquals(conf, RcloneConfigText.resolve(standard))
        assertEquals(conf, RcloneConfigText.resolve(standard.trimEnd('=')))
        assertEquals(conf, RcloneConfigText.resolve("  $standard\n"))
    }

    @Test
    fun urlSafeBase64IsDecodedWithOrWithoutPadding() {
        assertEquals(conf, RcloneConfigText.resolve(urlSafe))
        assertEquals(conf, RcloneConfigText.resolve(urlSafe.trimEnd('=')))
    }

    @Test
    fun wrappedLinesAndSpacesAreIgnored() {
        assertEquals(conf, RcloneConfigText.resolve(standard.chunked(60).joinToString("\n")))
        assertEquals(conf, RcloneConfigText.resolve(standard.chunked(40).joinToString("\r\n")))
        assertEquals(conf, RcloneConfigText.resolve(standard.chunked(10).joinToString(" ")))
    }

    @Test
    fun dataUriPrefixIsStripped() {
        assertEquals(conf, RcloneConfigText.resolve("data:text/plain;base64,$standard"))
        assertEquals(conf, RcloneConfigText.resolve("DATA:application/octet-stream;base64,\n${standard.chunked(50).joinToString("\n")}"))
    }

    @Test
    fun bomInsideTheEncodedConfIsStripped() {
        val withBom = Base64.Default.encode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + conf.encodeToByteArray())
        assertEquals(conf, RcloneConfigText.resolve(withBom))
    }

    @Test
    fun garbageIsRejected() {
        assertNull(RcloneConfigText.resolve(""))
        assertNull(RcloneConfigText.resolve("   \n"))
        assertNull(RcloneConfigText.resolve("hello world, this is not a config"))
        assertNull(RcloneConfigText.resolve("test"))
        assertNull(RcloneConfigText.resolve("a"))
        assertNull(RcloneConfigText.resolve("!!!not base64!!!"))
        assertNull(RcloneConfigText.resolve("data:text/plain;base64,"))
        // Valid base64 of text that is not a conf, of bytes that are not UTF-8, and of a conf-like text with no remote.
        assertNull(RcloneConfigText.resolve(Base64.Default.encode("just some words".encodeToByteArray())))
        assertNull(RcloneConfigText.resolve(Base64.Default.encode(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xC0.toByte(), 0x80.toByte()))))
        assertNull(RcloneConfigText.resolve(Base64.Default.encode("key = value\n".encodeToByteArray())))
    }

    @Test
    fun encryptedConfKeepsTheExistingPath() {
        assertEquals(encrypted, RcloneConfigText.resolve(encrypted))
        // The same file pasted as base64 is handed on too, for the password prompt.
        assertEquals(encrypted, RcloneConfigText.resolve(Base64.Default.encode(encrypted.encodeToByteArray())))
        assertNotNull(RcloneConfigText.resolve("RCLONE_ENCRYPT_V1:\nAAAA\n"))
    }
}
