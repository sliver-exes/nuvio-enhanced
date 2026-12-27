package com.nuvio.app.features.archive

/** An [ArchiveByteSource] over a byte array; used by tests and for small archives already in memory. */
internal class MemoryArchiveSource(private val bytes: ByteArray) : ArchiveByteSource {
    override val length: Long get() = bytes.size.toLong()

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= bytes.size) return -1
        val n = minOf(count.toLong(), bytes.size - offset).toInt()
        bytes.copyInto(buffer, bufferOffset, offset.toInt(), offset.toInt() + n)
        return n
    }

    override fun close() = Unit
}

/** An [ArchiveOutput] that collects bytes in memory; used by tests. */
internal class MemoryArchiveOutput(initial: ByteArray = ByteArray(0)) : ArchiveOutput {
    private var data = initial.copyOf()
    private var size = initial.size
    var committed = false
        private set
    var aborted = false
        private set

    override val length: Long get() = size.toLong()

    override fun write(buffer: ByteArray, offset: Int, count: Int) {
        if (size + count > data.size) data = data.copyOf(maxOf(data.size * 2, size + count))
        buffer.copyInto(data, size, offset, offset + count)
        size += count
    }

    override fun truncate(size: Long) {
        if (size < this.size) this.size = size.toInt()
    }

    override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, count: Int): Int {
        if (offset >= size) return -1
        val n = minOf(count.toLong(), size - offset).toInt()
        data.copyInto(buffer, bufferOffset, offset.toInt(), offset.toInt() + n)
        return n
    }

    override fun commit(): String {
        committed = true
        return "memory:output"
    }

    override fun abort() {
        aborted = true
    }

    fun bytes(): ByteArray = data.copyOf(size)
}
