package com.nuvio.app.features.archive

import com.nuvio.app.features.archive.zip.ZIP_METHOD_DEFLATE
import com.nuvio.app.features.archive.zip.ZIP_METHOD_STORED

/** 300 lines of text, identical to the payload the real-deflate fixture below was compressed from. */
internal fun fixturePayload(): ByteArray =
    buildString { for (n in 0 until 300) append("nuvio archive fixture line $n\n") }.encodeToByteArray()

/** Raw deflate (zlib level 9, no wrapper) of [fixturePayload], made with Python's zlib. 742 bytes. */
internal val REAL_DEFLATE_OF_PAYLOAD: ByteArray = (
        "85da4b6a5b611404e1b957a125dceefb5e4e080e1104054c6cb2fcac20df199f59214b55fdfbf5f9f5fcfdf8f6f1fde7f3eb" +
        "fdf1e3f9f7cfe7c7fbe3d7f3f5fe58de5eff3f46c7eab8eab8e9b8eb78e878ea78e97813821191510829a414620a3985a042" +
        "5221aa9055c9aafe3c9155c9aa6455b22a5995ac4a5625ab95ac56b25afdc747562b59ad64b592d54a562b59ad64b591d546" +
        "561b596dfea622ab8dac36b2dac86a23ab8dac76b2dac96a27ab9dac767fad93d54e563b59ed64b593d5415607591d647590" +
        "d54156877f03c9ea20ab83ac0eb23ac9ea24ab93ac4eb23ac9ea24abd3c2405627599d647591d5455617595d647591d54556" +
        "17595db62bb2bac8ea26ab9bac6eb2bac9ea26ab9bac6eb2bac9eab68a0e2e6a195d6ca38b7574b18f2e16d2c546ba584917" +
        "3be962295d4c6d5278531b247eb0f841e3078f1f447e30f941e5edf2b1cca743f9989a7d3e16fad8e863a58f9d3e96fad8ea" +
        "63ad8fbd3eeb108ca666b58fdd3e96fbd8ee63bd8ffd3e16fcd8f063c5cf3674b6a9d9f263cd8f3d3f16fdd8f463d58f5d3f" +
        "96fdd8f6b30ff384a959f863e38f953f76fe58fa63eb8fb53ff6fe58fc730cab8ea9d9fd63f98fed3fd6ffd8ffe300880b20" +
        "4e80b801720e6398a93903e20e8843202e813805e216886320ae813807720d1ba2a9b908e224889b208e82b80ae22c88bb20" +
        "0e83b80c720fd3ebb0bd7a7c751bd46d50b741dd06751bd46d50b741dd06751b34c3646d6a6e83ba0dea36a8dba06e83ba0d" +
        "ea36e8b0f30f43ffb4f49bdab0f50f63ffb0f60f73ffb0f70f83bfdba06e83ba0dba0e0f24a6e636a8dba06e83ba0dea36a8" +
        "dba06e83ba0dea36e836bc2b999adba06e83ba0dea36a8dba06e83ba0dea36a8dba0fbf01c676a6e83ba0dea36a8dba06e83" +
        "ba0dea36a8dba06e831ec32ba6a9b90dea36a8dba06e83ba0dea36a8dba06e83ba0d7a0e8fbfa6e636a8dba06e83ba0dea36" +
        "a8dba06e83ba0dea36e835bc999b9adba06e83ba0dea36a8dba06e83ba0dea36a8dba0f7f0af06f7db3f").hexToBytes()

internal fun String.hexToBytes(): ByteArray =
    ByteArray(length / 2) { ((this[it * 2].digitToInt(16) shl 4) or this[it * 2 + 1].digitToInt(16)).toByte() }

/** A deflate stream made only of stored blocks of [blockLength] (what a "level 0" zip writer produces). */
internal fun storedBlockDeflate(data: ByteArray, blockLength: Int): ByteArray {
    val out = ByteSink()
    var pos = 0
    if (data.isEmpty()) {
        out.bytes(byteArrayOf(1, 0, 0, 0xFF.toByte(), 0xFF.toByte()))
    }
    while (pos < data.size) {
        val n = minOf(blockLength, data.size - pos)
        val final = pos + n >= data.size
        out.u8(if (final) 1 else 0)
        out.u16(n)
        out.u16(n.inv() and 0xFFFF)
        out.bytes(data.copyOfRange(pos, pos + n))
        pos += n
    }
    return out.toByteArray()
}

internal class ByteSink {
    private var data = ByteArray(256)
    var size = 0
        private set

    private fun ensure(extra: Int) {
        if (size + extra > data.size) data = data.copyOf(maxOf(data.size * 2, size + extra))
    }

    fun u8(v: Int) { ensure(1); data[size++] = v.toByte() }
    fun u16(v: Int) { u8(v and 0xFF); u8((v shr 8) and 0xFF) }
    fun u32(v: Long) { u16((v and 0xFFFF).toInt()); u16(((v shr 16) and 0xFFFF).toInt()) }
    fun u64(v: Long) { u32(v and 0xFFFFFFFFL); u32((v shr 32) and 0xFFFFFFFFL) }
    fun bytes(b: ByteArray) { ensure(b.size); b.copyInto(data, size); size += b.size }
    fun toByteArray(): ByteArray = data.copyOf(size)
}

internal class FixtureEntry(
    val name: String,
    val method: Int,
    val payload: ByteArray,
    /** The entry data as stored in the archive (payload itself for method 0). */
    val data: ByteArray,
    val encrypted: Boolean = false,
) {
    val crc: Long = Crc32.of(payload)
}

internal fun storedEntry(name: String, payload: ByteArray) =
    FixtureEntry(name, ZIP_METHOD_STORED, payload, payload)

internal fun blockEntry(name: String, payload: ByteArray, blockLength: Int) =
    FixtureEntry(name, ZIP_METHOD_DEFLATE, payload, storedBlockDeflate(payload, blockLength))

internal fun deflatedEntry(name: String) =
    FixtureEntry(name, ZIP_METHOD_DEFLATE, fixturePayload(), REAL_DEFLATE_OF_PAYLOAD)

/** Writes a zip the way PKWARE APPNOTE describes it; zip64 and data-descriptor variants included. */
internal fun buildZip(
    entries: List<FixtureEntry>,
    zip64: Boolean = false,
    dataDescriptor: Boolean = false,
    comment: String = "",
): ByteArray {
    val out = ByteSink()
    val offsets = ArrayList<Long>()
    for (e in entries) {
        offsets += out.size.toLong()
        val flags = (if (dataDescriptor) 8 else 0) or 0x800 or (if (e.encrypted) 1 else 0)
        val name = e.name.encodeToByteArray()
        out.u32(0x04034b50L)
        out.u16(if (zip64) 45 else 20)
        out.u16(flags)
        out.u16(e.method)
        out.u16(0)
        out.u16(0x21) // 1980-01-01
        if (dataDescriptor) {
            out.u32(0); out.u32(if (zip64) 0xFFFFFFFFL else 0); out.u32(if (zip64) 0xFFFFFFFFL else 0)
        } else {
            out.u32(e.crc); out.u32(e.data.size.toLong()); out.u32(e.payload.size.toLong())
        }
        out.u16(name.size)
        out.u16(if (zip64) 20 else 0)
        out.bytes(name)
        if (zip64) {
            out.u16(1); out.u16(16)
            if (dataDescriptor) { out.u64(0); out.u64(0) } else { out.u64(e.payload.size.toLong()); out.u64(e.data.size.toLong()) }
        }
        out.bytes(e.data)
        if (dataDescriptor) {
            out.u32(0x08074b50L)
            out.u32(e.crc)
            if (zip64) { out.u64(e.data.size.toLong()); out.u64(e.payload.size.toLong()) }
            else { out.u32(e.data.size.toLong()); out.u32(e.payload.size.toLong()) }
        }
    }
    val directoryOffset = out.size.toLong()
    for ((index, e) in entries.withIndex()) {
        val flags = (if (dataDescriptor) 8 else 0) or 0x800 or (if (e.encrypted) 1 else 0)
        val name = e.name.encodeToByteArray()
        out.u32(0x02014b50L)
        out.u16(45); out.u16(if (zip64) 45 else 20)
        out.u16(flags); out.u16(e.method); out.u16(0); out.u16(0x21)
        out.u32(e.crc)
        out.u32(if (zip64) 0xFFFFFFFFL else e.data.size.toLong())
        out.u32(if (zip64) 0xFFFFFFFFL else e.payload.size.toLong())
        out.u16(name.size)
        out.u16(if (zip64) 28 else 0)
        out.u16(0); out.u16(0); out.u16(0); out.u32(0)
        out.u32(if (zip64) 0xFFFFFFFFL else offsets[index])
        out.bytes(name)
        if (zip64) {
            out.u16(1); out.u16(24)
            out.u64(e.payload.size.toLong()); out.u64(e.data.size.toLong()); out.u64(offsets[index])
        }
    }
    val directorySize = out.size.toLong() - directoryOffset
    if (zip64) {
        val recordOffset = out.size.toLong()
        out.u32(0x06064b50L); out.u64(44); out.u16(45); out.u16(45); out.u32(0); out.u32(0)
        out.u64(entries.size.toLong()); out.u64(entries.size.toLong()); out.u64(directorySize); out.u64(directoryOffset)
        out.u32(0x07064b50L); out.u32(0); out.u64(recordOffset); out.u32(1)
    }
    val commentBytes = comment.encodeToByteArray()
    out.u32(0x06054b50L)
    out.u16(0); out.u16(0)
    out.u16(if (zip64) 0xFFFF else entries.size); out.u16(if (zip64) 0xFFFF else entries.size)
    out.u32(if (zip64) 0xFFFFFFFFL else directorySize)
    out.u32(if (zip64) 0xFFFFFFFFL else directoryOffset)
    out.u16(commentBytes.size)
    out.bytes(commentBytes)
    return out.toByteArray()
}

/** Distinct, non-repeating bytes so a mapping error shows up as a mismatch. */
internal fun patternBytes(size: Int, seed: Int = 7): ByteArray {
    var x = seed
    return ByteArray(size) {
        x = x * 1103515245 + 12345
        (x ushr 16).toByte()
    }
}
