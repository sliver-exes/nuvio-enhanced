package com.nuvio.app.features.archive

/** Result slots of one [RawInflater.inflate] call, reused to avoid allocating per chunk. */
internal class InflateStep {
    var consumed: Int = 0
    var produced: Int = 0
    var finished: Boolean = false
}

/**
 * Raw deflate (RFC 1951, no zlib or gzip wrapper) decoder over the platform's zlib: java.util.zip.Inflater
 * on Android, platform.zlib on iOS. Throws [ArchiveFormatException] on corrupt data.
 */
internal expect class RawInflater() {
    /**
     * Decodes from [input] at [inputOffset] ([inputCount] bytes) into [output]. Reports in [step] how many
     * input bytes were used and how many output bytes were written. The caller offers the unused input again.
     */
    fun inflate(
        input: ByteArray,
        inputOffset: Int,
        inputCount: Int,
        output: ByteArray,
        outputOffset: Int,
        outputCount: Int,
        step: InflateStep,
    )

    fun close()
}
