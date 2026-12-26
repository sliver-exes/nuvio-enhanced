package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceKindTest {
    @Test
    fun classifiesRemoteLoopbackAndLocal() {
        assertEquals(SourceKind.Remote, sourceKind("https://cdn.example.com/a.mkv"))
        assertEquals(SourceKind.Remote, sourceKind("http://192.168.1.5:8080/a"))
        assertEquals(SourceKind.Remote, sourceKind("https://localhost.example.com/a"))
        assertEquals(SourceKind.Loopback, sourceKind("http://127.0.0.1:8080/a.mkv"))
        assertEquals(SourceKind.Loopback, sourceKind("http://localhost:1/a"))
        assertEquals(SourceKind.Loopback, sourceKind("HTTP://[::1]:5572/a"))
        assertEquals(SourceKind.Loopback, sourceKind("http://u:p@127.0.0.1/a"))
        assertEquals(SourceKind.Local, sourceKind("file:///sdcard/a.mkv"))
        assertEquals(SourceKind.Local, sourceKind("content://media/1"))
        assertEquals(SourceKind.Local, sourceKind(null))
    }

    @Test
    fun locksForRemoteAndLoopbackOnly() {
        assertTrue(SourceKind.Remote.holdsNetworkLocks())
        assertTrue(SourceKind.Loopback.holdsNetworkLocks())
        assertFalse(SourceKind.Local.holdsNetworkLocks())
    }
}
