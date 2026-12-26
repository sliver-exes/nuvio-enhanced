package com.nuvio.app.features.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.EOFException
import java.io.FileNotFoundException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Rules for a network stream that drops. A dropped or timed-out connection is retried without a
 * limit once the source is playing; the rest (404, auth, parse) keeps Media3's own retry count and then fails as before.
 */
internal object NetworkRetry {
    /**
     * True once the current source has rendered its first frame. Before that the 3.9.0 retry count
     * applies, so a dead source fails fast and the next source is tried (tryFallbackToNextSourceAfterError).
     * One player is active at a time; the flag is reset when the source changes.
     */
    @Volatile
    var sourceRendered: Boolean = false

    /** Whether a load error is retried without a limit: a network drop, after the first frame. */
    fun retriesWithoutLimit(networkDrop: Boolean, rendered: Boolean): Boolean = networkDrop && rendered

    const val RECONNECT_DELAY_CAP_MS = 5_000L
    /** While the device is offline, retries are polled this often so a returning network is used within a second. */
    const val OFFLINE_POLL_MS = 1_000L

    fun isNetworkSource(url: String?): Boolean {
        val scheme = url?.trim()?.substringBefore("://", "")?.lowercase().orEmpty()
        return scheme == "http" || scheme == "https"
    }

    /** True when [error] is a connection that dropped, timed out or could not be made, on an http(s) [scheme]. */
    fun isNetworkDrop(error: Throwable?, scheme: String?): Boolean {
        if (error == null) return false
        val s = scheme?.lowercase()
        if (s != "http" && s != "https") return false
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        val realError = chain.any {
            it is HttpDataSource.InvalidResponseCodeException ||
                it is HttpDataSource.CleartextNotPermittedException ||
                it is FileNotFoundException ||
                it is ParserException
        }
        if (realError) return false
        return chain.any {
            it is HttpDataSource.HttpDataSourceException ||
                it is SocketException ||
                it is SocketTimeoutException ||
                it is UnknownHostException ||
                it is SSLException ||
                it is ProtocolException ||
                it is EOFException
        }
    }

    @OptIn(UnstableApi::class)
    fun isNetworkPlaybackError(error: PlaybackException, sourceUrl: String?): Boolean {
        val scheme = sourceUrl?.trim()?.substringBefore("://", "")
        if (!isNetworkSource(sourceUrl)) return false
        return error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            isNetworkDrop(error, scheme)
    }

    /** Wait before re-preparing after a network error: 0.5 s, 1 s, 2 s, 4 s, then 5 s. */
    fun reconnectDelayMs(attempt: Int): Long {
        val shift = attempt.coerceIn(0, 4)
        return (500L shl shift).coerceAtMost(RECONNECT_DELAY_CAP_MS)
    }

    /** The delay for a retry inside the loader: Media3's backoff, polled faster while offline. */
    fun retryDelayMs(backoffMs: Long, online: Boolean): Long =
        if (!online && backoffMs > OFFLINE_POLL_MS) OFFLINE_POLL_MS else backoffMs
}

/** Whether the device has a connection that claims internet access, read from ConnectivityManager. */
internal object PlaybackNetworkState {
    private val _online = MutableStateFlow(true)
    val online: StateFlow<Boolean> = _online.asStateFlow()
    private var users = 0
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var manager: ConnectivityManager? = null

    fun isOnline(): Boolean = _online.value

    /** Starts watching while a player exists; no callback runs when nothing plays. */
    @Synchronized
    fun acquire(context: Context) {
        if (users++ > 0) return
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        manager = cm
        _online.value = cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _online.value = true
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                _online.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }

            override fun onLost(network: Network) {
                _online.value = false
            }
        }
        callback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    @Synchronized
    fun release() {
        if (users == 0 || --users > 0) return
        callback?.let { cb -> runCatching { manager?.unregisterNetworkCallback(cb) } }
        callback = null
        manager = null
        _online.value = true
    }
}

/**
 * Media3 retries a failed load until [DefaultLoadErrorHandlingPolicy.getMinimumLoadableRetryCount]
 * (3, or 6 for progressive live) and then fails the player (Loader.LoadTask.maybeThrowError, media3 1.8.0).
 * Once the source has rendered its first frame the count is unlimited, and the policy itself ends the retries for everything but a network
 * drop: after the default count it answers C.TIME_UNSET, which Media3 treats as a fatal error.
 */
@OptIn(UnstableApi::class)
internal open class NetworkResilientLoadErrorPolicy : DefaultLoadErrorHandlingPolicy {
    constructor() : super()
    constructor(minimumLoadableRetryCount: Int) : super(minimumLoadableRetryCount)

    override fun getMinimumLoadableRetryCount(dataType: Int): Int =
        if (NetworkRetry.sourceRendered) Int.MAX_VALUE else super.getMinimumLoadableRetryCount(dataType)

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val backoff = super.getRetryDelayMsFor(loadErrorInfo)
        if (backoff == C.TIME_UNSET) return backoff
        val scheme = loadErrorInfo.loadEventInfo.uri.scheme
        if (NetworkRetry.retriesWithoutLimit(
                NetworkRetry.isNetworkDrop(loadErrorInfo.exception, scheme),
                NetworkRetry.sourceRendered,
            )
        ) {
            return NetworkRetry.retryDelayMs(backoff, PlaybackNetworkState.isOnline())
        }
        val limit = super.getMinimumLoadableRetryCount(loadErrorInfo.mediaLoadData.dataType)
        return if (loadErrorInfo.errorCount > limit) C.TIME_UNSET else backoff
    }
}
