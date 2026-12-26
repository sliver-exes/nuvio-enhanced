package com.nuvio.app.features.downloads

import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadNetworkDropTest {
    @Test
    fun lostConnectionsAreDrops() {
        listOf(
            SocketException("Connection reset"),
            ConnectException("failed to connect"),
            SocketTimeoutException("timeout"),
            UnknownHostException("no host"),
            EOFException(),
            ProtocolException("unexpected end of stream"),
            DownloadTruncatedException("Download ended before all bytes were received"),
            IOException("wrapped", SocketException("Software caused connection abort")),
            SSLHandshakeException("Connection reset"),
        ).forEach { assertTrue(isNetworkDrop(it), it.toString()) }
    }

    @Test
    fun everythingElseKeepsItsOwnPolicy() {
        listOf(
            DownloadHttpException(503),
            DownloadHttpException(404),
            DownloadNotMediaException(),
            DownloadStorageFullException(10L, 1L),
            IOException("write failed: ENOSPC (No space left on device)"),
            IOException("Server returned an invalid download range"),
            ProtocolException("Too many follow-up requests: 21"),
            SSLHandshakeException("bad cert").apply { initCause(CertificateException("Trust anchor for certification path not found")) },
        ).forEach { assertFalse(isNetworkDrop(it), it.toString()) }
    }

    @Test
    fun powerLocksAreHeldUntilTheLastTransferLetsGo() {
        var acquired = 0
        var released = 0
        val tracker = PowerHoldTracker(acquire = { acquired++ }, release = { released++ })
        tracker.hold("a")
        tracker.hold("b")
        tracker.hold("a")
        assertEquals(3, acquired)
        assertTrue(tracker.isHeld())
        tracker.release("a")
        assertEquals(0, released)
        tracker.release("a")
        assertEquals(0, released)
        tracker.release("b")
        assertEquals(1, released)
        assertFalse(tracker.isHeld())
        tracker.release("b")
        assertEquals(1, released)
    }
}
