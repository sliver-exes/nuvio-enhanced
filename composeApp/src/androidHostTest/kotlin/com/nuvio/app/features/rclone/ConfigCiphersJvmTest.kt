package com.nuvio.app.features.rclone

import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** The pure-Kotlin ciphers against the JDK's own (javax.crypto), an implementation that shares no code with them. */
class ConfigCiphersJvmTest {
    @Test
    fun gcmMatchesTheJdk() {
        for (size in listOf(0, 1, 15, 16, 17, 77, 1000)) {
            val key = ByteArray(32) { (it * 5).toByte() }
            val nonce = ByteArray(12) { (it + 1).toByte() }
            val aad = ByteArray(21) { 9 }
            val plain = ByteArray(size) { (it * 3).toByte() }
            val jdk = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(aad)
            }.doFinal(plain)
            assertContentEquals(jdk, AesGcm.seal(key, nonce, aad, plain), "seal $size")
            assertContentEquals(plain, AesGcm.open(key, nonce, aad, jdk), "open $size")
        }
    }

    @Test
    fun pbkdf2MatchesTheJdk() {
        for ((iterations, length) in listOf(1 to 32, 1000 to 32, 10_000 to 48, 4096 to 70)) {
            val jdk = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec("pässword".toCharArray(), ByteArray(16) { 3 }, iterations, length * 8)).encoded
            assertContentEquals(jdk, Hmac.pbkdf2Sha256("pässword".encodeToByteArray(), ByteArray(16) { 3 }, iterations, length), "$iterations/$length")
        }
    }

    @Test
    fun aNuvioEncTextOpensWithPlainJdkCalls() {
        val text = NuvioEncConfig.encrypt("[a]\ntype = local\n", "pw", ByteArray(16) { 1 }, ByteArray(12) { 2 }, iterations = 5000)
        val raw = java.util.Base64.getDecoder().decode(text.removePrefix("NUVIOENC1:"))
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec("pw".toCharArray(), raw.copyOfRange(5, 21), 5000, 256)).encoded
        val plain = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw.copyOfRange(21, 33)))
            updateAAD(raw.copyOfRange(0, 21))
        }.doFinal(raw.copyOfRange(33, raw.size))
        assertEquals("[a]\ntype = local\n", plain.decodeToString())
    }
}
