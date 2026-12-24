package com.nuvio.app.features.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaylistAnsweredByFileTest {

    @Test
    fun recognisesPlaylistStarts() {
        assertTrue(startsLikePlaylist("#EXTM3U\n#EXT-X-VERSION:3".toByteArray()))
        assertTrue(startsLikePlaylist("﻿ \r\n#EXTM3U".toByteArray()))
        assertTrue(startsLikePlaylist(ByteArray(0)))
        assertTrue(startsLikePlaylist("#EXT".toByteArray()))
    }

    @Test
    fun rejectsOtherContent() {
        assertFalse(startsLikePlaylist(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x00)))
        assertFalse(startsLikePlaylist("<html>".toByteArray()))
    }

    @Test
    fun fileAnsweredAtPlaylistAddressIsPassedThroughWhole() {
        val file = ByteArray(5_000) { (it * 7 + 0x80).toByte() }
        val source = HlsParameterSetInitDataSource(FakeSource(file)) { error("no segment source expected") }

        val length = source.open(DataSpec(Uri.parse("https://host.example/movie.m3u8")))
        assertEquals(file.size.toLong(), length)

        val out = ArrayList<Byte>()
        val buffer = ByteArray(100)
        while (true) {
            val read = source.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) break
            for (i in 0 until read) out.add(buffer[i])
        }
        assertContentEquals(file, out.toByteArray())
    }

    private class FakeSource(private val data: ByteArray) : DataSource {
        private var position = 0

        override fun addTransferListener(transferListener: TransferListener) = Unit

        override fun open(dataSpec: DataSpec): Long {
            position = 0
            return data.size.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (position >= data.size) return C.RESULT_END_OF_INPUT
            val count = minOf(length, data.size - position)
            data.copyInto(buffer, offset, position, position + count)
            position += count
            return count
        }

        override fun getUri(): Uri? = null

        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

        override fun close() = Unit
    }
}
