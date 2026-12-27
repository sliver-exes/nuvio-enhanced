package com.nuvio.app.features.archive.formats

internal enum class ChecksumKind { Crc32, Md5 }

/** One line of a `.sfv` or `.md5` file: [hex] is lower case (8 digits for CRC-32, 32 for MD5). */
internal data class ChecksumEntry(val fileName: String, val kind: ChecksumKind, val hex: String)

internal sealed interface ChecksumVerdict {
    data object Match : ChecksumVerdict
    data class Mismatch(val expected: String, val actual: String) : ChecksumVerdict

    /** The checksum file does not list this file, so nothing was checked. */
    data object NotListed : ChecksumVerdict
}

/** Reads `.sfv` (CRC-32) and `.md5` files and judges file checksums against them. Pure text logic. */
internal class ChecksumBook(entries: List<ChecksumEntry>) {
    private val byName: Map<String, ChecksumEntry> = entries.associateBy { normalize(it.fileName) }

    val size: Int get() = byName.size

    fun expectedFor(fileName: String): ChecksumEntry? = byName[normalize(fileName)]

    /** Compares the value of [fileName] under the kind its entry uses; pass whichever you computed. */
    fun verify(fileName: String, crc32: Long? = null, md5Hex: String? = null): ChecksumVerdict {
        val entry = expectedFor(fileName) ?: return ChecksumVerdict.NotListed
        val actual = when (entry.kind) {
            ChecksumKind.Crc32 -> crc32?.let { (it and 0xFFFFFFFFL).toString(16).padStart(8, '0') }
            ChecksumKind.Md5 -> md5Hex?.lowercase()
        } ?: return ChecksumVerdict.NotListed
        return if (actual == entry.hex) ChecksumVerdict.Match else ChecksumVerdict.Mismatch(entry.hex, actual)
    }

    companion object {
        val Empty = ChecksumBook(emptyList())

        fun isChecksumFile(fileName: String): Boolean {
            val ext = fileName.substringAfterLast('.', "").lowercase()
            return ext == "sfv" || ext == "md5"
        }

        /** Parses by the file's extension; unknown extensions give an empty list. */
        fun parse(fileName: String, text: String): List<ChecksumEntry> = when (fileName.substringAfterLast('.', "").lowercase()) {
            "sfv" -> parseSfv(text)
            "md5" -> parseMd5(text)
            else -> emptyList()
        }

        /** `name CRC` per line, `;` starts a comment line. The name may contain spaces: the CRC is the last token. */
        fun parseSfv(text: String): List<ChecksumEntry> = text.lineSequence().mapNotNull { raw ->
            val line = raw.trim().trimStart('﻿')
            if (line.isEmpty() || line.startsWith(";")) return@mapNotNull null
            val cut = line.lastIndexOfAny(charArrayOf(' ', '\t'))
            if (cut <= 0) return@mapNotNull null
            val crc = line.substring(cut + 1)
            if (crc.length != 8 || !crc.all(::isHex)) return@mapNotNull null
            ChecksumEntry(line.substring(0, cut).trim().trim('"'), ChecksumKind.Crc32, crc.lowercase())
        }.toList()

        /** `hash *name`, `hash  name` (GNU) and `MD5 (name) = hash` (BSD). */
        fun parseMd5(text: String): List<ChecksumEntry> = text.lineSequence().mapNotNull { raw ->
            val line = raw.trim().trimStart('﻿')
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) return@mapNotNull null
            if (line.startsWith("MD5 (", ignoreCase = true)) {
                val close = line.lastIndexOf(") = ")
                if (close < 0) return@mapNotNull null
                val hash = line.substring(close + 4).trim()
                if (hash.length != 32 || !hash.all(::isHex)) return@mapNotNull null
                return@mapNotNull ChecksumEntry(line.substring(5, close), ChecksumKind.Md5, hash.lowercase())
            }
            val hash = line.take(32)
            if (hash.length != 32 || !hash.all(::isHex) || line.length < 34) return@mapNotNull null
            val name = line.substring(32).trimStart(' ', '\t').removePrefix("*")
            if (name.isEmpty()) null else ChecksumEntry(name, ChecksumKind.Md5, hash.lowercase())
        }.toList()

        private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

        private fun normalize(name: String) = name.replace('\\', '/').substringAfterLast('/').lowercase()
    }
}

/** Incremental MD5 (RFC 1321) for `.md5` checks, so no platform digest is needed. */
internal class Md5 {
    private var a = 0x67452301
    private var b = 0xefcdab89.toInt()
    private var c = 0x98badcfe.toInt()
    private var d = 0x10325476
    private val block = ByteArray(64)
    private var filled = 0
    private var total = 0L

    fun update(data: ByteArray, offset: Int = 0, count: Int = data.size - offset) {
        var i = offset
        val end = offset + count
        total += count
        while (i < end) {
            val n = minOf(64 - filled, end - i)
            data.copyInto(block, filled, i, i + n)
            filled += n
            i += n
            if (filled == 64) {
                process()
                filled = 0
            }
        }
    }

    fun hexDigest(): String {
        val bits = total * 8
        val pad = if (filled < 56) 56 - filled else 120 - filled
        val tail = ByteArray(pad + 8)
        tail[0] = 0x80.toByte()
        for (k in 0 until 8) tail[pad + k] = (bits ushr (8 * k)).toByte()
        update(tail)
        val out = StringBuilder(32)
        for (word in intArrayOf(a, b, c, d)) {
            for (k in 0 until 4) out.append(((word ushr (8 * k)) and 0xff).toString(16).padStart(2, '0'))
        }
        return out.toString()
    }

    private fun process() {
        val x = IntArray(16) { i ->
            (block[i * 4].toInt() and 0xff) or ((block[i * 4 + 1].toInt() and 0xff) shl 8) or
                ((block[i * 4 + 2].toInt() and 0xff) shl 16) or ((block[i * 4 + 3].toInt() and 0xff) shl 24)
        }
        var aa = a
        var bb = b
        var cc = c
        var dd = d
        for (i in 0 until 64) {
            val f: Int
            val g: Int
            when (i shr 4) {
                0 -> { f = (bb and cc) or (bb.inv() and dd); g = i }
                1 -> { f = (dd and bb) or (dd.inv() and cc); g = (5 * i + 1) and 15 }
                2 -> { f = bb xor cc xor dd; g = (3 * i + 5) and 15 }
                else -> { f = cc xor (bb or dd.inv()); g = (7 * i) and 15 }
            }
            val sum = aa + f + K[i] + x[g]
            aa = dd
            dd = cc
            cc = bb
            bb += (sum shl S[i]) or (sum ushr (32 - S[i]))
        }
        a += aa
        b += bb
        c += cc
        d += dd
    }

    private companion object {
        val S = intArrayOf(
            7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
            5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
            4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
            6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
        )

        // K[i] = floor(2^32 * abs(sin(i + 1))), RFC 1321 section 3.4.
        val K = IntArray(64) { i -> (kotlin.math.abs(kotlin.math.sin((i + 1).toDouble())) * 4294967296.0).toLong().toInt() }
    }
}
