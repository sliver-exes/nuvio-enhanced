package com.nuvio.app.features.rclone

/**
 * The block cipher and key-derivation pieces the config import needs, in common code so Android and iOS read the same
 * formats with the same bytes: AES-256 (FIPS 197), CBC (openssl enc), GCM (NIST SP 800-38D), HMAC-SHA256 (RFC 2104)
 * and PBKDF2 (RFC 8018). Checked against vectors made by the real openssl CLI (ConfigCiphersTest).
 */
internal object Aes256 {
    private val sbox = IntArray(256)
    private val inv = IntArray(256)

    init {
        // The S-box from its definition (multiplicative inverse in GF(2^8), then the affine map), not from a typed table.
        var p = 1
        var q = 1
        do {
            p = (p xor (p shl 1) xor (if (p and 0x80 != 0) 0x11B else 0)) and 0xff
            q = q xor (q shl 1)
            q = q xor (q shl 2)
            q = q xor (q shl 4)
            q = q and 0xff
            if (q and 0x80 != 0) q = q xor 0x09
            val x = q xor rotl8(q, 1) xor rotl8(q, 2) xor rotl8(q, 3) xor rotl8(q, 4)
            sbox[p] = (x xor 0x63) and 0xff
        } while (p != 1)
        sbox[0] = 0x63
        for (i in 0 until 256) inv[sbox[i]] = i
    }

    private fun rotl8(x: Int, n: Int) = ((x shl n) or (x ushr (8 - n))) and 0xff

    private fun xtime(a: Int) = ((a shl 1) xor (if (a and 0x80 != 0) 0x1b else 0)) and 0xff

    private fun mul(a: Int, b: Int): Int {
        var x = a
        var y = b
        var r = 0
        while (y != 0) {
            if (y and 1 != 0) r = r xor x
            x = xtime(x)
            y = y ushr 1
        }
        return r
    }

    /** The 15 round keys of a 32 byte key, 16 bytes each, column-major like the state. */
    class Key(key: ByteArray) {
        val round = ByteArray(16 * 15)

        init {
            require(key.size == 32) { "AES-256 needs a 32 byte key" }
            val w = IntArray(60)
            for (i in 0 until 8) {
                w[i] = ((key[4 * i].toInt() and 0xff) shl 24) or ((key[4 * i + 1].toInt() and 0xff) shl 16) or
                    ((key[4 * i + 2].toInt() and 0xff) shl 8) or (key[4 * i + 3].toInt() and 0xff)
            }
            var rcon = 1
            for (i in 8 until 60) {
                var t = w[i - 1]
                if (i % 8 == 0) {
                    t = subWord((t shl 8) or (t ushr 24)) xor (rcon shl 24)
                    rcon = xtime(rcon)
                } else if (i % 8 == 4) {
                    t = subWord(t)
                }
                w[i] = w[i - 8] xor t
            }
            for (i in 0 until 60) for (b in 0 until 4) round[4 * i + b] = (w[i] ushr (24 - 8 * b)).toByte()
        }

        private fun subWord(x: Int) = (sbox[(x ushr 24) and 0xff] shl 24) or (sbox[(x ushr 16) and 0xff] shl 16) or
            (sbox[(x ushr 8) and 0xff] shl 8) or sbox[x and 0xff]
    }

    private fun addRoundKey(s: IntArray, key: Key, r: Int) {
        for (i in 0 until 16) s[i] = s[i] xor (key.round[16 * r + i].toInt() and 0xff)
    }

    fun encryptBlock(key: Key, input: ByteArray, inOff: Int, out: ByteArray, outOff: Int) {
        val s = IntArray(16) { input[inOff + it].toInt() and 0xff }
        val t = IntArray(16)
        addRoundKey(s, key, 0)
        for (r in 1..14) {
            for (i in 0 until 16) s[i] = sbox[s[i]]
            for (c in 0 until 4) for (row in 0 until 4) t[row + 4 * c] = s[row + 4 * ((c + row) % 4)]
            if (r != 14) {
                for (c in 0 until 4) {
                    val a0 = t[4 * c]; val a1 = t[4 * c + 1]; val a2 = t[4 * c + 2]; val a3 = t[4 * c + 3]
                    s[4 * c] = xtime(a0) xor (xtime(a1) xor a1) xor a2 xor a3
                    s[4 * c + 1] = a0 xor xtime(a1) xor (xtime(a2) xor a2) xor a3
                    s[4 * c + 2] = a0 xor a1 xor xtime(a2) xor (xtime(a3) xor a3)
                    s[4 * c + 3] = (xtime(a0) xor a0) xor a1 xor a2 xor xtime(a3)
                }
            } else {
                t.copyInto(s)
            }
            addRoundKey(s, key, r)
        }
        for (i in 0 until 16) out[outOff + i] = s[i].toByte()
    }

    fun decryptBlock(key: Key, input: ByteArray, inOff: Int, out: ByteArray, outOff: Int) {
        val s = IntArray(16) { input[inOff + it].toInt() and 0xff }
        val t = IntArray(16)
        addRoundKey(s, key, 14)
        for (r in 13 downTo 0) {
            for (c in 0 until 4) for (row in 0 until 4) t[row + 4 * ((c + row) % 4)] = s[row + 4 * c]
            for (i in 0 until 16) s[i] = inv[t[i]]
            addRoundKey(s, key, r)
            if (r != 0) {
                for (c in 0 until 4) {
                    val a0 = s[4 * c]; val a1 = s[4 * c + 1]; val a2 = s[4 * c + 2]; val a3 = s[4 * c + 3]
                    s[4 * c] = mul(a0, 14) xor mul(a1, 11) xor mul(a2, 13) xor mul(a3, 9)
                    s[4 * c + 1] = mul(a0, 9) xor mul(a1, 14) xor mul(a2, 11) xor mul(a3, 13)
                    s[4 * c + 2] = mul(a0, 13) xor mul(a1, 9) xor mul(a2, 14) xor mul(a3, 11)
                    s[4 * c + 3] = mul(a0, 11) xor mul(a1, 13) xor mul(a2, 9) xor mul(a3, 14)
                }
            }
        }
        for (i in 0 until 16) out[outOff + i] = s[i].toByte()
    }

    /** CBC without padding handling: [data] is a whole number of blocks. Null when it is not. */
    fun cbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray? {
        if (data.isEmpty() || data.size % 16 != 0) return null
        val k = Key(key)
        val out = ByteArray(data.size)
        for (b in data.indices step 16) {
            decryptBlock(k, data, b, out, b)
            for (i in 0 until 16) out[b + i] = (out[b + i].toInt() xor (if (b == 0) iv[i] else data[b - 16 + i]).toInt()).toByte()
        }
        return out
    }
}

internal object Hmac {
    /** Pre-computed inner and outer states for one key: each message block after that costs one compression. */
    class Sha256Key(key: ByteArray) {
        val inner: IntArray
        val outer: IntArray

        init {
            val k = if (key.size > 64) Sha256.digest(key) else key
            val ipad = ByteArray(64) { ((if (it < k.size) k[it].toInt() else 0) xor 0x36).toByte() }
            val opad = ByteArray(64) { ((if (it < k.size) k[it].toInt() else 0) xor 0x5c).toByte() }
            val w = IntArray(64)
            inner = Sha256.initialState().also { Sha256.compress(it, w, ipad, 0) }
            outer = Sha256.initialState().also { Sha256.compress(it, w, opad, 0) }
        }
    }

    /** HMAC-SHA256 of [message]. */
    fun sha256(key: Sha256Key, message: ByteArray): ByteArray {
        val w = IntArray(64)
        val h = key.inner.copyOf()
        val total = 64 + message.size
        val padded = ByteArray(((message.size + 8) / 64 + 1) * 64)
        message.copyInto(padded)
        padded[message.size] = 0x80.toByte()
        val bits = total.toLong() * 8
        for (i in 0 until 8) padded[padded.size - 1 - i] = (bits ushr (8 * i)).toByte()
        for (b in padded.indices step 64) Sha256.compress(h, w, padded, b)
        return outerOf(key, h, w)
    }

    private fun outerOf(key: Sha256Key, inner: IntArray, w: IntArray): ByteArray {
        val block = ByteArray(64)
        wordsTo(inner, block)
        block[32] = 0x80.toByte()
        val bits = (64 + 32).toLong() * 8
        for (i in 0 until 8) block[63 - i] = (bits ushr (8 * i)).toByte()
        val h = key.outer.copyOf()
        Sha256.compress(h, w, block, 0)
        val out = ByteArray(32)
        wordsTo(h, out)
        return out
    }

    internal fun wordsTo(h: IntArray, out: ByteArray) {
        for (i in 0 until 8) {
            out[i * 4] = (h[i] ushr 24).toByte()
            out[i * 4 + 1] = (h[i] ushr 16).toByte()
            out[i * 4 + 2] = (h[i] ushr 8).toByte()
            out[i * 4 + 3] = h[i].toByte()
        }
    }

    /** PBKDF2-HMAC-SHA256: [length] bytes. Two compressions per iteration. */
    fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
        require(iterations >= 1 && length >= 1)
        val key = Sha256Key(password)
        val out = ByteArray(length)
        val w = IntArray(64)
        val block = ByteArray(64)
        var done = 0
        var index = 1
        while (done < length) {
            val first = sha256(key, salt + byteArrayOf((index ushr 24).toByte(), (index ushr 16).toByte(), (index ushr 8).toByte(), index.toByte()))
            val acc = first.copyOf()
            var u = first
            for (i in 1 until iterations) {
                // inner: state(ipad) + 32 byte message, padded to one block with a total length of 96 bytes
                block.fill(0)
                u.copyInto(block)
                block[32] = 0x80.toByte()
                block[62] = 0x03
                block[63] = 0x00 // 96 bytes = 768 bits = 0x0300
                val h = key.inner.copyOf()
                Sha256.compress(h, w, block, 0)
                u = outerOf(key, h, w)
                for (j in 0 until 32) acc[j] = (acc[j].toInt() xor u[j].toInt()).toByte()
            }
            val take = minOf(32, length - done)
            acc.copyInto(out, done, 0, take)
            done += take
            index++
        }
        return out
    }
}

internal object AesGcm {
    const val NONCE_SIZE = 12
    const val TAG_SIZE = 16

    /** ciphertext || tag. */
    fun seal(key: ByteArray, nonce: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray {
        require(nonce.size == NONCE_SIZE)
        val k = Aes256.Key(key)
        val h = ByteArray(16).also { Aes256.encryptBlock(k, ByteArray(16), 0, it, 0) }
        val cipher = ctr(k, nonce, plain)
        val tag = tag(k, h, nonce, aad, cipher)
        return cipher + tag
    }

    /** The plaintext, or null when the tag does not match (wrong key or changed data). */
    fun open(key: ByteArray, nonce: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? {
        if (nonce.size != NONCE_SIZE || sealed.size < TAG_SIZE) return null
        val k = Aes256.Key(key)
        val h = ByteArray(16).also { Aes256.encryptBlock(k, ByteArray(16), 0, it, 0) }
        val cipher = sealed.copyOfRange(0, sealed.size - TAG_SIZE)
        val expected = tag(k, h, nonce, aad, cipher)
        var diff = 0
        for (i in 0 until TAG_SIZE) diff = diff or (expected[i].toInt() xor sealed[cipher.size + i].toInt())
        if (diff != 0) return null
        return ctr(k, nonce, cipher)
    }

    private fun counterBlock(nonce: ByteArray, counter: Int): ByteArray {
        val b = ByteArray(16)
        nonce.copyInto(b)
        b[12] = (counter ushr 24).toByte(); b[13] = (counter ushr 16).toByte(); b[14] = (counter ushr 8).toByte(); b[15] = counter.toByte()
        return b
    }

    private fun ctr(k: Aes256.Key, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        val stream = ByteArray(16)
        var counter = 2
        var pos = 0
        while (pos < data.size) {
            Aes256.encryptBlock(k, counterBlock(nonce, counter++), 0, stream, 0)
            val n = minOf(16, data.size - pos)
            for (i in 0 until n) out[pos + i] = (data[pos + i].toInt() xor stream[i].toInt()).toByte()
            pos += n
        }
        return out
    }

    private fun tag(k: Aes256.Key, h: ByteArray, nonce: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray {
        var yHi = 0L
        var yLo = 0L
        val hHi = be64(h, 0)
        val hLo = be64(h, 8)
        fun absorb(data: ByteArray) {
            var p = 0
            while (p < data.size) {
                val block = ByteArray(16)
                data.copyInto(block, 0, p, minOf(p + 16, data.size))
                yHi = yHi xor be64(block, 0)
                yLo = yLo xor be64(block, 8)
                // Y = Y * H in GF(2^128), bit 0 is the most significant bit
                var zHi = 0L
                var zLo = 0L
                var vHi = hHi
                var vLo = hLo
                for (i in 0 until 128) {
                    val bit = if (i < 64) (yHi ushr (63 - i)) and 1L else (yLo ushr (127 - i)) and 1L
                    if (bit == 1L) { zHi = zHi xor vHi; zLo = zLo xor vLo }
                    val lsb = vLo and 1L
                    vLo = (vLo ushr 1) or (vHi shl 63)
                    vHi = vHi ushr 1
                    if (lsb == 1L) vHi = vHi xor (0xe1L shl 56)
                }
                yHi = zHi
                yLo = zLo
                p += 16
            }
        }
        absorb(aad)
        absorb(cipher)
        val lengths = ByteArray(16)
        val aadBits = aad.size.toLong() * 8
        val cBits = cipher.size.toLong() * 8
        for (i in 0 until 8) { lengths[7 - i] = (aadBits ushr (8 * i)).toByte(); lengths[15 - i] = (cBits ushr (8 * i)).toByte() }
        absorb(lengths)
        val s = ByteArray(16)
        for (i in 0 until 8) { s[i] = (yHi ushr (56 - 8 * i)).toByte(); s[8 + i] = (yLo ushr (56 - 8 * i)).toByte() }
        val mask = ByteArray(16)
        Aes256.encryptBlock(k, counterBlock(nonce, 1), 0, mask, 0)
        return ByteArray(16) { (s[it].toInt() xor mask[it].toInt()).toByte() }
    }

    private fun be64(b: ByteArray, o: Int): Long {
        var r = 0L
        for (i in 0 until 8) r = (r shl 8) or (b[o + i].toLong() and 0xff)
        return r
    }
}
