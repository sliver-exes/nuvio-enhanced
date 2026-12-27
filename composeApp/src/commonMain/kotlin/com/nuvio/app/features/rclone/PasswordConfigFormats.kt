package com.nuvio.app.features.rclone

import kotlin.io.encoding.Base64

private val lenientBase64 = Base64.Default.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)

/** Base64 of any alphabet (standard or URL-safe), padded or not, with whitespace anywhere. Null when it is not base64. */
internal fun decodeLenientBase64(text: String): ByteArray? {
    val body = text.filterNot { it.isWhitespace() }.trimEnd('=').replace('-', '+').replace('_', '/')
    if (body.isEmpty()) return null
    return try {
        lenientBase64.decode(body)
    } catch (e: IllegalArgumentException) {
        null
    }
}

/**
 * `openssl enc -aes-256-cbc -pbkdf2 -a -A`: the text is base64 of `"Salted__" || salt(8) || ciphertext`; key and IV are
 * the 48 bytes of PBKDF2-HMAC-SHA256(password, salt, 10000 iterations) (openssl's -pbkdf2 default, iter 10000, digest
 * sha256), the cipher is AES-256-CBC with PKCS#7 padding. Raw or wrapped once more in base64 both reach here (see
 * [RcloneConfigText.resolve]). The vectors in the tests were made by the openssl 3.0.13 CLI.
 */
internal object OpenSslConfig {
    const val BASE64_PREFIX = "U2FsdGVkX1" // base64 of "Salted__" and the first salt bytes' top bits
    private const val MAGIC = "Salted__"
    private const val ITERATIONS = 10_000

    fun decrypt(text: String, password: String): RcloneConfigCrypto.Opened {
        if (password.isEmpty()) return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Unusable)
        val raw = decodeLenientBase64(text) ?: return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        if (raw.size < 16 + 16 || raw.copyOfRange(0, 8).decodeToString() != MAGIC) {
            return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        }
        if ((raw.size - 16) % 16 != 0) return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        val salt = raw.copyOfRange(8, 16)
        val derived = Hmac.pbkdf2Sha256(password.encodeToByteArray(), salt, ITERATIONS, 48)
        val plain = Aes256.cbcDecrypt(derived.copyOfRange(0, 32), derived.copyOfRange(32, 48), raw.copyOfRange(16, raw.size))
            ?: return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        val pad = plain.last().toInt() and 0xff
        val padOk = pad in 1..16 && plain.size >= pad && (plain.size - pad until plain.size).all { (plain[it].toInt() and 0xff) == pad }
        if (!padOk) return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Wrong)
        val text2 = try {
            plain.copyOfRange(0, plain.size - pad).decodeToString(throwOnInvalidSequence = true)
        } catch (e: kotlin.text.CharacterCodingException) {
            return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Wrong)
        }
        val conf = RcloneConfigText.innerConf(text2) ?: return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Correct, conf)
    }
}

/**
 * Nuvio's own format, made by the in-app "Encrypt a config" action:
 * `NUVIOENC1:` + base64(version(1) = 1 | iterations(4, big endian) | salt(16) | nonce(12) | AES-256-GCM ciphertext + tag(16)).
 * The key is PBKDF2-HMAC-SHA256(UTF-8 password, salt, iterations, 32 bytes); the first 21 bytes (version, iterations,
 * salt) are the GCM associated data, so a changed iteration count fails the tag. The count is read from the text, so
 * it can be raised later without a new version; [MAX_ITERATIONS] keeps a crafted text from holding the phone for minutes.
 */
internal object NuvioEncConfig {
    const val PREFIX = "NUVIOENC1:"
    const val VERSION = 1
    const val ITERATIONS = 600_000
    const val MAX_ITERATIONS = 5_000_000
    private const val HEADER = 1 + 4 + 16

    fun encrypt(
        conf: String,
        password: String,
        salt: ByteArray,
        nonce: ByteArray,
        iterations: Int = ITERATIONS,
    ): String {
        require(salt.size == 16 && nonce.size == AesGcm.NONCE_SIZE && iterations in 1..MAX_ITERATIONS && password.isNotEmpty())
        val header = ByteArray(HEADER)
        header[0] = VERSION.toByte()
        for (i in 0 until 4) header[1 + i] = (iterations ushr (24 - 8 * i)).toByte()
        salt.copyInto(header, 5)
        val key = Hmac.pbkdf2Sha256(password.encodeToByteArray(), salt, iterations, 32)
        val sealed = AesGcm.seal(key, nonce, header, conf.encodeToByteArray())
        key.fill(0)
        return PREFIX + Base64.Default.encode(header + nonce + sealed)
    }

    fun decrypt(text: String, password: String): RcloneConfigCrypto.Opened {
        if (password.isEmpty()) return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Unusable)
        val body = text.trim().removePrefix(PREFIX)
        val raw = decodeLenientBase64(body) ?: return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        if (raw.size < HEADER + AesGcm.NONCE_SIZE + AesGcm.TAG_SIZE || raw[0].toInt() != VERSION) {
            return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        }
        var iterations = 0
        for (i in 0 until 4) iterations = (iterations shl 8) or (raw[1 + i].toInt() and 0xff)
        if (iterations !in 1..MAX_ITERATIONS) return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        val header = raw.copyOfRange(0, HEADER)
        val salt = raw.copyOfRange(5, HEADER)
        val nonce = raw.copyOfRange(HEADER, HEADER + AesGcm.NONCE_SIZE)
        val key = Hmac.pbkdf2Sha256(password.encodeToByteArray(), salt, iterations, 32)
        val plain = AesGcm.open(key, nonce, header, raw.copyOfRange(HEADER + AesGcm.NONCE_SIZE, raw.size))
        key.fill(0)
        // GCM cannot tell a wrong password from a changed text: both are "not opened", and the person may retry.
        if (plain == null) return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Wrong)
        val inner = try {
            plain.decodeToString(throwOnInvalidSequence = true)
        } catch (e: kotlin.text.CharacterCodingException) {
            return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        }
        val conf = RcloneConfigText.innerConf(inner) ?: return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Corrupt)
        return RcloneConfigCrypto.Opened(RcloneConfigCrypto.PasswordCheck.Correct, conf)
    }
}
