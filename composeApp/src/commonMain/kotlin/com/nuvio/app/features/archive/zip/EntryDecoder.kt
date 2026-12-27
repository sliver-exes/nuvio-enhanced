package com.nuvio.app.features.archive.zip

import com.nuvio.app.features.archive.ArchiveFormatException
import com.nuvio.app.features.archive.Crc32
import com.nuvio.app.features.archive.InflateStep
import com.nuvio.app.features.archive.RawInflater

/**
 * Turns the bytes of one zip entry's data into the uncompressed bytes, as they arrive.
 * - [method] 0 passes bytes through; method 8 inflates (stored blocks included, which zlib copies as they are).
 * - The first [skipOutput] output bytes are checksummed but not written: how a compressed entry resumes
 *   (decode again from the start, keep what is already on disk).
 * - The CRC covers every output byte, written or skipped, so a skip-resume needs no read-back.
 */
internal class EntryDecoder(
    private val method: Int,
    private val expectedSize: Long,
    private val skipOutput: Long = 0L,
    initialCrc: Crc32 = Crc32(),
    private val sink: (ByteArray, Int, Int) -> Unit,
) {
    private val crc = initialCrc
    private val inflater: RawInflater? = if (method == ZIP_METHOD_DEFLATE) RawInflater() else null
    private val outBuffer = ByteArray(64 * 1024)
    private val step = InflateStep()
    private var finishedStream = false

    /** Output bytes produced so far in this run, counting skipped ones; with [baseOutput] the position in the entry. */
    var produced: Long = 0L
        private set

    /** Bytes of the entry already accounted for before this decoder started (the checksummed prefix). */
    var baseOutput: Long = 0L

    val crcValue: Long get() = crc.value

    val position: Long get() = baseOutput + produced

    val isComplete: Boolean get() = position >= expectedSize && (inflater == null || finishedStream || expectedSize == 0L)

    fun accept(input: ByteArray, offset: Int, count: Int) {
        val decoder = inflater
        if (decoder == null) {
            emit(input, offset, count)
            return
        }
        var used = 0
        while (!finishedStream) {
            decoder.inflate(input, offset + used, count - used, outBuffer, 0, outBuffer.size, step)
            used += step.consumed
            if (step.produced > 0) emit(outBuffer, 0, step.produced)
            if (step.finished) {
                finishedStream = true
                break
            }
            if (step.produced == 0 && step.consumed == 0) break
            if (used >= count && step.produced < outBuffer.size) break
        }
    }

    private fun emit(buffer: ByteArray, offset: Int, count: Int) {
        if (count <= 0) return
        val room = expectedSize - position
        if (count > room) throw ArchiveFormatException("Entry data is longer than its recorded size")
        crc.update(buffer, offset, count)
        val alreadySkipped = produced
        produced += count
        val skipRemaining = skipOutput - alreadySkipped
        if (skipRemaining >= count) return
        val cut = if (skipRemaining > 0L) skipRemaining.toInt() else 0
        sink(buffer, offset + cut, count - cut)
    }

    /** Throws when the entry did not end where its header says. Returns the CRC of the whole entry. */
    fun finish(): Long {
        if (position != expectedSize) {
            throw ArchiveFormatException("Entry ended early: got $position of $expectedSize bytes")
        }
        return crc.value
    }

    fun close() {
        inflater?.close()
    }
}

/**
 * Where to restart an entry that already has [existingLength] bytes on disk.
 * [archiveStart] is the first archive byte to fetch; [truncateTo] is what the output is cut back to first;
 * [skipOutput] is how many decoded bytes are discarded; [needsCrcReadback] says the CRC of the first
 * [rawStart] bytes must be recomputed from the output file (arithmetic resume).
 */
internal data class EntryResumePlan(
    val archiveStart: Long,
    val rawStart: Long,
    val truncateTo: Long,
    val skipOutput: Long,
    val needsCrcReadback: Boolean,
)

internal fun planEntryResume(mapping: ZipEntryMapping, existingLength: Long): EntryResumePlan {
    val have = existingLength.coerceIn(0L, mapping.size)
    return when (mapping) {
        is ZipEntryMapping.Compressed -> EntryResumePlan(
            archiveStart = mapping.dataOffset,
            rawStart = 0L,
            truncateTo = have,
            skipOutput = have,
            needsCrcReadback = false,
        )
        else -> {
            val raw = mapping.resumePointFor(have)
            EntryResumePlan(
                archiveStart = when {
                    raw >= mapping.size -> mapping.archiveEnd()
                    // Stored blocks restart at the block header so the fresh raw inflater sees a whole block (RFC 1951 3.2.4).
                    mapping is ZipEntryMapping.StoredBlocks -> mapping.archiveRangeForRaw(raw, raw + 1).first
                    else -> mapping.archiveOffsetOf(raw)
                },
                rawStart = raw,
                truncateTo = raw,
                skipOutput = 0L,
                needsCrcReadback = raw > 0L,
            )
        }
    }
}
