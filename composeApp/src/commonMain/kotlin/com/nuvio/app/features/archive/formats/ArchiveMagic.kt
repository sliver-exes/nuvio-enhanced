package com.nuvio.app.features.archive.formats

import com.nuvio.app.features.archive.ArchiveFormat

/** Magic bytes of the formats this module reads. Names never decide: a `.mkv.zip` and a `.rar` renamed `.mp4` are told by bytes. */
internal object ArchiveMagic {
    private val rar4 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)
    private val rar5 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)
    private val sevenZip = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
    private val xz = byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00)
    private val zstd = byteArrayOf(0x28, 0xB5.toByte(), 0x2F, 0xFD.toByte())
    private val ustar = "ustar".encodeToByteArray()

    /** The format of [header] (the first bytes of the file; 512 are enough, 8 KB is what the registry passes). */
    fun detect(header: ByteArray): ArchiveFormat? = when {
        header.startsWith(rar5) -> ArchiveFormat.Rar5
        header.startsWith(rar4) -> ArchiveFormat.Rar4
        header.startsWith(sevenZip) -> ArchiveFormat.SevenZip
        header.startsWith(xz) -> ArchiveFormat.Xz
        header.startsWith(zstd) -> ArchiveFormat.Zstd
        header.size >= 3 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte() && header[2] == 0x08.toByte() -> ArchiveFormat.Gzip
        header.size >= 4 && header[0] == 0x42.toByte() && header[1] == 0x5A.toByte() && header[2] == 0x68.toByte() &&
            header[3] in 0x31..0x39 -> ArchiveFormat.Bzip2
        header.size >= 262 && header.startsWith(ustar, 257) -> ArchiveFormat.Tar
        else -> null
    }

    private fun ByteArray.startsWith(prefix: ByteArray, at: Int = 0): Boolean {
        if (size < at + prefix.size) return false
        for (i in prefix.indices) if (this[at + i] != prefix[i]) return false
        return true
    }
}
