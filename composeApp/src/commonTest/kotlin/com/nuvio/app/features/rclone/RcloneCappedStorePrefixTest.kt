package com.nuvio.app.features.rclone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private class CappedMemoryStore : RcloneTextStore {
    val files = HashMap<String, String>()
    override fun read(path: String): String? = files[path]
    override fun write(path: String, text: String) {
        files[path] = text
    }
}

class RcloneCappedStorePrefixTest {
    private val base = CappedMemoryStore()
    private var clock = 1L
    private val store = RcloneCappedStore(base, { clock++ }, capBytes = 1_000_000)

    private val meta = RcloneDiskCache.META_PREFIX
    private val list = RcloneDiskCache.LIST_PREFIX

    @Test
    fun eachKindHasItsOwnLimit() {
        store.setPrefixCap(meta, 20)
        store.write("${meta}a.json", "x".repeat(10))
        store.write("${meta}b.json", "x".repeat(10))
        store.write("${list}a.json", "x".repeat(500))
        // Metadata is at its limit, the big listing is not touched by it.
        assertEquals(20L, store.bytesUnder(meta))
        store.write("${meta}c.json", "x".repeat(10))
        // The least recently used metadata file went; the listing stayed.
        assertNull(store.read("${meta}a.json"))
        assertNotNull(store.read("${meta}b.json"))
        assertNotNull(store.read("${list}a.json"))
        assertEquals(20L, store.bytesUnder(meta))
    }

    @Test
    fun lowerLimitTrimsAtOnce() {
        store.write("${list}a.json", "x".repeat(100))
        store.write("${list}b.json", "x".repeat(100))
        store.setPrefixCap(list, 150)
        assertEquals(100L, store.bytesUnder(list))
        assertNull(store.read("${list}a.json"))
    }

    @Test
    fun clearUnderLeavesTheOtherKinds() {
        store.write("${meta}a.json", "abc")
        store.write("${list}a.json", "defg")
        store.clearUnder(meta)
        assertEquals(0L, store.bytesUnder(meta))
        assertEquals(4L, store.bytesUnder(list))
        assertNull(store.read("${meta}a.json"))
        assertEquals(4L, store.totalBytes())
    }
}
