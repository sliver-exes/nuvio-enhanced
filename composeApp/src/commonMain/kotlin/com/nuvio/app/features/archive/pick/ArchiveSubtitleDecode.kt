package com.nuvio.app.features.archive.pick

import com.nuvio.app.features.autosync.SubtitleCharsetDetector

/**
 * Subtitle bytes from an archive as text: a BOM, UTF-16 without one, valid UTF-8, then the charset detector (which
 * falls back to windows-1252). Null for content that is binary (a bitmap track such as PGS or VobSub), which a text
 * track must never be built from.
 */
internal fun decodeSubtitleBytes(bytes: ByteArray, size: Int = bytes.size, languageHint: String? = null): String? {
    if (size <= 0) return ""
    val head = minOf(size, 512)
    fun at(i: Int) = bytes[i].toInt() and 0xFF
    val hasBom = size >= 2 && ((at(0) == 0xFF && at(1) == 0xFE) || (at(0) == 0xFE && at(1) == 0xFF))
    if (!hasBom) {
        // UTF-16 text without a BOM is mostly ASCII with a zero in every other byte.
        var evenZero = 0
        var oddZero = 0
        for (i in 0 until head) if (at(i) == 0) { if (i % 2 == 0) evenZero++ else oddZero++ }
        val pairs = head / 2
        if (pairs >= 8 && oddZero * 10 >= pairs * 6 && evenZero == 0) {
            return SubtitleCharsetDetector.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + bytes.copyOf(size), languageHint = languageHint)
        }
        if (pairs >= 8 && evenZero * 10 >= pairs * 6 && oddZero == 0) {
            return SubtitleCharsetDetector.decode(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + bytes.copyOf(size), languageHint = languageHint)
        }
        if ((0 until head).any { at(it) == 0 }) return null
    }
    return SubtitleCharsetDetector.decode(bytes, 0, size, languageHint)
}
