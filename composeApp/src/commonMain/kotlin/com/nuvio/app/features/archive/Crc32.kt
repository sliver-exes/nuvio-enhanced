package com.nuvio.app.features.archive

/** CRC-32 (IEEE 802.3, the zip checksum). */
internal class Crc32(initial: Long = 0L) {
    private var state: Int = initial.toInt().inv()

    val value: Long get() = state.inv().toLong() and 0xFFFFFFFFL

    fun update(buffer: ByteArray, offset: Int = 0, count: Int = buffer.size - offset) {
        var c = state
        val t = TABLE
        for (i in offset until offset + count) {
            c = t[(c xor buffer[i].toInt()) and 0xFF] xor (c ushr 8)
        }
        state = c
    }

    companion object {
        private val TABLE: IntArray = IntArray(256) { n ->
            var c = n
            repeat(8) { c = if (c and 1 != 0) (0xEDB88320u.toInt()) xor (c ushr 1) else c ushr 1 }
            c
        }

        fun of(bytes: ByteArray): Long = Crc32().also { it.update(bytes) }.value

        /**
         * CRC of A+B from crc(A), crc(B) and the length of B (zlib's crc32_combine, GF(2) matrix method),
         * so parallel segments can be checksummed separately.
         */
        fun combine(crcA: Long, crcB: Long, lengthB: Long): Long {
            if (lengthB <= 0L) return crcA
            val even = LongArray(32)
            val odd = LongArray(32)
            odd[0] = 0xEDB88320L
            var row = 1L
            for (n in 1 until 32) {
                odd[n] = row
                row = row shl 1
            }
            squareMatrix(even, odd)
            squareMatrix(odd, even)
            var a = crcA
            var len = lengthB
            var e = even
            var o = odd
            do {
                squareMatrix(e, o)
                if (len and 1L != 0L) a = times(e, a)
                len = len shr 1
                if (len == 0L) break
                squareMatrix(o, e)
                if (len and 1L != 0L) a = times(o, a)
                len = len shr 1
            } while (len != 0L)
            return (a xor crcB) and 0xFFFFFFFFL
        }

        private fun times(matrix: LongArray, vector: Long): Long {
            var sum = 0L
            var v = vector
            var i = 0
            while (v != 0L) {
                if (v and 1L != 0L) sum = sum xor matrix[i]
                v = v shr 1
                i++
            }
            return sum
        }

        private fun squareMatrix(square: LongArray, matrix: LongArray) {
            for (n in 0 until 32) square[n] = times(matrix, matrix[n])
        }
    }
}
