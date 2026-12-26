package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RcloneConfigCryptoTest {
    // Made with libsodium crypto_secretbox_easy in rclone's layout: key = sha256("[" + password + "][rclone-config]"),
    // nonce = bytes 100..123, three Salsa20 blocks and fourteen Poly1305 blocks long.
    private val encrypted = "RCLONE_ENCRYPT_V0:\n" +
        "ZGVmZ2hpamtsbW5vcHFyc3R1dnd4eXp7XPSdqjJRfnI1Q2e3g+v3TXrRksMxxaywREMho2sFp3bqCSXw18KaGteLPovxsBzW4uIWd96c5nK6XykG9cAWzB8eqtbHWIP0/+E/m41ocGZj8sDD8AqnoXYK8MNadbCM21zhY7PdAL6aKK5ydYSqNCBcuOcaPCLXm8/smkGi10px7Efz4e7Mu6kqODtgB6AF+klKK3seufQMS+Ra7ddKIsmlgTvZBjE7RMVRV0Zuh9E19tSZvmcVB1Lv+wXHi6oY5AJS5HBGWyo+RLZEIe1vtZMUFwspoXpQe28X/17e9KTbCviRac4YV97lYP/0Hmf8LA==\n"
    private val plain = "[box]\ntype = dropbox\n" +
        "token = {\"access_token\":\"abc\",\"token_type\":\"bearer\",\"expiry\":\"2026-01-01T00:00:00Z\"}\n\n" +
        "[vault]\ntype = crypt\nremote = box:vault\npassword = AAAAAAAAAAAAAAAAAAAAAAAAAAAA\n\n" +
        "[azure]\ntype = azureblob\naccount = a\n"
    private val password = "s3cret pass!"

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    @Test
    fun sha256MatchesTheKnownDigests() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            hex(Sha256.digest("abc".encodeToByteArray())),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            hex(Sha256.digest(ByteArray(0))),
        )
        // 56 bytes: the padding spills into a second block.
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            hex(Sha256.digest("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())),
        )
    }

    @Test
    fun plainAndEncryptedConfigsAreToldApart() {
        assertEquals(RcloneConfigCrypto.Kind.Plain, RcloneConfigCrypto.kind(plain))
        assertEquals(RcloneConfigCrypto.Kind.Plain, RcloneConfigCrypto.kind(""))
        assertEquals(RcloneConfigCrypto.Kind.Encrypted, RcloneConfigCrypto.kind(encrypted))
        assertEquals(
            RcloneConfigCrypto.Kind.Encrypted,
            RcloneConfigCrypto.kind("# saved by rclone\n\n; note\n" + encrypted),
        )
        assertEquals(
            RcloneConfigCrypto.Kind.UnsupportedEncryption,
            RcloneConfigCrypto.kind("RCLONE_ENCRYPT_V1:\nAAAA\n"),
        )
    }

    @Test
    fun theRightPasswordOpensTheConfig() {
        val opened = RcloneConfigCrypto.decrypt(encrypted, password)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Correct, opened.check)
        assertEquals(plain, opened.plaintext)
        assertEquals(
            listOf("box", "vault", "azure"),
            RcloneRemotes.parse(opened.plaintext.orEmpty()).map { it.name },
        )
    }

    @Test
    fun aWrongPasswordIsRefusedAndGivesNoPlaintext() {
        val opened = RcloneConfigCrypto.decrypt(encrypted, "s3cret pass?")
        assertEquals(RcloneConfigCrypto.PasswordCheck.Wrong, opened.check)
        assertNull(opened.plaintext)
    }

    @Test
    fun aChangedFileIsRefused() {
        val lines = encrypted.lines().toMutableList()
        val body = lines[1]
        // Flip one character in the middle of the ciphertext.
        val at = body.length / 2
        lines[1] = body.substring(0, at) + (if (body[at] == 'A') 'B' else 'A') + body.substring(at + 1)
        val opened = RcloneConfigCrypto.decrypt(lines.joinToString("\n"), password)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Wrong, opened.check)
    }

    @Test
    fun passwordsThatCannotBeCheckedAreReportedAsUnusable() {
        assertEquals(RcloneConfigCrypto.PasswordCheck.Unusable, RcloneConfigCrypto.decrypt(encrypted, "").check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Unusable, RcloneConfigCrypto.decrypt(encrypted, "   ").check)
        assertEquals(RcloneConfigCrypto.PasswordCheck.Unusable, RcloneConfigCrypto.decrypt(encrypted, "pässword").check)
    }

    @Test
    fun brokenEnvelopesAreCorrupt() {
        assertEquals(RcloneConfigCrypto.PasswordCheck.Corrupt, RcloneConfigCrypto.decrypt("[a]\ntype = x\n", password).check)
        assertEquals(
            RcloneConfigCrypto.PasswordCheck.Corrupt,
            RcloneConfigCrypto.decrypt("RCLONE_ENCRYPT_V0:\n!!!not base64!!!\n", password).check,
        )
        assertEquals(
            RcloneConfigCrypto.PasswordCheck.Corrupt,
            RcloneConfigCrypto.decrypt("RCLONE_ENCRYPT_V0:\nAAAA\n", password).check,
        )
    }
}
