package com.nuvio.app.features.archive

import java.util.zip.DataFormatException
import java.util.zip.Inflater

internal actual class RawInflater actual constructor() {
    private val inflater = Inflater(true)

    actual fun inflate(
        input: ByteArray,
        inputOffset: Int,
        inputCount: Int,
        output: ByteArray,
        outputOffset: Int,
        outputCount: Int,
        step: InflateStep,
    ) {
        if (inputCount > 0) inflater.setInput(input, inputOffset, inputCount) else inflater.setInput(EMPTY)
        val produced = try {
            inflater.inflate(output, outputOffset, outputCount)
        } catch (error: DataFormatException) {
            throw ArchiveFormatException("Corrupt deflate data: ${error.message}")
        }
        step.produced = produced
        step.consumed = inputCount - inflater.remaining
        step.finished = inflater.finished()
    }

    actual fun close() {
        inflater.end()
    }

    private companion object {
        val EMPTY = ByteArray(0)
    }
}
