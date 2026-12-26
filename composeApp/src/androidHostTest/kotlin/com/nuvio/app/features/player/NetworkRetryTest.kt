package com.nuvio.app.features.player

import java.io.EOFException
import java.io.FileNotFoundException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkRetryTest {
    @Test
    fun droppedConnectionOnHttpIsANetworkDrop() {
        assertTrue(NetworkRetry.isNetworkDrop(SocketTimeoutException("timeout"), "https"))
        assertTrue(NetworkRetry.isNetworkDrop(UnknownHostException("host"), "http"))
        assertTrue(NetworkRetry.isNetworkDrop(IOException("wrapped", EOFException()), "https"))
    }

    @Test
    fun localSourcesAndRealErrorsAreNot() {
        assertFalse(NetworkRetry.isNetworkDrop(EOFException(), "file"))
        assertFalse(NetworkRetry.isNetworkDrop(EOFException(), null))
        assertFalse(NetworkRetry.isNetworkDrop(FileNotFoundException(), "https"))
        assertFalse(NetworkRetry.isNetworkDrop(IOException("other"), "https"))
        assertFalse(NetworkRetry.isNetworkDrop(null, "https"))
    }

    @Test
    fun reconnectDelayGrowsAndCapsAtFiveSeconds() {
        assertEquals(listOf(500L, 1000L, 2000L, 4000L, 5000L, 5000L), (0..5).map(NetworkRetry::reconnectDelayMs))
        assertEquals(500L, NetworkRetry.reconnectDelayMs(-3))
    }

    @Test
    fun offlinePollsFasterThanTheBackoff() {
        assertEquals(1000L, NetworkRetry.retryDelayMs(5000L, online = false))
        assertEquals(0L, NetworkRetry.retryDelayMs(0L, online = false))
        assertEquals(5000L, NetworkRetry.retryDelayMs(5000L, online = true))
    }

    @Test
    fun onlyHttpIsANetworkSource() {
        assertTrue(NetworkRetry.isNetworkSource("http://127.0.0.1:8080/x.mkv"))
        assertTrue(NetworkRetry.isNetworkSource(" HTTPS://a/b"))
        assertFalse(NetworkRetry.isNetworkSource("file:///sdcard/a.mkv"))
        assertFalse(NetworkRetry.isNetworkSource(null))
    }

    @Test
    fun networkFailureReopensAtThePositionEveryTime() {
        val session = PlaybackReopenSession(initialPositionMs = null)
        session.onNetworkFailure(positionMs = 90_000L, durationMs = 600_000L)
        assertEquals(90_000L, session.prepareStartPositionMs())
        assertEquals(1, session.resumeGeneration)
        session.onNetworkFailure(positionMs = 95_000L, durationMs = 600_000L)
        assertEquals(95_000L, session.prepareStartPositionMs())
        assertEquals(2, session.resumeGeneration)
    }

    @Test
    fun liveStreamKeepsNoPosition() {
        val session = PlaybackReopenSession(initialPositionMs = null)
        session.onNetworkFailure(positionMs = 5_000L, durationMs = 0L)
        assertNull(session.prepareStartPositionMs())
    }

    @Test
    fun mpvOptionsAndStallAction() {
        assertTrue(MpvNetworkOptions.streamLavfOptions.contains("reconnect=1"))
        assertTrue(MpvNetworkOptions.streamLavfOptions.contains("reconnect_streamed=1"))
        assertTrue(MpvNetworkOptions.streamLavfOptions.contains("reconnect_on_network_error=1"))
        assertTrue(MpvNetworkOptions.streamLavfOptions.contains("reconnect_delay_max=120"))
        assertEquals(15, MpvNetworkOptions.networkTimeoutSeconds("https://a/b", loopback = false))
        assertNull(MpvNetworkOptions.networkTimeoutSeconds("http://127.0.0.1:1/b", loopback = true))
        assertNull(MpvNetworkOptions.networkTimeoutSeconds("file:///a", loopback = false))
        assertEquals(MpvStallAction.ReloadAtPosition, mpvStallAction(networkSource = true))
        assertEquals(MpvStallAction.ReportError, mpvStallAction(networkSource = false))
    }

    @Test
    fun unlimitedRetryOnlyAfterTheFirstFrame() {
        assertFalse(NetworkRetry.retriesWithoutLimit(networkDrop = true, rendered = false))
        assertTrue(NetworkRetry.retriesWithoutLimit(networkDrop = true, rendered = true))
        assertFalse(NetworkRetry.retriesWithoutLimit(networkDrop = false, rendered = true))
    }

    @Test
    fun loadRetryCountIsTheMedia3DefaultUntilTheFirstFrame() {
        val policy = NetworkResilientLoadErrorPolicy()
        val default = androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy()
        val type = androidx.media3.common.C.DATA_TYPE_MEDIA
        NetworkRetry.sourceRendered = false
        assertEquals(default.getMinimumLoadableRetryCount(type), policy.getMinimumLoadableRetryCount(type))
        NetworkRetry.sourceRendered = true
        assertEquals(Int.MAX_VALUE, policy.getMinimumLoadableRetryCount(type))
        NetworkRetry.sourceRendered = false
    }

    @Test
    fun mpvReconnectsForeverOnlyAfterPlaybackStarted() {
        assertFalse(mpvReconnectsForever(networkSource = true, sourceRendered = false))
        assertTrue(mpvReconnectsForever(networkSource = true, sourceRendered = true))
        assertFalse(mpvReconnectsForever(networkSource = false, sourceRendered = true))
        assertEquals(MpvStallAction.ReportError, mpvStallAction(mpvReconnectsForever(true, false)))
    }

    @Test
    fun loopbackEngineRetriesTimeoutsButNotARefusedConnection() {
        assertTrue(NetworkRetry.isNetworkDrop(SocketTimeoutException("t"), "http", loopback = true))
        assertTrue(NetworkRetry.isNetworkDrop(IOException("w", SocketTimeoutException("t")), "http", loopback = true))
        assertFalse(NetworkRetry.isNetworkDrop(ConnectException("Connection refused"), "http", loopback = true))
        assertFalse(NetworkRetry.isNetworkDrop(IOException("w", ConnectException("refused")), "http", loopback = true))
        assertFalse(NetworkRetry.isNetworkDrop(EOFException(), "http", loopback = true))
        // A remote host still retries a refused connection.
        assertTrue(NetworkRetry.isNetworkDrop(ConnectException("refused"), "https"))
    }

    @Test
    fun networkHoldNeedsAPlayingSourceWithoutErrorAndAConnection() {
        fun hold(
            playing: Boolean = true, error: Boolean = false, reconnecting: Boolean = false,
            online: Boolean = true, source: Boolean = true, play: Boolean = true,
        ) = NetworkRetry.wantsNetworkHold(source, play, playing, error, reconnecting, online)
        assertTrue(hold())
        assertFalse(hold(error = true))
        assertFalse(hold(playing = false))
        assertTrue(hold(playing = false, reconnecting = true))
        assertFalse(hold(online = false))
        assertFalse(hold(reconnecting = true, online = false))
        assertFalse(hold(source = false))
        assertFalse(hold(play = false))
    }
}
