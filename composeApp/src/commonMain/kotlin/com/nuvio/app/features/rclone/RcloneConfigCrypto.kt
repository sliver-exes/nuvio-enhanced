package com.nuvio.app.features.rclone

import kotlin.io.encoding.Base64

/**
 * Reads the envelope of an encrypted rclone.conf and checks a password against it, without handing the
 * file to rclone.
 *
 * That check has to happen here: when rclone cannot decrypt its config it exits the whole process
 * (fs/config/config.go LoadedData: `fs.Fatalf("Failed to load config file ...")`). So the password is verified first
 * and only then given to rclone with config/unlock.
 *
 * Format, rclone v1.76.0 fs/config/crypt.go: a line `RCLONE_ENCRYPT_V0:`, then base64 of
 * `nonce (24) || secretbox(config)`, where the key is `sha256("[" + password + "][rclone-config]")` and secretbox is
 * NaCl XSalsa20-Poly1305 (16 byte tag first). Only the tag is checked, which needs the first 32 bytes of the
 * keystream and one Poly1305 pass over the ciphertext.
 */
internal object RcloneConfigCrypto {
    enum class Kind { Plain, Encrypted, UnsupportedEncryption, OpenSsl, NuvioEnc }

    enum class PasswordCheck { Correct, Wrong, Unusable, Corrupt }

    private const val HEADER = "RCLONE_ENCRYPT_V0:"
    private const val HEADER_PREFIX = "RCLONE_ENCRYPT_V"
    private const val NONCE_SIZE = 24
    private const val TAG_SIZE = 16

    fun kind(config: String): Kind {
        val lines = config.lines()
        val at = firstContentLine(lines)
        if (at < 0) return Kind.Plain
        val line = lines[at].trim()
        return when {
            line == HEADER -> Kind.Encrypted
            line.startsWith(HEADER_PREFIX) -> Kind.UnsupportedEncryption
            line.startsWith(NuvioEncConfig.PREFIX) -> Kind.NuvioEnc
            line.startsWith(OpenSslConfig.BASE64_PREFIX) -> Kind.OpenSsl
            else -> Kind.Plain
        }
    }

    /** [plaintext] is set only when [check] is [PasswordCheck.Correct]. It is parsed and dropped, never stored. */
    class Opened(val check: PasswordCheck, val plaintext: String? = null)

    /**
     * Opens any of the password formats: rclone's own, `openssl enc -aes-256-cbc -pbkdf2 -a` and `NUVIOENC1:`. Never
     * throws for a bad password or a damaged text; [Opened.check] says what happened.
     */
    fun decrypt(config: String, password: String): Opened = when (kind(config)) {
        Kind.OpenSsl -> OpenSslConfig.decrypt(config, password)
        Kind.NuvioEnc -> NuvioEncConfig.decrypt(config, password)
        else -> decryptRclone(config, password)
    }

    /**
     * Seals [conf] in rclone's own format (the writer is fs/config/crypt.go Encrypt, v1.76.0 lines 220-256): the
     * comment, a blank line, `RCLONE_ENCRYPT_V0:`, then base64 of nonce(24) || secretbox(conf). [password] must be
     * ASCII (rclone's NFKC step is the identity then).
     */
    fun encrypt(conf: String, password: String, nonce: ByteArray): String {
        require(nonce.size == NONCE_SIZE && password.isNotBlank() && password.all { it.code in 1..127 })
        val key = Sha256.digest("[$password][rclone-config]".encodeToByteArray())
        val box = boxSeal(key, nonce, conf.encodeToByteArray())
        return "# Encrypted rclone configuration File\n\n$HEADER\n" + Base64.encode(nonce + box)
    }

    /** NaCl secretbox (XSalsa20-Poly1305): tag(16) || ciphertext. */
    internal fun boxSeal(key: ByteArray, nonce: ByteArray, data: ByteArray): ByteArray {
        val subKey = hsalsa20(key, nonce.copyOfRange(0, 16))
        val nonce8 = nonce.copyOfRange(16, 24)
        val cipher = ByteArray(data.size)
        var blockIndex = -1L
        var stream = ByteArray(64)
        for (i in data.indices) {
            val pos = 32 + i
            val index = (pos / 64).toLong()
            if (index != blockIndex) {
                stream = salsa20Block(subKey, nonce8, index)
                blockIndex = index
            }
            cipher[i] = (data[i].toInt() xor stream[pos % 64].toInt()).toByte()
        }
        val polyKey = salsa20Block(subKey, nonce8, 0L).copyOfRange(0, 32)
        return poly1305(polyKey, cipher, 0, cipher.size) + cipher
    }

    /** The plaintext of a [boxSeal] result, or null when the tag does not match. */
    internal fun boxOpen(key: ByteArray, nonce: ByteArray, sealed: ByteArray): ByteArray? {
        if (sealed.size < TAG_SIZE || !tagMatches(sealed, nonce, key)) return null
        return decryptBody(sealed, nonce, key)
    }

    private fun decryptRclone(config: String, password: String): Opened {
        // rclone normalises the password to NFKC before hashing; that is the identity for ASCII only, and
        // there is no normaliser in common code. Refuse rather than risk a wrong "incorrect password".
        if (password.isBlank() || password.any { it.code > 127 }) return Opened(PasswordCheck.Unusable)
        val lines = config.lines()
        val at = firstContentLine(lines)
        if (at < 0 || lines[at].trim() != HEADER) return Opened(PasswordCheck.Corrupt)
        val body = lines.drop(at + 1).joinToString("").filterNot { it.isWhitespace() }
        val box = try {
            Base64.decode(body)
        } catch (e: IllegalArgumentException) {
            return Opened(PasswordCheck.Corrupt)
        }
        if (box.size < NONCE_SIZE + TAG_SIZE) return Opened(PasswordCheck.Corrupt)
        val key = Sha256.digest("[$password][rclone-config]".encodeToByteArray())
        val nonce = box.copyOfRange(0, NONCE_SIZE)
        val sealed = box.copyOfRange(NONCE_SIZE, box.size)
        if (!tagMatches(sealed, nonce, key)) return Opened(PasswordCheck.Wrong)
        return Opened(PasswordCheck.Correct, decryptBody(sealed, nonce, key).decodeToString())
    }

    fun verifyPassword(config: String, password: String): PasswordCheck = decrypt(config, password).check

    private fun decryptBody(sealed: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray {
        val subKey = hsalsa20(key, nonce.copyOfRange(0, 16))
        val nonce8 = nonce.copyOfRange(16, 24)
        val cipher = sealed.copyOfRange(TAG_SIZE, sealed.size)
        val out = ByteArray(cipher.size)
        var blockIndex = -1L
        var stream = ByteArray(64)
        for (i in out.indices) {
            val pos = 32 + i // the first 32 keystream bytes are the Poly1305 key
            val index = (pos / 64).toLong()
            if (index != blockIndex) {
                stream = salsa20Block(subKey, nonce8, index)
                blockIndex = index
            }
            out[i] = (cipher[i].toInt() xor stream[pos % 64].toInt()).toByte()
        }
        return out
    }

    private fun firstContentLine(lines: List<String>): Int =
        lines.indexOfFirst { raw ->
            val line = raw.trim()
            line.isNotEmpty() && !line.startsWith(';') && !line.startsWith('#')
        }

    internal fun tagMatches(sealed: ByteArray, nonce: ByteArray, key: ByteArray): Boolean {
        val subKey = hsalsa20(key, nonce.copyOfRange(0, 16))
        val polyKey = salsa20Block(subKey, nonce.copyOfRange(16, 24), 0L).copyOfRange(0, 32)
        val expected = poly1305(polyKey, sealed, TAG_SIZE, sealed.size - TAG_SIZE)
        var diff = 0
        for (i in 0 until TAG_SIZE) diff = diff or (expected[i].toInt() xor sealed[i].toInt())
        return diff == 0
    }

    private val sigma = intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574)

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xff) or
            ((b[o + 1].toInt() and 0xff) shl 8) or
            ((b[o + 2].toInt() and 0xff) shl 16) or
            ((b[o + 3].toInt() and 0xff) shl 24)

    private fun le32Long(b: ByteArray, o: Int): Long = le32(b, o).toLong() and 0xffffffffL

    private fun putLe32(out: ByteArray, o: Int, v: Int) {
        out[o] = v.toByte()
        out[o + 1] = (v ushr 8).toByte()
        out[o + 2] = (v ushr 16).toByte()
        out[o + 3] = (v ushr 24).toByte()
    }

    private fun initialState(key: ByteArray, tail16: ByteArray) = intArrayOf(
        sigma[0], le32(key, 0), le32(key, 4), le32(key, 8),
        le32(key, 12), sigma[1], le32(tail16, 0), le32(tail16, 4),
        le32(tail16, 8), le32(tail16, 12), sigma[2], le32(key, 16),
        le32(key, 20), le32(key, 24), le32(key, 28), sigma[3],
    )

    private fun quarter(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[b] = x[b] xor (x[a] + x[d]).rotateLeft(7)
        x[c] = x[c] xor (x[b] + x[a]).rotateLeft(9)
        x[d] = x[d] xor (x[c] + x[b]).rotateLeft(13)
        x[a] = x[a] xor (x[d] + x[c]).rotateLeft(18)
    }

    private fun rounds(x: IntArray) {
        repeat(10) {
            quarter(x, 0, 4, 8, 12); quarter(x, 5, 9, 13, 1); quarter(x, 10, 14, 2, 6); quarter(x, 15, 3, 7, 11)
            quarter(x, 0, 1, 2, 3); quarter(x, 5, 6, 7, 4); quarter(x, 10, 11, 8, 9); quarter(x, 15, 12, 13, 14)
        }
    }

    private fun hsalsa20(key: ByteArray, nonce16: ByteArray): ByteArray {
        val x = initialState(key, nonce16)
        rounds(x)
        val out = ByteArray(32)
        intArrayOf(0, 5, 10, 15, 6, 7, 8, 9).forEachIndexed { i, word -> putLe32(out, i * 4, x[word]) }
        return out
    }

    /** One 64 byte block of the Salsa20 keystream for an 8 byte nonce. */
    private fun salsa20Block(key: ByteArray, nonce8: ByteArray, counter: Long): ByteArray {
        val x = initialState(key, nonce8 + ByteArray(8) { (counter ushr (8 * it)).toByte() })
        val original = x.copyOf()
        rounds(x)
        val out = ByteArray(64)
        for (i in 0 until 16) putLe32(out, i * 4, x[i] + original[i])
        return out
    }

    /** Poly1305 (26 bit limbs) of data[offset until offset + length]; the key is 32 bytes. */
    private fun poly1305(key: ByteArray, data: ByteArray, offset: Int, length: Int): ByteArray {
        val m26 = 0x3ffffffL
        val r0 = le32Long(key, 0) and 0x3ffffffL
        val r1 = (le32Long(key, 3) shr 2) and 0x3ffff03L
        val r2 = (le32Long(key, 6) shr 4) and 0x3ffc0ffL
        val r3 = (le32Long(key, 9) shr 6) and 0x3f03fffL
        val r4 = (le32Long(key, 12) shr 8) and 0x00fffffL
        val s1 = r1 * 5
        val s2 = r2 * 5
        val s3 = r3 * 5
        val s4 = r4 * 5
        var h0 = 0L
        var h1 = 0L
        var h2 = 0L
        var h3 = 0L
        var h4 = 0L
        var pos = 0
        while (pos < length) {
            val block = ByteArray(16)
            val take = minOf(16, length - pos)
            data.copyInto(block, 0, offset + pos, offset + pos + take)
            var hibit = 1L shl 24
            if (take < 16) {
                block[take] = 1
                hibit = 0L
            }
            pos += take
            h0 += le32Long(block, 0) and m26
            h1 += (le32Long(block, 3) shr 2) and m26
            h2 += (le32Long(block, 6) shr 4) and m26
            h3 += (le32Long(block, 9) shr 6) and m26
            h4 += (le32Long(block, 12) shr 8) or hibit
            val d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
            var d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2
            var d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3
            var d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4
            var d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0
            var c = d0 shr 26
            h0 = d0 and m26
            d1 += c
            c = d1 shr 26
            h1 = d1 and m26
            d2 += c
            c = d2 shr 26
            h2 = d2 and m26
            d3 += c
            c = d3 shr 26
            h3 = d3 and m26
            d4 += c
            c = d4 shr 26
            h4 = d4 and m26
            h0 += c * 5
            c = h0 shr 26
            h0 = h0 and m26
            h1 += c
        }
        var c = h1 shr 26
        h1 = h1 and m26
        h2 += c
        c = h2 shr 26
        h2 = h2 and m26
        h3 += c
        c = h3 shr 26
        h3 = h3 and m26
        h4 += c
        c = h4 shr 26
        h4 = h4 and m26
        h0 += c * 5
        c = h0 shr 26
        h0 = h0 and m26
        h1 += c
        var g0 = h0 + 5
        c = g0 shr 26
        g0 = g0 and m26
        var g1 = h1 + c
        c = g1 shr 26
        g1 = g1 and m26
        var g2 = h2 + c
        c = g2 shr 26
        g2 = g2 and m26
        var g3 = h3 + c
        c = g3 shr 26
        g3 = g3 and m26
        val g4 = h4 + c - (1L shl 26)
        if (g4 >= 0) {
            h0 = g0
            h1 = g1
            h2 = g2
            h3 = g3
            h4 = g4 and m26
        }
        val mask32 = 0xffffffffL
        val t0 = (h0 or (h1 shl 26)) and mask32
        val t1 = ((h1 shr 6) or (h2 shl 20)) and mask32
        val t2 = ((h2 shr 12) or (h3 shl 14)) and mask32
        val t3 = ((h3 shr 18) or (h4 shl 8)) and mask32
        val out = ByteArray(16)
        var f = t0 + le32Long(key, 16)
        putLe32(out, 0, f.toInt())
        f = t1 + le32Long(key, 20) + (f ushr 32)
        putLe32(out, 4, f.toInt())
        f = t2 + le32Long(key, 24) + (f ushr 32)
        putLe32(out, 8, f.toInt())
        f = t3 + le32Long(key, 28) + (f ushr 32)
        putLe32(out, 12, f.toInt())
        return out
    }
}

internal object Sha256 {
    private val k = intArrayOf(
        0x428a2f98, 0x71374491, 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
        0x3956c25b, 0x59f111f1, 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
        0xd807aa98.toInt(), 0x12835b01, 0x243185be, 0x550c7dc3,
        0x72be5d74, 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
        0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6, 0x240ca1cc,
        0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
        0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
        0x650a7354, 0x766a0abb, 0x81c2c92e.toInt(), 0x92722c85.toInt(),
        0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
        0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5,
        0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814.toInt(), 0x8cc70208.toInt(),
        0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
    )

    internal fun initialState() = intArrayOf(
        0x6a09e667, 0xbb67ae85.toInt(), 0x3c6ef372, 0xa54ff53a.toInt(),
        0x510e527f, 0x9b05688c.toInt(), 0x1f83d9ab, 0x5be0cd19,
    )

    /** One 64 byte block of [data] at [offset] folded into the state [h]; [w] is 64 ints of scratch. */
    internal fun compress(h: IntArray, w: IntArray, data: ByteArray, offset: Int) {
        for (i in 0 until 16) {
            val o = offset + i * 4
            w[i] = ((data[o].toInt() and 0xff) shl 24) or ((data[o + 1].toInt() and 0xff) shl 16) or
                ((data[o + 2].toInt() and 0xff) shl 8) or (data[o + 3].toInt() and 0xff)
        }
        for (i in 16 until 64) {
            val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
            val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
            w[i] = w[i - 16] + s0 + w[i - 7] + s1
        }
        var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
        var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
        for (i in 0 until 64) {
            val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
            val ch = (e and f) xor (e.inv() and g)
            val t1 = hh + s1 + ch + k[i] + w[i]
            val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
            val maj = (a and b) xor (a and c) xor (b and c)
            val t2 = s0 + maj
            hh = g; g = f; f = e; e = d + t1
            d = c; c = b; b = a; a = t1 + t2
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh
    }

    fun digest(message: ByteArray): ByteArray {
        val h = initialState()
        val bitLength = message.size.toLong() * 8
        val paddedSize = ((message.size + 8) / 64 + 1) * 64
        val padded = ByteArray(paddedSize)
        message.copyInto(padded)
        padded[message.size] = 0x80.toByte()
        for (i in 0 until 8) padded[paddedSize - 1 - i] = (bitLength ushr (8 * i)).toByte()
        val w = IntArray(64)
        for (block in 0 until paddedSize step 64) compress(h, w, padded, block)
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (h[i] ushr 24).toByte()
            out[i * 4 + 1] = (h[i] ushr 16).toByte()
            out[i * 4 + 2] = (h[i] ushr 8).toByte()
            out[i * 4 + 3] = h[i].toByte()
        }
        return out
    }
}
