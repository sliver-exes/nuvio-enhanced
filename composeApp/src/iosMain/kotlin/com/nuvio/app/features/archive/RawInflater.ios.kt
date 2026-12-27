@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.archive

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.memset
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate as zlibInflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream
import platform.zlib.zlibVersion

internal actual class RawInflater actual constructor() {
    private val stream = nativeHeap.alloc<z_stream>()
    private var ended = false

    init {
        memset(stream.ptr, 0, sizeOf<z_stream>().convert())
        // A negative window size selects raw deflate (zlib.h, inflateInit2).
        val result = inflateInit2_(stream.ptr, -15, zlibVersion()?.toKString(), sizeOf<z_stream>().toInt())
        check(result == Z_OK) { "Unable to start the deflate decoder." }
    }

    actual fun inflate(
        input: ByteArray,
        inputOffset: Int,
        inputCount: Int,
        output: ByteArray,
        outputOffset: Int,
        outputCount: Int,
        step: InflateStep,
    ) {
        check(!ended) { "Inflater is closed" }
        val dummyInput = ByteArray(1)
        val source = if (inputCount > 0) input else dummyInput
        val sourceOffset = if (inputCount > 0) inputOffset else 0
        source.usePinned { pinnedIn ->
            output.usePinned { pinnedOut ->
                stream.next_in = pinnedIn.addressOf(sourceOffset).reinterpret()
                stream.avail_in = inputCount.convert()
                stream.next_out = pinnedOut.addressOf(outputOffset).reinterpret()
                stream.avail_out = outputCount.convert()
                val result = zlibInflate(stream.ptr, Z_NO_FLUSH)
                if (result != Z_OK && result != Z_STREAM_END && result != Z_BUF_ERROR) {
                    throw ArchiveFormatException("Corrupt deflate data (zlib $result)")
                }
                step.produced = outputCount - stream.avail_out.toInt()
                step.consumed = inputCount - stream.avail_in.toInt()
                step.finished = result == Z_STREAM_END
            }
        }
    }

    actual fun close() {
        if (ended) return
        ended = true
        inflateEnd(stream.ptr)
        nativeHeap.free(stream.rawPtr)
    }
}
