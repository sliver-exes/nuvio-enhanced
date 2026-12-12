package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private class MemoryCacheFile(capacity: Int) : SeekCacheFile {
    val data = ByteArray(capacity)
    override val path = "memory"

    override fun writeAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int) {
        buffer.copyInto(data, offset.toInt(), bufferOffset, bufferOffset + length)
    }

    override fun openReader() = object : GrowingFileReader {
        override fun readAt(offset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
            if (offset >= data.size) return -1
            val count = minOf(length.toLong(), data.size - offset).toInt()
            data.copyInto(buffer, bufferOffset, offset.toInt(), offset.toInt() + count)
            return count
        }

        override fun close() = Unit
    }

    override fun close() = Unit

    override fun delete() = Unit

    override fun moveToDownloadPart(fileName: String) = false
}

/** A server that ignores Range: every open serves the whole body from byte 0; [failAfter] cuts the nth open short with an error. */
private class FakeSource(private val bodies: List<ByteArray>, private val failAfter: Map<Int, Int> = emptyMap()) : SeekCacheSource {
    var opens = 0

    override suspend fun <T> stream(rangeStart: Long, block: suspend (SeekCacheStream) -> T): T {
        val index = opens++
        val limit = failAfter[index] ?: Int.MAX_VALUE
        val current = bodies[minOf(index, bodies.lastIndex)]
        var position = 0
        return block(object : SeekCacheStream {
            override val statusCode = 200

            override fun header(name: String) = if (name.equals("Content-Length", true)) current.size.toString() else null

            override suspend fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (position >= limit) throw IllegalStateException("connection reset")
                if (position >= current.size) return -1
                val count = minOf(length, current.size - position, limit - position)
                current.copyInto(buffer, offset, position, position + count)
                position += count
                return count
            }
        })
    }
}

private fun pattern(size: Int, seed: Int = 1) = ByteArray(size) { ((it * 31 + seed + it / 251) and 0xff).toByte() }

@OptIn(ExperimentalCoroutinesApi::class)
class SeekCacheSessionTest {
    private fun session(source: FakeSource, file: MemoryCacheFile, mode: SeekCacheMode, total: Int) =
        SeekCacheSession("u", total.toLong(), mode, null, file, source, pollMs = 10L, maxFailures = 3)

    private fun SeekCacheSession.read(position: Long, length: Int): ByteArray {
        val reader = growingFile.openReader()!!
        val out = ByteArray(length)
        val read = reader.readAt(position, out, 0, length)
        reader.close()
        return out.copyOf(read.coerceAtLeast(0))
    }

    private suspend fun SeekCacheSource.first(block: suspend (SeekCacheStream) -> Unit) = stream(0L, block)

    @Test
    fun aFullCacheStreamsTheFileOnceAndEndsComplete() = runTest {
        val body = pattern(300_000)
        val source = FakeSource(listOf(body))
        val file = MemoryCacheFile(body.size)
        val cache = session(source, file, SeekCacheMode.Full, body.size)
        launch { source.first { cache.run(it) } }
        runCurrent()
        assertTrue(cache.state.value.complete)
        assertContentEquals(body, file.data)
        assertEquals(1, source.opens)
        assertFalse(cache.growingFile.isRunning())
        assertEquals(1_000L, cache.growingFile.availableAt(body.size - 1_000L))
    }

    @Test
    fun aDroppedStreamIsOpenedAgainAndReadThroughWithoutLosingTheCache() = runTest {
        val body = pattern(400_000)
        val source = FakeSource(listOf(body), failAfter = mapOf(0 to 150_000, 1 to 250_000))
        val file = MemoryCacheFile(body.size)
        val cache = session(source, file, SeekCacheMode.Full, body.size)
        launch { source.first { cache.run(it) } }
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(cache.state.value.complete)
        assertContentEquals(body, file.data)
        assertEquals(3, source.opens)
    }

    @Test
    fun aSourceThatNowServesOtherBytesStartsTheCacheOver() = runTest {
        val old = pattern(300_000, seed = 1)
        // The link serves a different file of the same size on the next open.
        val other = pattern(300_000, seed = 7)
        val source = FakeSource(listOf(old, other), failAfter = mapOf(0 to 200_000))
        val file = MemoryCacheFile(old.size)
        val cache = session(source, file, SeekCacheMode.Full, old.size)
        launch { source.first { cache.run(it) } }
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(cache.state.value.complete)
        assertContentEquals(other, file.data)
    }

    @Test
    fun aSourceThatNeverRecoversFailsTheSession() = runTest {
        val body = pattern(100_000)
        val source = FakeSource(listOf(body), failAfter = (0..9).associateWith { 0 })
        val cache = session(source, MemoryCacheFile(body.size), SeekCacheMode.Full, body.size)
        launch { source.first { cache.run(it) } }
        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(cache.state.value.failed)
        assertFalse(cache.growingFile.isRunning())
    }

    @Test
    fun aRollingWindowFollowsThePlayheadForwardAndBack() = runTest {
        val body = pattern(20_000)
        val source = FakeSource(listOf(body))
        val file = MemoryCacheFile(1_000)
        val cache = session(source, file, SeekCacheMode.Window(1_000L), body.size)
        launch { source.first { cache.run(it) } }
        runCurrent()
        // Only a window ahead of the playhead is fetched: capacity 1000 - back 250.
        assertEquals(750L, cache.state.value.cachedBytes)
        assertContentEquals(body.copyOfRange(0, 100), cache.read(0, 100))
        assertTrue(cache.growingFile.isRunning())

        // A far forward seek: the stream skips to just before it.
        assertEquals(0L, cache.growingFile.availableAt(12_000))
        advanceTimeBy(100)
        runCurrent()
        assertTrue(cache.growingFile.availableAt(12_000) > 0L)
        assertContentEquals(body.copyOfRange(12_000, 12_100), cache.read(12_000, 100))
        assertEquals(1, source.opens)

        // Back before the window: the stream starts over and skips to the position.
        assertEquals(0L, cache.growingFile.availableAt(500))
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2, source.opens)
        assertTrue(cache.growingFile.availableAt(500) > 0L)
        assertContentEquals(body.copyOfRange(500, 600), cache.read(500, 100))
        cache.close()
    }

    @Test
    fun theCachedRangeFollowsTheWindowSoTheSeekBarCanDrawIt() = runTest {
        val body = pattern(20_000)
        val source = FakeSource(listOf(body))
        val cache = session(source, MemoryCacheFile(1_000), SeekCacheMode.Window(1_000L), body.size)
        launch { source.first { cache.run(it) } }
        runCurrent()
        assertEquals(0L, cache.state.value.lowBytes)
        assertEquals(SeekCacheSpanMs(0L, 750L), cache.view.cachedSpanMs(durationMs = body.size.toLong()))

        // A far forward seek moves the window: the beginning is no longer on disk.
        cache.growingFile.availableAt(12_000)
        advanceTimeBy(100)
        runCurrent()
        val state = cache.state.value
        assertEquals(11_750L, state.lowBytes)
        assertEquals(SeekCacheSpanMs(state.lowBytes, state.cachedBytes), cache.view.cachedSpanMs(durationMs = body.size.toLong()))
        cache.close()
    }
}
