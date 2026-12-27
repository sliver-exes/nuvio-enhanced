package com.nuvio.app.features.rclone

import com.nuvio.app.features.livetv.LiveTvSecretStore
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private class MapSecrets : LiveTvSecretStore {
    val map = HashMap<String, String>()
    override fun read(key: String) = map[key]
    override fun write(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
}

private fun seeded(start: Int): (Int) -> ByteArray {
    var n = start
    return { size -> ByteArray(size) { (n++ * 31 + 7).toByte() } }
}

class RcloneConfigSecurityTest {
    private val v = RcloneSecVectors
    private fun open(text: String, password: String) = RcloneConfigCrypto.decrypt(text, password)

    // ---- format (a): rclone's own, written by rclone v1.76.0 -------------------------------------------------

    @Test
    fun rcloneEncryptedByTheRealCliOpens() {
        val opened = open(v.rcloneEncrypted, v.PASSWORD)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check)
        assertEquals(listOf("box", "café"), RcloneRemotes.parse(opened.plaintext!!).map { it.name })
        assertTrue("pass = 6kXq2gq6b1XEgM9mHgxvMQ" in opened.plaintext!!)
    }

    @Test
    fun rcloneWrongPasswordGivesNoPlaintext() {
        val opened = open(v.rcloneEncrypted, "not-the-password")
        assertEquals(RcloneConfigCrypto.PasswordCheck.Wrong, opened.check)
        assertNull(opened.plaintext)
    }

    @Test
    fun ourRcloneWriterRoundTripsAndKeepsRcloneHeader() {
        val pass = "a1".repeat(32)
        val text = RcloneConfigCrypto.encrypt(v.plainConf, pass, seeded(1)(24))
        assertTrue(text.startsWith("# Encrypted rclone configuration File\n\nRCLONE_ENCRYPT_V0:\n"))
        assertEquals(RcloneConfigCrypto.Kind.Encrypted, RcloneConfigCrypto.kind(text))
        assertEquals(v.plainConf, open(text, pass).plaintext)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Wrong, open(text, "b1".repeat(32)).check)
        assertFalse("webdav" in text || "alice" in text)
    }

    // ---- format (b): openssl enc -aes-256-cbc -pbkdf2 -a -A ---------------------------------------------------

    @Test
    fun opensslVectorOpensRawAndWrapped() {
        val raw = v.opensslBase64
        val wrappedOnce = Base64.Default.encode(raw.encodeToByteArray())
        val sixtyFourColumns = raw.chunked(64).joinToString("\n")
        for (input in listOf(raw, wrappedOnce, sixtyFourColumns, "  $raw\n", wrappedOnce.chunked(76).joinToString("\r\n"))) {
            val resolved = assertNotNull(RcloneConfigText.resolve(input), input.take(20))
            assertEquals(RcloneConfigCrypto.Kind.OpenSsl, RcloneConfigCrypto.kind(resolved))
            val opened = open(resolved, v.PASSWORD)
            assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check)
            assertEquals(v.plainConf, opened.plaintext)
        }
    }

    @Test
    fun opensslBlockMultipleAndNonAsciiPassword() {
        val opened = open(v.opensslP32Base64, v.P32_PASSWORD)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check)
        assertEquals(v.p32Conf, opened.plaintext)
    }

    @Test
    fun opensslWrongPasswordIsRetryableNotACrash() {
        repeat(3) { i ->
            val opened = open(v.opensslBase64, "wrong-$i")
            assertTrue(opened.check == RcloneConfigCrypto.PasswordCheck.Wrong, "attempt $i: ${opened.check}")
            assertNull(opened.plaintext)
        }
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, open(v.opensslBase64, v.PASSWORD).check)
    }

    @Test
    fun opensslDamagedTextsAreCorruptOrWrongNeverAnException() {
        val raw = Base64.Default.decode(v.opensslBase64)
        fun text(bytes: ByteArray) = Base64.Default.encode(bytes)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, open("U2FsdGVkX1", v.PASSWORD).check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, open(text(raw.copyOf(raw.size - 3)), v.PASSWORD).check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, open("U2FsdGVkX1!!!!", v.PASSWORD).check)
        val flipped = raw.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNotEquals(RcloneConfigCrypto.PasswordCheck.Correct, open(text(flipped), v.PASSWORD).check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Unusable, open(v.opensslBase64, "").check)
    }

    @Test
    fun theThreeFormatsAreToldApart() {
        assertEquals(RcloneConfigCrypto.Kind.Plain, RcloneConfigCrypto.kind(v.plainConf))
        assertEquals(RcloneConfigCrypto.Kind.Encrypted, RcloneConfigCrypto.kind(v.rcloneEncrypted))
        assertEquals(RcloneConfigCrypto.Kind.OpenSsl, RcloneConfigCrypto.kind(v.opensslBase64))
        val nuvio = NuvioEncConfig.encrypt(v.plainConf, "pw", seeded(2)(16), seeded(3)(12), iterations = 1000)
        assertEquals(RcloneConfigCrypto.Kind.NuvioEnc, RcloneConfigCrypto.kind(nuvio))
        val wrapped = Base64.Default.encode(nuvio.encodeToByteArray())
        assertEquals(nuvio, RcloneConfigText.resolve(wrapped))
        assertEquals(nuvio, RcloneConfigText.resolve(nuvio))
    }

    // ---- NUVIOENC1 ------------------------------------------------------------------------------------------

    @Test
    fun nuvioEncRoundTripWithTheDefaultIterations() {
        val text = NuvioEncConfig.encrypt(v.plainConf, "pässword ünï", seeded(5)(16), seeded(9)(12))
        assertTrue(text.startsWith("NUVIOENC1:"))
        val raw = Base64.Default.decode(text.removePrefix("NUVIOENC1:"))
        assertEquals(1, raw[0].toInt())
        assertEquals(600_000, ((raw[1].toInt() and 0xff) shl 24) or ((raw[2].toInt() and 0xff) shl 16) or ((raw[3].toInt() and 0xff) shl 8) or (raw[4].toInt() and 0xff))
        assertEquals(1 + 4 + 16 + 12 + v.plainConf.encodeToByteArray().size + 16, raw.size)
        val opened = open(text, "pässword ünï")
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check)
        assertEquals(v.plainConf, opened.plaintext)
    }

    @Test
    fun nuvioEncWrongPasswordAndTamperingFailCleanly() {
        val text = NuvioEncConfig.encrypt(v.plainConf, "right", seeded(5)(16), seeded(9)(12), iterations = 2000)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Wrong, open(text, "wrong").check)
        assertNull(open(text, "wrong").plaintext)
        val raw = Base64.Default.decode(text.removePrefix("NUVIOENC1:"))
        // every region: iteration count, salt, nonce, ciphertext, tag
        for (index in listOf(3, 7, 25, 40, raw.size - 1)) {
            val changed = raw.copyOf().also { it[index] = (it[index].toInt() xor 0x40).toByte() }
            val opened = open("NUVIOENC1:" + Base64.Default.encode(changed), "right")
            assertNotEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check, "byte $index")
            assertNull(opened.plaintext)
        }
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, open("NUVIOENC1:", "right").check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, open("NUVIOENC1:AAAA", "right").check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, open("NUVIOENC1:%%%%", "right").check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Unusable, open(text, "").check)
    }

    @Test
    fun nuvioEncReadsTheIterationCountFromTheTextAndCapsIt() {
        val low = NuvioEncConfig.encrypt(v.plainConf, "pw", seeded(1)(16), seeded(2)(12), iterations = 1)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, open(low, "pw").check)
        val raw = Base64.Default.decode(low.removePrefix("NUVIOENC1:")).also {
            it[1] = 0x7f
        }
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, open("NUVIOENC1:" + Base64.Default.encode(raw), "pw").check)
    }

    // ---- the in-app Encrypt action ---------------------------------------------------------------------------

    @Test
    fun encryptThenImportRoundTrip() {
        val result = RcloneConfigEncrypt.encrypt(v.plainConf, "s3cret", "s3cret", seeded(4))
        val text = (result as RcloneConfigEncrypt.Result.Ok).text
        assertFalse("alice" in text)
        // what the paste box does with it, then the password popup
        val resolved = assertNotNull(RcloneConfigText.resolve(text))
        assertEquals(RcloneConfigCrypto.Kind.NuvioEnc, RcloneConfigCrypto.kind(resolved))
        assertEquals(v.plainConf, open(resolved, "s3cret").plaintext)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Wrong, open(resolved, "s3cre").check)
    }

    @Test
    fun encryptActionTakesBase64ConfAndRefusesTheRest() {
        val b64 = Base64.Default.encode(v.plainConf.encodeToByteArray())
        assertTrue(RcloneConfigEncrypt.encrypt(b64, "pw", "pw", seeded(4)) is RcloneConfigEncrypt.Result.Ok)
        assertEquals(RcloneConfigEncrypt.Result.BadPassword, RcloneConfigEncrypt.encrypt(v.plainConf, "pw", "px", seeded(4)))
        assertEquals(RcloneConfigEncrypt.Result.BadPassword, RcloneConfigEncrypt.encrypt(v.plainConf, "", "", seeded(4)))
        assertEquals(RcloneConfigEncrypt.Result.BadConfig, RcloneConfigEncrypt.encrypt("hello", "pw", "pw", seeded(4)))
        assertEquals(RcloneConfigEncrypt.Result.BadConfig, RcloneConfigEncrypt.encrypt(v.rcloneEncrypted, "pw", "pw", seeded(4)))
        assertEquals(RcloneConfigEncrypt.Result.BadConfig, RcloneConfigEncrypt.encrypt(v.opensslBase64, "pw", "pw", seeded(4)))
    }

    // ---- at rest: the vault ----------------------------------------------------------------------------------

    @Test
    fun sealedConfHoldsNoPlaintextAndOpensWithTheVault() {
        val secrets = MapSecrets()
        val vault = RcloneConfigVault(secrets, seeded(11))
        val sealed = vault.seal(v.plainConf)
        assertEquals(64, sealed.passphrase.length)
        assertEquals(RcloneConfigCrypto.Kind.Encrypted, RcloneConfigCrypto.kind(sealed.confText))
        for (secret in listOf("alice", "6kXq2gq6b1XEgM9mHgxvMQ", "example.test", "webdav")) {
            assertFalse(secret in sealed.confText, secret)
            assertFalse(secret in sealed.keyFileText, secret)
        }
        assertFalse(sealed.passphrase in sealed.keyFileText || sealed.passphrase in sealed.confText)
        assertEquals(64, secrets.map[RcloneConfigVault.KEY_NAME]?.length)
        val opened = vault.open(sealed.keyFileText) as RcloneConfigVault.Opened.Ok
        assertEquals(sealed.passphrase, opened.passphrase)
        assertEquals(v.plainConf, open(sealed.confText, opened.passphrase).plaintext)
    }

    @Test
    fun aLostKeyIsReportedAndEachSealUsesAFreshPassphrase() {
        val secrets = MapSecrets()
        val vault = RcloneConfigVault(secrets, seeded(21))
        val first = vault.seal(v.plainConf)
        val second = vault.seal(v.plainConf)
        assertNotEquals(first.passphrase, second.passphrase)
        assertEquals(secrets.map.size, 1)
        secrets.map.clear()
        assertEquals(RcloneConfigVault.Opened.KeyLost, vault.open(first.keyFileText))
        // another key cannot open it either
        RcloneConfigVault(secrets, seeded(99)).seal(v.plainConf)
        assertEquals(RcloneConfigVault.Opened.KeyLost, RcloneConfigVault(secrets, seeded(5)).open(first.keyFileText))
        assertEquals(RcloneConfigVault.Opened.KeyLost, RcloneConfigVault(secrets).open("garbage"))
    }

}
