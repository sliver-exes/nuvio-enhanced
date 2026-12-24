package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals

class DownloadsCodecTest {
    private fun item(id: String, status: String) = """
        {"id":"$id","contentType":"movie","parentMetaId":"tt1","parentMetaType":"movie","videoId":"tt1",
        "title":"T","streamTitle":"S","providerName":"P","sourceUrl":"http://x","fileName":"$id.mp4",
        "status":"$status","createdAtEpochMs":1,"updatedAtEpochMs":2}
    """.trimIndent()

    @Test
    fun unknownStatusIsCountedAsDroppedAndOthersSurvive() {
        val raw = """{"items":[${item("a", "Completed")},${item("b", "FutureState")}]}"""
        val checked = DownloadsCodec.decodeChecked(raw)
        assertEquals(listOf("a"), checked.payload.items.map { it.id })
        assertEquals(1, checked.droppedItems)
    }

    @Test
    fun cleanPayloadDropsNothing() {
        val raw = """{"items":[${item("a", "Paused")}]}"""
        assertEquals(0, DownloadsCodec.decodeChecked(raw).droppedItems)
    }

    @Test
    fun unreadableStoreIsReported() {
        assertEquals(1, DownloadsCodec.decodeChecked("{not json").droppedItems)
    }
}
