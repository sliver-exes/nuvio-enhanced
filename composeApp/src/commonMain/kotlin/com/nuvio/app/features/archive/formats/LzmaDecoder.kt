package com.nuvio.app.features.archive.formats

/**
 * LZMA1 decoder for small inputs: the compressed header of a 7z archive. Follows the structure of the LZMA SDK
 * reference decoder (LzmaSpec.cpp) and was checked against liblzma output. Not meant for media data.
 */
internal class LzmaDecoder(props: ByteArray, private val dictionarySize: Long = props.u32(1)) {
    private val lc: Int
    private val lp: Int
    private val pb: Int

    init {
        if (props.size < 5) fail(NotStreamableReason.Corrupt, "LZMA properties are ${props.size} bytes")
        var d = props.u8(0)
        if (d >= 9 * 5 * 5) fail(NotStreamableReason.Corrupt, "Bad LZMA properties byte")
        lc = d % 9
        d /= 9
        lp = d % 5
        pb = d / 5
    }

    private lateinit var input: ByteArray
    private var inPos = 0
    private var range = 0L
    private var code = 0L

    private fun normalize() {
        if (range < TOP) {
            range = (range shl 8) and MASK
            val next = if (inPos < input.size) input.u8(inPos) else 0
            inPos++
            code = ((code shl 8) or next.toLong()) and MASK
        }
    }

    private fun bit(probs: IntArray, index: Int): Int {
        val p = probs[index]
        val bound = (range ushr 11) * p
        val result: Int
        if (code < bound) {
            range = bound
            probs[index] = p + ((2048 - p) ushr 5)
            result = 0
        } else {
            range -= bound
            code -= bound
            probs[index] = p - (p ushr 5)
            result = 1
        }
        normalize()
        return result
    }

    private fun direct(count: Int): Long {
        var result = 0L
        repeat(count) {
            range = range ushr 1
            val b = if (code >= range) { code -= range; 1 } else 0
            result = (result shl 1) or b.toLong()
            normalize()
        }
        return result
    }

    private fun tree(probs: IntArray, base: Int, bits: Int): Int {
        var m = 1
        repeat(bits) { m = (m shl 1) or bit(probs, base + m) }
        return m - (1 shl bits)
    }

    private fun reverseTree(probs: IntArray, base: Int, bits: Int): Int {
        var m = 1
        var result = 0
        for (i in 0 until bits) {
            val b = bit(probs, base + m)
            m = (m shl 1) or b
            result = result or (b shl i)
        }
        return result
    }

    private class LenProbs {
        val choice = IntArray(1) { 1024 }
        val choice2 = IntArray(1) { 1024 }
        val low = IntArray(16 shl 3) { 1024 }
        val mid = IntArray(16 shl 3) { 1024 }
        val high = IntArray(256) { 1024 }
    }

    private fun length(probs: LenProbs, posState: Int): Int {
        if (bit(probs.choice, 0) == 0) return tree(probs.low, posState shl 3, 3)
        if (bit(probs.choice2, 0) == 0) return 8 + tree(probs.mid, posState shl 3, 3)
        return 16 + tree(probs.high, 0, 8)
    }

    /** Decodes [data] (raw LZMA1 stream, no header) into exactly [unpackSize] bytes. */
    fun decode(data: ByteArray, unpackSize: Int): ByteArray {
        if (unpackSize < 0 || unpackSize > MAX_OUTPUT) fail(NotStreamableReason.Unsupported, "LZMA output of $unpackSize bytes is too large to read as a header")
        input = data
        if (data.size < 5 || data[0] != 0.toByte()) fail(NotStreamableReason.Corrupt, "Bad LZMA stream start")
        range = MASK
        code = (data.u8(1).toLong() shl 24) or (data.u8(2).toLong() shl 16) or (data.u8(3).toLong() shl 8) or data.u8(4).toLong()
        inPos = 5

        val literal = IntArray(0x300 shl (lc + lp)) { 1024 }
        val posSlot = IntArray(4 shl 6) { 1024 }
        val posDecoders = IntArray(115) { 1024 }
        val align = IntArray(16) { 1024 }
        val isMatch = IntArray(12 shl 4) { 1024 }
        val isRep = IntArray(12) { 1024 }
        val isRepG0 = IntArray(12) { 1024 }
        val isRepG1 = IntArray(12) { 1024 }
        val isRepG2 = IntArray(12) { 1024 }
        val isRep0Long = IntArray(12 shl 4) { 1024 }
        val lenProbs = LenProbs()
        val repLenProbs = LenProbs()

        val out = ByteArray(unpackSize)
        var pos = 0
        var state = 0
        var rep0 = 0L
        var rep1 = 0L
        var rep2 = 0L
        var rep3 = 0L
        while (pos < unpackSize) {
            val posState = pos and ((1 shl pb) - 1)
            if (bit(isMatch, (state shl 4) + posState) == 0) {
                val prev = if (pos > 0) out.u8(pos - 1) else 0
                val base = 0x300 * (((pos and ((1 shl lp) - 1)) shl lc) + (prev shr (8 - lc)))
                var symbol = 1
                if (state >= 7) {
                    var matchByte = out.u8(pos - rep0.toInt() - 1)
                    while (symbol < 0x100) {
                        val matchBit = (matchByte shr 7) and 1
                        matchByte = (matchByte shl 1) and 0xff
                        val b = bit(literal, base + ((1 + matchBit) shl 8) + symbol)
                        symbol = (symbol shl 1) or b
                        if (matchBit != b) break
                    }
                }
                while (symbol < 0x100) symbol = (symbol shl 1) or bit(literal, base + symbol)
                out[pos++] = symbol.toByte()
                state = if (state < 4) 0 else if (state < 10) state - 3 else state - 6
                continue
            }
            var len: Int
            if (bit(isRep, state) != 0) {
                if (pos == 0) fail(NotStreamableReason.Corrupt, "LZMA repeat at the start")
                if (bit(isRepG0, state) == 0) {
                    if (bit(isRep0Long, (state shl 4) + posState) == 0) {
                        state = if (state < 7) 9 else 11
                        out[pos] = out[pos - rep0.toInt() - 1]
                        pos++
                        continue
                    }
                } else {
                    val dist: Long
                    if (bit(isRepG1, state) == 0) {
                        dist = rep1
                    } else {
                        if (bit(isRepG2, state) == 0) {
                            dist = rep2
                        } else {
                            dist = rep3
                            rep3 = rep2
                        }
                        rep2 = rep1
                    }
                    rep1 = rep0
                    rep0 = dist
                }
                len = length(repLenProbs, posState)
                state = if (state < 7) 8 else 11
            } else {
                rep3 = rep2
                rep2 = rep1
                rep1 = rep0
                len = length(lenProbs, posState)
                state = if (state < 7) 7 else 10
                val lenState = minOf(len, 3)
                val slot = tree(posSlot, lenState shl 6, 6)
                if (slot < 4) {
                    rep0 = slot.toLong()
                } else {
                    val directBits = (slot shr 1) - 1
                    var dist = (2L or (slot and 1).toLong()) shl directBits
                    if (slot < 14) {
                        dist += reverseTree(posDecoders, (dist - slot).toInt(), directBits).toLong()
                    } else {
                        dist += direct(directBits - 4) shl 4
                        dist += reverseTree(align, 0, 4).toLong()
                    }
                    rep0 = dist
                }
                if (rep0 == 0xFFFFFFFFL) break // end marker
                if (rep0 >= dictionarySize || rep0 >= pos) fail(NotStreamableReason.Corrupt, "LZMA distance $rep0 at $pos")
            }
            len += 2
            val from = pos - rep0.toInt() - 1
            if (from < 0) fail(NotStreamableReason.Corrupt, "LZMA match before the start")
            var i = 0
            while (i < len && pos < unpackSize) {
                out[pos] = out[from + i]
                pos++
                i++
            }
        }
        if (pos != unpackSize) fail(NotStreamableReason.Corrupt, "LZMA stream ended at $pos of $unpackSize bytes")
        return out
    }

    private companion object {
        const val MASK = 0xFFFFFFFFL
        const val TOP = 1L shl 24
        const val MAX_OUTPUT = 64 * 1024 * 1024
    }
}
